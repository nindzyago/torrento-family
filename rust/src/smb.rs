//! The NAS over SMB 2/3. Three lanes with their own connections: listings, pictures (two of them) and the video being
//! watched, so a request the NAS is slow to answer never holds up the others. Nothing here writes; one call deletes a file.
use std::collections::{BTreeMap, HashMap};
use std::future::Future;
use std::pin::Pin;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering::SeqCst};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::{Duration, Instant, SystemTime};

use smb2::client::stream::open_file_reader;
use smb2::client::Connection;
use smb2::msg::close::CloseRequest;
use smb2::msg::create::{CreateDisposition, CreateRequest, CreateResponse, ImpersonationLevel, ShareAccess};
use smb2::msg::read::{ReadRequest, ReadResponse, SMB2_CHANNEL_NONE};
use smb2::pack::{FileTime, ReadCursor, Unpack};
use smb2::types::flags::FileAccessMask;
use smb2::types::status::NtStatus;
use smb2::types::{Command, CreditCharge, FileId, OplockLevel};
use smb2::{ClientConfig, ErrorKind, FileReader, SmbClient, Tree};
use tokio::runtime::{Handle, Runtime};
use tokio::sync::watch;
use tokio::task::{AbortHandle, JoinSet};

use crate::fs::{name, Entry, File, Fs, FsError, Lane, Result};

/// The size of one read on the wire and of one block kept in memory.
const BLOCK: usize = 1 << 20;
const IN_FLIGHT: usize = 4;
/// What one open video may keep in memory, in blocks.
const KEEP: usize = 8;
/// How far one position reads ahead; two blocks stay free for the second position.
const MAX_DEPTH: u64 = 6;

const CONNECT: Duration = Duration::from_secs(8);
/// A spun-down disk needs up to half a minute before its first byte.
const ASLEEP: Duration = Duration::from_secs(40);
const AWAKE: Duration = Duration::from_secs(15);
const FALLS_ASLEEP: Duration = Duration::from_secs(5 * 60);
/// A connection unused for this long is replaced rather than trusted: after a nap of the box, or a new address from the
/// router, a dead one looks alive until a request on it has timed out.
const STALE: Duration = Duration::from_secs(2 * 60);

// ---------------------------------------------------------------- the file server

pub struct SmbConfig {
    /// name or address, without a scheme
    pub host: String,
    pub port: u16,
    /// `user` or `DOMAIN\user`; empty = guest
    pub user: String,
    pub password: String,
}

pub struct SmbFs {
    link: Arc<Link>,
}

impl SmbFs {
    /// Starts the two worker threads; touches no network.
    pub fn new(config: SmbConfig) -> Result<SmbFs> {
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .max_blocking_threads(4)
            .thread_name("nas")
            .enable_all()
            .build()
            .map_err(|e| FsError::Other(e.to_string()))?;
        Ok(SmbFs {
            link: Arc::new(Link {
                runtime: Some(runtime),
                address: Mutex::new((config.host.trim().to_string(), config.port)),
                config,
                slots: Default::default(),
                gate: Default::default(),
                proven: AtomicBool::new(false),
                refused: AtomicBool::new(false),
                failed: Mutex::new(None),
                disk_at: Mutex::new(SystemTime::UNIX_EPOCH),
                ids: AtomicU64::new(1),
                closed: watch::channel(false).0,
            }),
        })
    }

    /// The server has another address now: a computer gets a new one from the router now and then. Connections to
    /// the old one are given up: whoever is there now is somebody else.
    pub fn moved(&self, host: &str, port: u16) {
        *lock(&self.link.address) = (host.to_string(), port);
        // again one connection tries the password, and the others wait for it
        self.link.proven.store(false, SeqCst);
        // that was the answer of somebody else
        self.link.refused.store(false, SeqCst);
    }

    /// Ends every call in progress with `Cancelled` and refuses new ones.
    pub fn shutdown(&self) {
        self.link.closed.send_replace(true);
    }

    /// [`Fs::open`] as its own type, for a caller that wants to cancel a read in progress.
    pub fn open_ahead(&self, path: &str) -> Result<ReadAhead> {
        let (share, rest) = split(path);
        let source = PlaySource {
            link: self.link.clone(),
            share: share.to_string(),
            rest: rest.to_string(),
            version: Mutex::new(None),
            current: Default::default(),
        };
        let source = Arc::new(source);
        let size = self.link.run(async {
            let mut opened = source.reader().await;
            if matches!(&opened, Err(fault) if fault.again) {
                opened = source.reader().await; // the old connection turned out to be dead
            }
            opened.map(|(_, reader)| reader.size()).map_err(|fault| fault.err)
        })?;
        Ok(ReadAhead::new(source, size, self.link.handle()))
    }
}

impl Fs for SmbFs {
    /// The one call that tries a refused password again, because a person asked for it.
    fn check(&self) -> Result<Vec<String>> {
        self.link.refused.store(false, SeqCst);
        self.link.run(self.link.shares())
    }

    fn list(&self, path: &str) -> Result<Vec<Entry>> {
        let (share, rest) = split(path);
        if share.is_empty() {
            let shares = self.link.run(self.link.shares())?;
            return Ok(shares.into_iter().map(|name| Entry { name, dir: true, size: 0, mtime: 0 }).collect());
        }
        let link = &self.link;
        link.run(link.with(Lane::List, share, |on| async move {
            let mut reader = link.wait(on.tree.open_directory_reader(on.conn.clone(), rest)).await?;
            let mut out = Vec::new();
            while let Some(batch) = link.wait(reader.next_batch()).await? {
                out.extend(batch.into_iter().filter(|e| e.name != "." && e.name != "..").map(|e| Entry {
                    size: if e.is_directory { 0 } else { e.size },
                    dir: e.is_directory,
                    mtime: unix(e.modified),
                    // as it is on the disk: the crate turns the private characters a Mac writes in place of `/`, `?` or
                    // a space at the end into others, and `23/25` would come out as `23:25`; see names::display
                    name: smb2::encode_name(&e.name).into_owned(),
                }));
            }
            Ok(out)
        }))
    }

    fn stat(&self, path: &str) -> Result<Entry> {
        let (share, rest) = named(path)?;
        let link = &self.link;
        link.run(link.with(Lane::List, share, |mut on| async move {
            let info = link.wait(on.tree.stat(&mut on.conn, rest)).await?;
            Ok(Entry {
                name: name(path).to_string(),
                dir: info.is_directory,
                size: if info.is_directory { 0 } else { info.size },
                mtime: unix(info.modified),
            })
        }))
    }

    fn read(&self, lane: Lane, path: &str, offset: u64, len: usize) -> Result<Vec<u8>> {
        let (share, rest) = named(path)?;
        let link = &self.link;
        link.run(link.with(lane, share, |on| read_range(link.clone(), on, rest.to_string(), offset, len)))
    }

    fn open(&self, path: &str) -> Result<Box<dyn File>> {
        Ok(Box::new(self.open_ahead(path)?))
    }

    fn remove(&self, path: &str) -> Result<()> {
        let (share, rest) = named(path)?;
        if rest.is_empty() {
            return Err(FsError::Bad("a share, not a file".into()));
        }
        let link = &self.link;
        link.run(link.with(Lane::List, share, |mut on| async move {
            // refuses folders; a link is deleted itself, not what it leads to
            link.wait(on.tree.delete_file(&mut on.conn, rest)).await
        }))
    }
}

/// `/Share/a/b` -> (`Share`, `a/b`).
fn split(path: &str) -> (&str, &str) {
    let path = path.trim_matches('/');
    path.split_once('/').unwrap_or((path, ""))
}

fn named(path: &str) -> Result<(&str, &str)> {
    Some(split(path)).filter(|p| !p.0.is_empty()).ok_or(FsError::NotFound)
}

/// Windows time (100 ns since 1601) -> unix seconds; 0 when the server has none.
fn unix(t: FileTime) -> i64 {
    if t.0 == 0 { 0 } else { (t.0 / 10_000_000) as i64 - 11_644_473_600 }
}

// ---------------------------------------------------------------- connections

/// A failure, and what it says about the connection it happened on.
struct Fault {
    err: FsError,
    /// dead or stuck: nobody should use it again
    lost: bool,
    /// it was closed on us, which is normal after an idle time: a new one may do
    again: bool,
}

impl From<smb2::Error> for Fault {
    fn from(e: smb2::Error) -> Fault {
        use ErrorKind::*;
        let text = e.to_string();
        let (err, lost, again) = match e.kind() {
            AuthRequired | GuestSessionRefused => (FsError::Auth, true, false),
            AccessDenied | SigningRequired | SharingViolation => (FsError::Denied, false, false),
            NotFound | InvalidName | DfsReferral => (FsError::NotFound, false, false),
            ConnectionLost | SessionExpired | Io => (FsError::Offline(text), true, true),
            HostLookupFailed | DfsTargetUnreachable => (FsError::Offline(text), false, false),
            TimedOut => (FsError::Timeout, true, false),
            Cancelled => (FsError::Cancelled, false, false),
            InvalidData | IsADirectory | NotADirectory | TooLarge => (FsError::Bad(text), false, false),
            SignatureInvalid | NegotiateValidationFailed => (FsError::Other(text), true, false),
            _ => (FsError::Other(text), false, false),
        };
        Fault { err, lost, again }
    }
}

impl From<FsError> for Fault {
    fn from(err: FsError) -> Fault {
        Fault { err, lost: false, again: false }
    }
}

type Step<T> = std::result::Result<T, Fault>;

struct Live {
    id: u64,
    address: (String, u16),
    client: SmbClient,
    trees: HashMap<String, Arc<Tree>>,
}

struct Slot {
    live: tokio::sync::Mutex<Option<Live>>,
    /// id of the connection in `live`, 0 = none
    id: AtomicU64,
    used: Mutex<SystemTime>,
    busy: AtomicUsize,
}

impl Default for Slot {
    fn default() -> Slot {
        Slot {
            live: Default::default(),
            id: AtomicU64::new(0),
            used: Mutex::new(SystemTime::UNIX_EPOCH),
            busy: AtomicUsize::new(0),
        }
    }
}

/// Wall time on purpose: the monotonic clock of Android stands still while the box sleeps.
fn idle(since: &Mutex<SystemTime>, limit: Duration) -> bool {
    lock(since).elapsed().map_or(true, |d| d > limit)
}

/// A share on a live connection.
#[derive(Clone)]
struct On {
    id: u64,
    conn: Connection,
    tree: Arc<Tree>,
}

struct Busy<'a>(&'a Slot);

impl<'a> Busy<'a> {
    fn new(slot: &'a Slot) -> Busy<'a> {
        slot.busy.fetch_add(1, SeqCst);
        Busy(slot)
    }
}

impl Drop for Busy<'_> {
    fn drop(&mut self) {
        self.0.busy.fetch_sub(1, SeqCst);
    }
}

struct Link {
    runtime: Option<Runtime>,
    config: SmbConfig,
    /// where it is now, see [SmbFs::moved]
    address: Mutex<(String, u16)>,
    /// List, Head, Head, Play
    slots: [Slot; 4],
    /// Until a password has worked once, only one connection tries it: DSM blocks an address after a few refusals.
    gate: tokio::sync::Mutex<()>,
    proven: AtomicBool,
    refused: AtomicBool,
    /// The last failed connect: whoever waited for it meanwhile gets the same answer instead of waiting for his own.
    failed: Mutex<Option<(Instant, FsError)>>,
    /// when file contents last came: only that proves that the disk is spinning, listings may come from memory
    disk_at: Mutex<SystemTime>,
    ids: AtomicU64,
    closed: watch::Sender<bool>,
}

impl Drop for Link {
    fn drop(&mut self) {
        // the last owner may be a task of this very runtime, where an ordinary drop would panic
        if let Some(runtime) = self.runtime.take() {
            runtime.shutdown_background();
        }
    }
}

impl Link {
    fn handle(&self) -> Handle {
        self.runtime.as_ref().expect("taken only on drop").handle().clone()
    }

    /// Runs `work` on the calling thread until it is done or [`SmbFs::shutdown`] is called.
    fn run<T>(&self, work: impl Future<Output = Result<T>>) -> Result<T> {
        self.handle().block_on(self.until_closed(work))
    }

    async fn until_closed<T, E: From<FsError>>(
        &self,
        work: impl Future<Output = std::result::Result<T, E>>,
    ) -> std::result::Result<T, E> {
        let mut closed = self.closed.subscribe();
        tokio::select! {
            biased;
            _ = closed.wait_for(|c| *c) => Err(FsError::Cancelled.into()),
            r = work => r,
        }
    }

    fn patience(&self) -> Duration {
        if idle(&self.disk_at, FALLS_ASLEEP) { ASLEEP } else { AWAKE }
    }

    /// One exchange with the NAS, with a limit of time.
    async fn wait<T>(&self, work: impl Future<Output = smb2::Result<T>>) -> Step<T> {
        match tokio::time::timeout(self.patience(), work).await {
            Ok(r) => r.map_err(Fault::from),
            Err(_) => Err(Fault { err: FsError::Timeout, lost: true, again: false }),
        }
    }

    fn slot(&self, lane: Lane) -> &Slot {
        match lane {
            Lane::List => &self.slots[0],
            Lane::Play => &self.slots[3],
            // the second connection is only made when the first is at work
            Lane::Head => {
                let [_, a, b, _] = &self.slots;
                if b.busy.load(SeqCst) < a.busy.load(SeqCst) { b } else { a }
            }
        }
    }

    /// Runs `op` on the lane; on a connection that the NAS had closed, once more on a new one.
    async fn with<T, F, W>(&self, lane: Lane, share: &str, op: F) -> Result<T>
    where
        F: Fn(On) -> W,
        W: Future<Output = Step<T>>,
    {
        let slot = self.slot(lane);
        let _busy = Busy::new(slot);
        let mut tried = false;
        loop {
            let fault = match self.ready(slot, share).await {
                Ok(on) => {
                    let id = on.id;
                    match op(on).await {
                        Ok(v) => {
                            *lock(&slot.used) = SystemTime::now();
                            return Ok(v);
                        }
                        Err(fault) => {
                            if fault.lost {
                                self.discard(slot, id).await;
                            }
                            fault
                        }
                    }
                }
                Err(fault) => fault,
            };
            if !fault.again || tried {
                return Err(fault.err);
            }
            tried = true;
        }
    }

    /// The connection of the slot, made or replaced when needed, with the share opened on it.
    async fn ready(&self, slot: &Slot, share: &str) -> Step<On> {
        let since = Instant::now();
        let mut live = slot.live.lock().await;
        if live.as_ref().is_some_and(|l| l.client.is_disconnected() || l.address != *lock(&self.address)) || idle(&slot.used, STALE) {
            slot.id.store(0, SeqCst);
            *live = None;
        }
        if live.is_none() {
            let address = lock(&self.address).clone();
            let client = self.sign_in(since, &address).await?;
            let id = self.ids.fetch_add(1, SeqCst);
            *live = Some(Live { id, address, client, trees: HashMap::new() });
            slot.id.store(id, SeqCst);
            *lock(&slot.used) = SystemTime::now();
        }
        let l = live.as_mut().expect("just made");
        let tree = match l.trees.get(share) {
            Some(tree) => tree.clone(),
            None => match self.wait(l.client.connect_share(share)).await {
                Ok(tree) => l.trees.entry(share.to_string()).or_insert(Arc::new(tree)).clone(),
                Err(fault) => {
                    if fault.lost {
                        slot.id.store(0, SeqCst);
                        *live = None;
                    }
                    return Err(fault);
                }
            },
        };
        Ok(On { id: l.id, conn: l.client.connection().clone(), tree })
    }

    async fn discard(&self, slot: &Slot, id: u64) {
        let mut live = slot.live.lock().await;
        if live.as_ref().is_some_and(|l| l.id == id) {
            slot.id.store(0, SeqCst);
            *live = None;
        }
    }

    /// `since`: when the caller began to wait.
    async fn sign_in(&self, since: Instant, (host, port): &(String, u16)) -> Result<SmbClient> {
        let mut gate = None;
        if !self.proven.load(SeqCst) {
            gate = Some(self.gate.lock().await);
        }
        if self.proven.load(SeqCst) {
            gate = None; // the one before us got in
        }
        if self.refused.load(SeqCst) {
            return Err(FsError::Auth);
        }
        if let Some((_, e)) = lock(&self.failed).as_ref().filter(|(at, _)| *at > since) {
            return Err(e.clone());
        }
        let (domain, user) = self.config.user.split_once('\\').unwrap_or(("", &self.config.user));
        let config = ClientConfig {
            addr: if host.contains(':') && !host.starts_with('[') {
                format!("[{host}]:{port}")
            } else {
                format!("{host}:{port}")
            },
            timeout: CONNECT,
            username: user.to_string(),
            password: self.config.password.clone(),
            domain: domain.to_string(),
            // a home NAS has none, and without it every share lives on the connection that asked for it
            dfs_enabled: false,
            // photos and videos do not get smaller, and the processor of the box is busy enough
            compression: false,
            // only a net below our own limits, which know whether the disk may be asleep
            response_timeout: Some(ASLEEP + Duration::from_secs(5)),
            ..Default::default()
        };
        let err = match tokio::time::timeout(CONNECT + self.patience(), SmbClient::connect(config)).await {
            Ok(Ok(client)) => {
                self.proven.store(true, SeqCst);
                drop(gate);
                return Ok(client);
            }
            Ok(Err(e)) => match e {
                smb2::Error::Protocol { status: NtStatus::ACCESS_DENIED, command: Command::SessionSetup } => FsError::Auth,
                e => Fault::from(e).err,
            },
            Err(_) => FsError::Timeout,
        };
        if err == FsError::Auth {
            self.refused.store(true, SeqCst);
        }
        *lock(&self.failed) = Some((Instant::now(), err.clone()));
        Err(err)
    }

    /// The names of the shares; empty when the NAS keeps them to itself.
    async fn shares(&self) -> Result<Vec<String>> {
        // IPC$ is where the question is asked, so every account may open it
        let shares = self.with(Lane::List, "IPC$", |mut on| async move {
            self.wait(smb2::client::list_shares(&mut on.conn)).await
        });
        match shares.await {
            Ok(shares) => Ok(shares.into_iter().map(|s| s.name).collect()),
            // we are signed in, only this question is not answered
            Err(FsError::Denied | FsError::NotFound | FsError::Bad(_) | FsError::Other(_)) if self.proven.load(SeqCst) => {
                Ok(Vec::new())
            }
            Err(e) => Err(e),
        }
    }
}

// ---------------------------------------------------------------- reading a piece of a file

/// Reads `len` bytes from `offset` in blocks, several at a time.
async fn read_range(link: Arc<Link>, on: On, path: String, offset: u64, len: usize) -> Step<Vec<u8>> {
    let block = on.conn.params().map_or(65536, |p| p.max_read_size as usize).clamp(65536, BLOCK);
    if len <= block {
        return read_block(link, on, path, offset, len).await;
    }
    let mut out: Vec<u8> = Vec::with_capacity(len.min(32 * BLOCK));
    let mut waiting: BTreeMap<usize, Vec<u8>> = BTreeMap::new();
    let mut jobs = JoinSet::new();
    let mut next = 0;
    let mut end = len;
    loop {
        while next < end && jobs.len() < IN_FLIGHT {
            let (at, n) = (next, block.min(len - next));
            let (link, on, path) = (link.clone(), on.clone(), path.clone());
            jobs.spawn(async move { (at, n, read_block(link, on, path, offset + at as u64, n).await) });
            next += n;
        }
        let Some(done) = jobs.join_next().await else { break };
        let (at, n, data) = done.map_err(|e| FsError::Other(e.to_string()))?;
        let data = data?;
        if data.len() < n {
            end = end.min(at + data.len()); // the file ends here
        }
        waiting.insert(at, data);
        while let Some(data) = waiting.remove(&out.len()) {
            if data.is_empty() {
                break;
            }
            out.extend_from_slice(&data);
        }
    }
    out.truncate(end);
    Ok(out)
}

/// At most one block; shorter only at the end of the file.
async fn read_block(link: Arc<Link>, mut on: On, path: String, offset: u64, len: usize) -> Step<Vec<u8>> {
    let mut out = Vec::new();
    while out.len() < len {
        let at = offset + out.len() as u64;
        let (data, size) = if on.tree.is_dfs {
            // a DFS share wants its paths in another form, which only the crate's own calls know
            let reader = link.wait(open_file_reader(on.tree.clone(), on.conn.clone(), &path)).await?;
            (link.wait(reader.read_at(at, (len - out.len()) as u64)).await?, reader.size())
        } else {
            link.wait(read_once(&mut on, &path, at, (len - out.len()) as u32)).await?
        };
        if data.is_empty() {
            break;
        }
        *lock(&link.disk_at) = SystemTime::now();
        if out.is_empty() {
            out = data;
        } else {
            out.extend_from_slice(&data);
        }
        if offset + out.len() as u64 >= size {
            break;
        }
    }
    Ok(out)
}

/// Open, read and close in one round trip; hundreds of photo headers are read this way. Returns the data and the size of
/// the file. (The crate has this call only for whole files.)
async fn read_once(on: &mut On, path: &str, offset: u64, len: u32) -> smb2::Result<(Vec<u8>, u64)> {
    let create = CreateRequest {
        requested_oplock_level: OplockLevel::None,
        impersonation_level: ImpersonationLevel::Impersonation,
        desired_access: FileAccessMask::new(
            FileAccessMask::FILE_READ_DATA | FileAccessMask::FILE_READ_ATTRIBUTES | FileAccessMask::SYNCHRONIZE,
        ),
        file_attributes: 0,
        share_access: ShareAccess(
            ShareAccess::FILE_SHARE_READ | ShareAccess::FILE_SHARE_WRITE | ShareAccess::FILE_SHARE_DELETE,
        ),
        create_disposition: CreateDisposition::FileOpen,
        create_options: 0x40, // not a folder
        name: smb2::encode_path(path),
        create_contexts: vec![],
    };
    let read = ReadRequest {
        padding: 0x50,
        flags: 0,
        length: len,
        offset,
        file_id: FileId::SENTINEL,
        minimum_count: 0,
        channel: SMB2_CHANNEL_NONE,
        remaining_bytes: 0,
        read_channel_info: vec![],
    };
    let close = CloseRequest { flags: 0, file_id: FileId::SENTINEL };
    let tree_id = Some(on.tree.tree_id);
    let mut middle = smb2::client::CompoundOp::new(Command::Read, &read, tree_id);
    middle.credit_charge = CreditCharge(len.div_ceil(65536).max(1) as u16);
    let ops = [
        smb2::client::CompoundOp::new(Command::Create, &create, tree_id),
        middle,
        smb2::client::CompoundOp::new(Command::Close, &close, tree_id),
    ];
    let mut frames = on.conn.execute_compound(&ops).await?.into_iter();
    let mut next = || frames.next().unwrap_or(Err(smb2::Error::Disconnected));
    let (created, data, closed) = (next()?, next()?, next()?);
    if created.header.status != NtStatus::SUCCESS {
        return Err(smb2::Error::Protocol { status: created.header.status, command: Command::Create });
    }
    let file = CreateResponse::unpack(&mut ReadCursor::new(&created.body))?;
    if closed.header.status != NtStatus::SUCCESS {
        // servers fail the close together with a failed read, even one past the end of the file
        let _ = on.tree.close_handle(&mut on.conn, file.file_id).await;
    }
    match data.header.status {
        NtStatus::SUCCESS => Ok((ReadResponse::unpack(&mut ReadCursor::new(&data.body))?.data, file.end_of_file)),
        NtStatus::END_OF_FILE => Ok((Vec::new(), file.end_of_file)),
        status => Err(smb2::Error::Protocol { status, command: Command::Read }),
    }
}

// ---------------------------------------------------------------- a file being watched

/// An open file on the Play lane that survives a dropped connection.
struct PlaySource {
    link: Arc<Link>,
    share: String,
    rest: String,
    /// size and time at the first open: after a reconnect it has to be the same file
    version: Mutex<Option<(u64, u64)>>,
    current: tokio::sync::Mutex<Option<(u64, Arc<FileReader>)>>,
}

impl PlaySource {
    async fn reader(&self) -> Step<(u64, Arc<FileReader>)> {
        let slot = self.link.slot(Lane::Play);
        let mut current = self.current.lock().await;
        if let Some((id, reader)) = current.as_ref() {
            if *id == slot.id.load(SeqCst) && !idle(&slot.used, STALE) {
                return Ok((*id, reader.clone()));
            }
        }
        *current = None;
        let on = self.link.ready(slot, &self.share).await?;
        let reader = match self.link.wait(open_file_reader(on.tree, on.conn, &self.rest)).await {
            Ok(reader) => Arc::new(reader),
            Err(fault) => {
                if fault.lost {
                    self.link.discard(slot, on.id).await;
                }
                return Err(fault);
            }
        };
        if reader.info().is_directory {
            return Err(FsError::Bad("a folder, not a file".into()).into());
        }
        let version = (reader.size(), reader.info().modified.0);
        if *lock(&self.version).get_or_insert(version) != version {
            return Err(FsError::Bad("the file has changed on the NAS".into()).into());
        }
        *lock(&slot.used) = SystemTime::now();
        *current = Some((on.id, reader.clone()));
        Ok((on.id, reader))
    }

    async fn read_from(&self, offset: u64, len: usize) -> Step<Vec<u8>> {
        let slot = self.link.slot(Lane::Play);
        let (id, reader) = self.reader().await?;
        match self.link.wait(reader.read_at(offset, len as u64)).await {
            Ok(data) => {
                *lock(&slot.used) = SystemTime::now();
                *lock(&self.link.disk_at) = SystemTime::now();
                Ok(data)
            }
            Err(fault) => {
                if fault.lost {
                    self.link.discard(slot, id).await;
                }
                Err(fault)
            }
        }
    }
}

type Reading = Pin<Box<dyn Future<Output = Step<Vec<u8>>> + Send>>;

/// Where [`ReadAhead`] takes its bytes from. After a fault with `again` the next call tries a new connection.
trait Source: Send + Sync + 'static {
    fn read(self: Arc<Self>, offset: u64, len: usize) -> Reading;
}

impl Source for PlaySource {
    fn read(self: Arc<Self>, offset: u64, len: usize) -> Reading {
        Box::pin(async move { self.link.until_closed(self.read_from(offset, len)).await })
    }
}

/// A file read in blocks ahead of whoever watches it. Two positions are kept, because players jump: an MP4 has its index
/// at the end, and badly interleaved files are read in two places in turn. A jump asks only for the block it needs;
/// reading on from there reaches further ahead with every block. The position left behind keeps what it has, gets
/// nothing new, and is forgotten after a few blocks.
pub struct ReadAhead {
    shared: Arc<Shared>,
}

struct Shared {
    source: Arc<dyn Source>,
    handle: Handle,
    size: u64,
    state: Mutex<State>,
    changed: Condvar,
}

#[derive(Default)]
struct State {
    closed: bool,
    blocks: BTreeMap<u64, Block>,
    /// newest first, at most two
    heads: Vec<Head>,
    /// blocks that threads are waiting for right now, and how many threads
    wanted: BTreeMap<u64, usize>,
    /// tells an old request for a block from a newer one
    tickets: u64,
}

enum Block {
    Loading(u64, AbortHandle),
    Ready(Arc<Vec<u8>>),
    Failed(FsError),
}

struct Head {
    pos: u64,
    /// blocks to have or to ask for, the current one included
    depth: u64,
    /// blocks read at the other position since the last read here
    age: u32,
}

/// The other position is given up after this many blocks.
const FORGET: u32 = 4;

const B: u64 = BLOCK as u64;

impl State {
    /// Moves the head that is reading here to the front, or starts a new one.
    fn turn(&mut self, pos: u64) {
        let near = |h: &Head| (h.pos / B).saturating_sub(1) <= pos / B && pos / B <= h.pos / B + h.depth;
        let head = match self.heads.iter().position(near) {
            Some(i) => {
                let mut head = self.heads.remove(i);
                if pos / B > head.pos / B {
                    head.depth = (head.depth * 2).min(MAX_DEPTH);
                    self.heads.iter_mut().for_each(|other| other.age += 1);
                    self.heads.retain(|other| other.age < FORGET);
                } else if pos % B >= B / 2 {
                    head.depth = head.depth.max(2);
                }
                head.pos = pos;
                head.age = 0;
                head
            }
            None => {
                if self.heads.len() == 2 {
                    // the less it has read, the less it is worth; of equals the older one goes
                    let victim = usize::from(self.heads[1].depth <= self.heads[0].depth);
                    self.heads.remove(victim);
                }
                Head { pos, depth: 1, age: 0 }
            }
        };
        self.heads.insert(0, head);
    }

    /// Drops what nobody needs any more and returns the blocks to ask for now.
    fn plan(&mut self, blocks: u64) -> Vec<u64> {
        let urgent: Vec<u64> = self.wanted.keys().copied().collect();
        let mut keep = urgent.clone();
        let add = |list: &mut Vec<u64>, b: u64| {
            if b < blocks && list.len() < KEEP && !list.contains(&b) {
                list.push(b);
            }
        };
        let range = |head: &Head| head.pos / B..head.pos / B + head.depth;
        // what is here already goes first, or two positions read in turn would throw out each other's blocks
        for b in self.heads.iter().flat_map(range).filter(|b| self.blocks.contains_key(b)) {
            add(&mut keep, b);
        }
        for b in self.heads.first().into_iter().flat_map(range) {
            add(&mut keep, b);
        }
        // players step back a little now and then
        for b in self.heads.iter().filter_map(|h| (h.pos / B).checked_sub(1)).filter(|b| self.blocks.contains_key(b)) {
            add(&mut keep, b);
        }
        self.blocks.retain(|b, block| {
            let stays = keep.contains(b);
            if let (false, Block::Loading(_, task)) = (stays, &*block) {
                task.abort();
            }
            stays
        });
        let mut loading = self.blocks.values().filter(|b| matches!(b, Block::Loading(..))).count();
        let mut ask = Vec::new();
        for b in keep {
            let now = urgent.contains(&b);
            if !self.blocks.contains_key(&b) && (now || loading < IN_FLIGHT) {
                loading += 1;
                ask.push(b);
            }
        }
        ask
    }

    fn close(&mut self) {
        self.closed = true;
        for block in self.blocks.values() {
            if let Block::Loading(_, task) = block {
                task.abort();
            }
        }
        self.blocks.clear();
    }
}

impl Shared {
    fn pump(self: &Arc<Self>, state: &mut State) {
        for b in state.plan(self.size.div_ceil(B)) {
            state.tickets += 1;
            let ticket = state.tickets;
            let shared = self.clone();
            // the task cannot store its result before we have stored its handle: we hold the lock
            let task = self.handle.spawn(async move {
                let failed = Err(FsError::Other("the request broke off".into()));
                let mut arrival = Arrival { shared, block: b, ticket, result: failed };
                arrival.result = arrival.shared.load(b).await;
            });
            state.blocks.insert(b, Block::Loading(ticket, task.abort_handle()));
        }
    }

    /// One block, whole unless the file has become shorter; once more after a dropped connection.
    async fn load(&self, b: u64) -> Result<Vec<u8>> {
        let start = b * B;
        let len = B.min(self.size - start) as usize;
        let mut out = Vec::new();
        let mut again = true;
        while out.len() < len {
            match self.source.clone().read(start + out.len() as u64, len - out.len()).await {
                Ok(data) if data.is_empty() => break,
                Ok(data) if out.is_empty() => out = data,
                Ok(data) => out.extend_from_slice(&data),
                Err(fault) if fault.again && again => again = false,
                Err(fault) => return Err(fault.err),
            }
        }
        Ok(out)
    }

    /// Waits for the block with `pos` in it.
    fn block(self: &Arc<Self>, pos: u64) -> Result<Arc<Vec<u8>>> {
        let b = pos / B;
        let mut state = lock(&self.state);
        state.turn(pos);
        // an old failure, met before anybody needed the block, is no reason not to try now
        if let Some(Block::Failed(_)) = state.blocks.get(&b) {
            state.blocks.remove(&b);
        }
        *state.wanted.entry(b).or_insert(0) += 1;
        let result = loop {
            if state.closed {
                break Err(FsError::Cancelled);
            }
            match state.blocks.get(&b) {
                Some(Block::Ready(data)) => break Ok(data.clone()),
                Some(Block::Failed(e)) => break Err(e.clone()),
                Some(Block::Loading(..)) => {
                    state = self.changed.wait(state).unwrap_or_else(|e| e.into_inner());
                }
                None => self.pump(&mut state),
            }
        };
        if let Some(n) = state.wanted.get_mut(&b) {
            *n -= 1;
            if *n == 0 {
                state.wanted.remove(&b);
            }
        }
        if result.is_ok() {
            self.pump(&mut state);
        }
        result
    }
}

/// Stores what came of a request when the request ends in any way, a panic included: a reader may be waiting for it.
struct Arrival {
    shared: Arc<Shared>,
    block: u64,
    ticket: u64,
    result: Result<Vec<u8>>,
}

impl Drop for Arrival {
    fn drop(&mut self) {
        let result = std::mem::replace(&mut self.result, Err(FsError::Cancelled));
        let mut state = lock(&self.shared.state);
        if !matches!(state.blocks.get(&self.block), Some(Block::Loading(t, _)) if *t == self.ticket) {
            return; // nobody wants it any more
        }
        let good = result.is_ok();
        state.blocks.insert(self.block, result.map_or_else(Block::Failed, |data| Block::Ready(Arc::new(data))));
        if good {
            self.shared.pump(&mut state);
        }
        drop(state);
        self.shared.changed.notify_all();
    }
}

impl ReadAhead {
    fn new(source: Arc<dyn Source>, size: u64, handle: Handle) -> ReadAhead {
        let shared = Shared { source, handle, size, state: Default::default(), changed: Condvar::new() };
        ReadAhead { shared: Arc::new(shared) }
    }

    /// Ends reads in progress with `Cancelled`; so do all later ones.
    pub fn cancel(&self) {
        lock(&self.shared.state).close();
        self.shared.changed.notify_all();
    }
}

impl Drop for ReadAhead {
    fn drop(&mut self) {
        self.cancel();
    }
}

impl File for ReadAhead {
    fn size(&self) -> u64 {
        self.shared.size
    }

    fn read_at(&self, offset: u64, buf: &mut [u8]) -> Result<usize> {
        let len = self.shared.size.saturating_sub(offset).min(buf.len() as u64) as usize;
        let mut done = 0;
        while done < len {
            let pos = offset + done as u64;
            let block = self.shared.block(pos)?;
            let from = (pos % B) as usize;
            if from >= block.len() {
                break; // the file has become shorter
            }
            let n = (block.len() - from).min(len - done);
            buf[done..done + n].copy_from_slice(&block[from..from + n]);
            done += n;
        }
        Ok(done)
    }
}

/// A panic in one call must not make all later ones panic too.
fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicIsize;

    /// A slow file of `size` bytes whose byte at `i` is [`byte`]; notes what is asked of it.
    struct Fake {
        size: u64,
        delay: Duration,
        /// most bytes per answer
        short: usize,
        /// how many of the next requests find the connection dropped
        drops: AtomicIsize,
        error: Mutex<Option<FsError>>,
        /// the next request panics, as a mistake in the SMB crate would
        breaks: AtomicBool,
        asked: Mutex<Vec<u64>>,
        running: AtomicUsize,
        most: AtomicUsize,
    }

    fn byte(i: u64) -> u8 {
        (i ^ (i >> 8) ^ (i >> 20)) as u8
    }

    impl Fake {
        fn new(blocks: u64, extra: u64) -> Arc<Fake> {
            Arc::new(Fake {
                size: blocks * B + extra,
                delay: Duration::from_millis(3),
                short: usize::MAX,
                drops: AtomicIsize::new(0),
                error: Mutex::new(None),
                breaks: AtomicBool::new(false),
                asked: Default::default(),
                running: AtomicUsize::new(0),
                most: AtomicUsize::new(0),
            })
        }

        fn asked(&self) -> Vec<u64> {
            let mut v: Vec<u64> = lock(&self.asked).iter().map(|o| o / B).collect();
            v.sort();
            v
        }
    }

    struct Running(Arc<Fake>);

    impl Drop for Running {
        fn drop(&mut self) {
            self.0.running.fetch_sub(1, SeqCst);
        }
    }

    impl Source for Fake {
        fn read(self: Arc<Self>, offset: u64, len: usize) -> Reading {
            Box::pin(async move {
                lock(&self.asked).push(offset);
                self.most.fetch_max(self.running.fetch_add(1, SeqCst) + 1, SeqCst);
                let me = Running(self);
                tokio::time::sleep(me.0.delay).await;
                assert!(!me.0.breaks.swap(false, SeqCst), "on purpose");
                if me.0.drops.fetch_sub(1, SeqCst) > 0 {
                    return Err(Fault { err: FsError::Offline("dropped".into()), lost: true, again: true });
                }
                if let Some(e) = lock(&me.0.error).clone() {
                    return Err(e.into());
                }
                let end = me.0.size.min(offset + len.min(me.0.short) as u64);
                Ok((offset..end).map(byte).collect())
            })
        }
    }

    fn runtime() -> Runtime {
        tokio::runtime::Builder::new_multi_thread().worker_threads(2).enable_all().build().unwrap()
    }

    fn open(fake: &Arc<Fake>, rt: &Runtime) -> ReadAhead {
        ReadAhead::new(fake.clone(), fake.size, rt.handle().clone())
    }

    fn expect(file: &ReadAhead, offset: u64, len: usize) {
        let mut buf = vec![0; len];
        let n = file.read_at(offset, &mut buf).unwrap();
        assert_eq!(n as u64, (len as u64).min(file.size().saturating_sub(offset)), "length at {offset}");
        assert!(buf[..n].iter().enumerate().all(|(i, b)| *b == byte(offset + i as u64)), "bytes at {offset}");
    }

    fn settle(file: &ReadAhead) {
        for _ in 0..2000 {
            if !lock(&file.shared.state).blocks.values().any(|b| matches!(b, Block::Loading(..))) {
                return;
            }
            std::thread::sleep(Duration::from_millis(1));
        }
        panic!("still loading");
    }

    fn held(file: &ReadAhead) -> Vec<u64> {
        lock(&file.shared.state).blocks.keys().copied().collect()
    }

    #[test]
    fn sequential_reading_asks_every_block_once() {
        let (rt, fake) = (runtime(), Fake::new(12, 777));
        let file = open(&fake, &rt);
        let mut at = 0;
        while at < fake.size {
            expect(&file, at, 300_000);
            assert!(held(&file).len() <= KEEP);
            at += 300_000;
        }
        assert_eq!(fake.asked(), (0..=12).collect::<Vec<_>>());
        assert!(fake.most.load(SeqCst) <= IN_FLIGHT);
        assert!(fake.most.load(SeqCst) >= 2, "never read ahead");
        assert_eq!(file.read_at(fake.size, &mut [0; 10]).unwrap(), 0);
        assert_eq!(file.read_at(fake.size + 5 * B, &mut [0; 10]).unwrap(), 0);
        assert_eq!(file.read_at(0, &mut []).unwrap(), 0);
    }

    #[test]
    fn one_read_may_span_blocks_and_the_end() {
        let (rt, fake) = (runtime(), Fake::new(3, 10));
        let file = open(&fake, &rt);
        expect(&file, 5, 4 * BLOCK);
    }

    #[test]
    fn empty_file() {
        let (rt, fake) = (runtime(), Fake::new(0, 0));
        assert_eq!(open(&fake, &rt).read_at(0, &mut [0; 4]).unwrap(), 0);
        assert!(fake.asked().is_empty());
    }

    #[test]
    fn a_look_at_a_place_asks_for_one_block() {
        let (rt, fake) = (runtime(), Fake::new(100, 0));
        let file = open(&fake, &rt);
        expect(&file, 50 * B + 10, 1000);
        settle(&file);
        assert_eq!(fake.asked(), [50]);
    }

    #[test]
    fn a_seek_leaves_the_old_place_alone() {
        let (rt, fake) = (runtime(), Fake::new(200, 0));
        let file = open(&fake, &rt);
        for i in 0..20 {
            expect(&file, i * B / 2, BLOCK / 2);
        }
        settle(&file);
        let before = fake.asked().last().copied().unwrap();
        for i in 0..20 {
            expect(&file, 100 * B + i * B / 2, BLOCK / 2);
        }
        settle(&file);
        let late = fake.asked().into_iter().filter(|b| *b > before && *b < 100).count();
        assert_eq!(late, 0, "went on reading ahead at the old place");
        assert!(held(&file).len() <= KEEP);
    }

    #[test]
    fn a_look_at_the_tail_keeps_the_read_ahead() {
        let (rt, fake) = (runtime(), Fake::new(100, 0));
        let file = open(&fake, &rt);
        for i in 0..8 {
            expect(&file, i * B, BLOCK);
        }
        settle(&file);
        // two looks at the index, at places that are far from each other
        expect(&file, 99 * B, 4000);
        expect(&file, 90 * B, 4000);
        for i in 8..12 {
            expect(&file, i * B, BLOCK);
        }
        settle(&file);
        let asked = fake.asked();
        let mut once = asked.clone();
        once.dedup();
        assert_eq!(asked, once, "a block was asked for twice");
    }

    #[test]
    fn two_places_in_turn() {
        let (rt, fake) = (runtime(), Fake::new(200, 0));
        let file = open(&fake, &rt);
        for i in 0..40u64 {
            expect(&file, i * B / 4, 1000);
            expect(&file, 150 * B + i * B / 4, 1000);
        }
        let asked = fake.asked();
        assert!(asked.len() < 45, "{} requests for 20 blocks", asked.len());
    }

    #[test]
    fn short_answers_are_completed() {
        let rt = runtime();
        let mut fake = Fake::new(2, 123);
        Arc::get_mut(&mut fake).unwrap().short = 400_000;
        expect(&open(&fake, &rt), 0, 3 * BLOCK);
    }

    #[test]
    fn a_file_that_became_shorter_ends_early() {
        let (rt, fake) = (runtime(), Fake::new(1, 100));
        let file = ReadAhead::new(fake.clone(), 3 * B, rt.handle().clone());
        assert_eq!(file.read_at(0, &mut vec![0; 3 * BLOCK]).unwrap() as u64, fake.size);
    }

    #[test]
    fn a_dropped_connection_is_not_noticed() {
        let (rt, fake) = (runtime(), Fake::new(20, 0));
        let file = open(&fake, &rt);
        for i in 0..20 {
            if i % 5 == 1 {
                settle(&file);
                fake.drops.store(1, SeqCst);
            }
            expect(&file, i * B, BLOCK);
        }
    }

    #[test]
    fn a_failure_is_told_once_and_then_tried_again() {
        let (rt, fake) = (runtime(), Fake::new(20, 0));
        let file = open(&fake, &rt);
        for i in 0..4 {
            expect(&file, i * B, BLOCK);
        }
        settle(&file);
        *lock(&fake.error) = Some(FsError::Timeout);
        assert_eq!(file.read_at(15 * B, &mut [0; 10]), Err(FsError::Timeout));
        *lock(&fake.error) = None;
        expect(&file, 15 * B, 10);
        // gone for longer than one attempt
        fake.drops.store(2, SeqCst);
        assert!(matches!(file.read_at(18 * B, &mut [0; 10]), Err(FsError::Offline(_))));
        expect(&file, 18 * B, 10);
    }

    #[test]
    fn a_panic_is_an_error_and_not_an_endless_wait() {
        let (rt, fake) = (runtime(), Fake::new(20, 0));
        let file = open(&fake, &rt);
        fake.breaks.store(true, SeqCst);
        assert!(matches!(file.read_at(3 * B, &mut [0; 10]), Err(FsError::Other(_))));
        expect(&file, 3 * B, 10);
    }

    /// 12.5 GiB: more than 32 bits can count, and the television is a 32-bit machine.
    #[test]
    fn a_huge_file() {
        let (rt, fake) = (runtime(), Fake::new(12_800, 777));
        let file = open(&fake, &rt);
        assert_eq!(file.size(), 12_800 * B + 777);
        for at in [(1 << 31) - 5, (1 << 32) - 5, (1 << 32) + 5, 3 << 32, fake.size - 100] {
            expect(&file, at, 1000);
        }
        assert_eq!(file.read_at(fake.size, &mut [0; 10]).unwrap(), 0);
        assert_eq!(file.read_at(u64::MAX, &mut [0; 10]).unwrap(), 0);
    }

    #[test]
    fn a_failure_ahead_of_time_does_not_reach_the_reader() {
        let (rt, fake) = (runtime(), Fake::new(20, 0));
        let file = open(&fake, &rt);
        expect(&file, 0, BLOCK);
        settle(&file);
        *lock(&fake.error) = Some(FsError::Timeout);
        // the next block is still good or comes as an error; either way the ones after it fail unseen
        let _ = file.read_at(B, &mut vec![0; BLOCK]);
        settle(&file);
        *lock(&fake.error) = None;
        for i in 1..8 {
            expect(&file, i * B, BLOCK);
        }
    }

    #[test]
    fn closing_ends_a_waiting_read() {
        let rt = runtime();
        let mut fake = Fake::new(20, 0);
        Arc::get_mut(&mut fake).unwrap().delay = Duration::from_secs(60);
        let file = Arc::new(open(&fake, &rt));
        let reader = file.clone();
        let waiting = std::thread::spawn(move || reader.read_at(0, &mut [0; 10]));
        while fake.asked().is_empty() {
            std::thread::sleep(Duration::from_millis(1));
        }
        let started = Instant::now();
        file.cancel();
        assert_eq!(waiting.join().unwrap(), Err(FsError::Cancelled));
        assert!(started.elapsed() < Duration::from_secs(5));
        assert_eq!(file.read_at(0, &mut [0; 10]), Err(FsError::Cancelled));
        for _ in 0..2000 {
            if fake.running.load(SeqCst) == 0 {
                return;
            }
            std::thread::sleep(Duration::from_millis(1));
        }
        panic!("the request went on after the close");
    }

    #[test]
    fn many_threads() {
        let (rt, fake) = (runtime(), Fake::new(40, 0));
        let file = open(&fake, &rt);
        std::thread::scope(|s| {
            for t in 0..6u64 {
                let file = &file;
                s.spawn(move || {
                    for i in 0..12 {
                        expect(file, ((t * 7 + i) % 40) * B + 17, 5000);
                    }
                });
            }
        });
    }

    #[test]
    fn paths_and_times() {
        assert_eq!(split("/Media/a/b c.jpg"), ("Media", "a/b c.jpg"));
        assert_eq!(split("/Media"), ("Media", ""));
        assert_eq!(split("/"), ("", ""));
        assert_eq!(named("/").unwrap_err(), FsError::NotFound);
        assert_eq!(unix(FileTime(116_444_736_000_000_000 + 15_000_000)), 1);
        assert_eq!(unix(FileTime(0)), 0);
        assert_eq!(unix(FileTime(116_444_736_000_000_000 - 100_000_000)), -10);
    }

    #[test]
    fn errors_get_the_right_code() {
        let code = |status| {
            let f = Fault::from(smb2::Error::Protocol { status, command: Command::Create });
            (f.err.code(), f.lost, f.again)
        };
        assert_eq!(code(NtStatus::LOGON_FAILURE), ("auth", true, false));
        assert_eq!(code(NtStatus::ACCESS_DENIED), ("denied", false, false));
        assert_eq!(code(NtStatus::OBJECT_NAME_NOT_FOUND), ("notfound", false, false));
        assert_eq!(code(NtStatus::NETWORK_NAME_DELETED), ("offline", true, true));
        assert_eq!(code(NtStatus::FILE_IS_A_DIRECTORY), ("bad", false, false));
        assert_eq!(Fault::from(smb2::Error::Timeout).err, FsError::Timeout);
        assert!(!Fault::from(smb2::Error::Timeout).again);
    }

    #[test]
    fn the_last_owner_may_be_a_task_of_the_runtime() {
        let config = SmbConfig { host: "127.0.0.1".into(), port: 9, user: String::new(), password: String::new() };
        let link = SmbFs::new(config).unwrap().link.clone();
        let (tx, rx) = std::sync::mpsc::channel();
        let handle = link.handle();
        handle.spawn(async move {
            tokio::time::sleep(Duration::from_millis(20)).await;
            drop(link);
            tx.send(()).unwrap();
        });
        rx.recv_timeout(Duration::from_secs(5)).expect("dropping the runtime inside itself panicked");
    }
}
