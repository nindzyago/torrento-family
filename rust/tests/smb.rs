//! smb.rs against a server: always against a tiny one written here, which can also misbehave on command, and against a
//! real one when SMB_TEST=host:port:user:password:share names it (its share is filled by make_share.sh).
use std::collections::BTreeMap;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicIsize, AtomicU64, AtomicUsize, Ordering::SeqCst};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use familycore::dirfs::DirFs;
use familycore::fs::{Entry, File, Fs, FsError, Lane};
use familycore::smb::{SmbConfig, SmbFs};
use smb2::msg::close::{CloseRequest, CloseResponse};
use smb2::msg::create::{CreateAction, CreateDisposition, CreateRequest, CreateResponse};
use smb2::msg::directory_info::{pack_entries, DirectoryInfoEntry};
use smb2::msg::header::{ErrorResponse, Header};
use smb2::msg::negotiate::NegotiateResponse;
use smb2::msg::query_directory::{QueryDirectoryRequest, QueryDirectoryResponse};
use smb2::msg::query_info::{QueryInfoRequest, QueryInfoResponse};
use smb2::msg::read::{ReadRequest, ReadResponse};
use smb2::msg::session_setup::{SessionFlags, SessionSetupResponse};
use smb2::msg::tree_connect::{ShareType, TreeConnectRequest, TreeConnectResponse};
use smb2::pack::{FileTime, Guid, Pack, ReadCursor, Unpack, WriteCursor};
use smb2::types::flags::{Capabilities, FileAccessMask, SecurityMode, ShareCapabilities, ShareFlags};
use smb2::types::status::NtStatus;
use smb2::types::{Command, Dialect, FileId, OplockLevel, SessionId, TreeId};

const VIDEO: &str = "Trips/2024 Island/video.mp4";
const VIDEO_SIZE: usize = 12 * 1024 * 1024 + 123;
/// `Lake 23/25 ` in Finder
const LAKE: &str = "Lake 23\u{f022}25\u{f028}";
const NOON: i64 = 1_710_504_000; // 2024-03-15 12:00 UTC

fn pattern(range: std::ops::Range<usize>) -> Vec<u8> {
    range.map(|i| b"0123456789abcdef\n"[i % 17]).collect()
}

/// What make_share.sh makes, by path.
fn tree() -> BTreeMap<String, Vec<u8>> {
    let mut t = BTreeMap::new();
    let mut put = |path: String, data: &[u8]| t.insert(path, data.to_vec());
    put("Trips/2024 Island/IMG_1.jpg".into(), b"picture one");
    put("Trips/2024 Island/IMG_2.jpg".into(), b"picture two");
    put("Trips/2024 Island/empty.jpg".into(), b"");
    put(VIDEO.into(), &pattern(0..VIDEO_SIZE));
    put(format!("Trips/{LAKE}/why\u{f025}.jpg"), b"water");
    put("Trips/Дача Ёлки/e\u{301}te\u{301}.jpg".into(), b"snow");
    for i in 1..=1500 {
        put(format!("Many/{i:04} a name long enough to need several answers.jpg"), b"x");
    }
    t
}

fn names(entries: &[Entry]) -> Vec<&str> {
    let mut v: Vec<&str> = entries.iter().map(|e| e.name.as_str()).collect();
    v.sort();
    v
}

/// Everything the app does with a file server, on the tree of make_share.sh.
fn exercise(fs: &dyn Fs, share: &str) {
    let path = |p: &str| format!("/{share}/{p}");
    assert_eq!(names(&fs.list(&path("")).unwrap()), ["Many", "Trips"]);
    let trips = fs.list(&path("Trips")).unwrap();
    assert_eq!(names(&trips), ["2024 Island", LAKE, "Дача Ёлки"]);
    assert!(trips.iter().all(|e| e.dir && e.size == 0));
    let many = fs.list(&path("Many")).unwrap();
    assert_eq!(many.len(), 1500);
    assert!(many.iter().all(|e| !e.dir && e.size == 1));

    let island = fs.list(&path("Trips/2024 Island")).unwrap();
    assert_eq!(names(&island), ["IMG_1.jpg", "IMG_2.jpg", "empty.jpg", "video.mp4"]);
    let one = island.iter().find(|e| e.name == "IMG_1.jpg").unwrap();
    assert_eq!((one.size, one.mtime), (11, NOON));
    assert_eq!(&fs.stat(&path("Trips/2024 Island/IMG_1.jpg")).unwrap(), one);
    assert!(fs.stat(&path("Trips")).unwrap().dir);

    // names go back exactly as they came
    let house = fs.list(&path("Trips/Дача Ёлки")).unwrap();
    let photo = format!("{}/{}", path("Trips/Дача Ёлки"), house[0].name);
    assert_eq!(fs.read(Lane::Head, &photo, 0, 100).unwrap(), b"snow");
    let lake = fs.list(&path(&format!("Trips/{LAKE}"))).unwrap();
    assert_eq!(names(&lake), ["why\u{f025}.jpg"]);
    let photo = path(&format!("Trips/{LAKE}/{}", lake[0].name));
    assert_eq!(fs.read(Lane::Head, &photo, 0, 100).unwrap(), b"water");
    assert_eq!((fs.stat(&photo).unwrap().size, fs.open(&photo).unwrap().size()), (5, 5));

    let read = |lane, p: &str, offset, len| fs.read(lane, &path(p), offset, len);
    assert_eq!(read(Lane::List, "Trips/2024 Island/IMG_2.jpg", 0, 11).unwrap(), b"picture two");
    assert_eq!(read(Lane::List, "Trips/2024 Island/IMG_2.jpg", 8, 1000).unwrap(), b"two");
    assert_eq!(read(Lane::List, "Trips/2024 Island/IMG_2.jpg", 11, 10).unwrap(), b"");
    assert_eq!(read(Lane::List, "Trips/2024 Island/IMG_2.jpg", 5000, 10).unwrap(), b"");
    assert_eq!(read(Lane::Head, "Trips/2024 Island/empty.jpg", 0, 65536).unwrap(), b"");
    assert_eq!(read(Lane::Head, VIDEO, 0, 0).unwrap(), b"");
    assert_eq!(read(Lane::Head, VIDEO, 3_000_001, 65536).unwrap(), pattern(3_000_001..3_065_537));
    assert!(read(Lane::Head, VIDEO, 0, VIDEO_SIZE).unwrap() == pattern(0..VIDEO_SIZE));
    assert!(read(Lane::Head, VIDEO, 7, 5_000_000).unwrap() == pattern(7..5_000_007));
    assert!(read(Lane::Head, VIDEO, 9_000_000, 40_000_000).unwrap() == pattern(9_000_000..VIDEO_SIZE));

    let video = fs.open(&path(VIDEO)).unwrap();
    assert_eq!(video.size(), VIDEO_SIZE as u64);
    assert!(read_all(&*video, 200_000) == pattern(0..VIDEO_SIZE));
    let mut tail = vec![0; 500];
    assert_eq!(video.read_at(VIDEO_SIZE as u64 - 100, &mut tail).unwrap(), 100);
    assert_eq!(&tail[..100], pattern(VIDEO_SIZE - 100..VIDEO_SIZE));

    assert_eq!(fs.list(&path("Nowhere")).unwrap_err(), FsError::NotFound);
    assert_eq!(fs.stat(&path("Trips/none.jpg")).unwrap_err(), FsError::NotFound);
    assert_eq!(read(Lane::Head, "Trips/none.jpg", 0, 10).unwrap_err(), FsError::NotFound);
    assert_eq!(fs.open(&path("Trips/none.mp4")).err(), Some(FsError::NotFound));
    assert_eq!(fs.list("/No such share").unwrap_err(), FsError::NotFound);
    for r in [read(Lane::Head, "Trips", 0, 10).map(drop), fs.open(&path("Trips")).map(drop)] {
        assert!(matches!(r, Err(FsError::Bad(_))), "a folder was read as a file: {r:?}");
    }

    // four at once, as the grid does
    std::thread::scope(|s| {
        for t in 0..4usize {
            s.spawn(move || {
                for i in 0..10 {
                    let at = (t * 1_000_003 + i * 70_001) % 9_000_000;
                    let data = fs.read(Lane::Head, &format!("/{share}/{VIDEO}"), at as u64, 65536).unwrap();
                    assert!(data == pattern(at..at + 65536));
                }
            });
        }
    });
}

/// Deleting, on a folder `Delete` of the share with what [fill] puts there.
fn exercise_remove(fs: &dyn Fs, share: &str) {
    let path = |p: &str| format!("/{share}/Delete/{p}");
    let there = || names(&fs.list(&format!("/{share}/Delete")).unwrap()).iter().map(|n| n.to_string()).collect::<Vec<_>>();
    assert_eq!(there(), ["Папка", "one.jpg", "two.jpg", "why\u{f025}.jpg"].map(String::from).into_iter().collect::<std::collections::BTreeSet<_>>().into_iter().collect::<Vec<_>>());
    fs.remove(&path("one.jpg")).unwrap();
    fs.remove(&path("why\u{f025}.jpg")).unwrap();
    assert_eq!(there(), ["two.jpg", "Папка"]);
    assert_eq!(fs.remove(&path("one.jpg")).unwrap_err(), FsError::NotFound);
    // a folder is never deleted, not even an empty one
    assert!(matches!(fs.remove(&path("Папка")), Err(FsError::Bad(_))));
    for p in ["", "/", &format!("/{share}"), &format!("/{share}/")] {
        assert!(fs.remove(p).is_err(), "{p}");
    }
    assert_eq!(there(), ["two.jpg", "Папка"]);
}

fn fill(dir: &std::path::Path) {
    std::fs::create_dir_all(dir.join("Delete/Папка")).unwrap();
    for n in ["one.jpg", "two.jpg", "why\u{f025}.jpg"] {
        std::fs::write(dir.join("Delete").join(n), n).unwrap();
    }
}

fn read_all(file: &dyn File, piece: usize) -> Vec<u8> {
    let (mut out, mut buf) = (Vec::new(), vec![0; piece]);
    loop {
        match file.read_at(out.len() as u64, &mut buf).unwrap() {
            0 => return out,
            n => out.extend_from_slice(&buf[..n]),
        }
    }
}

// ---------------------------------------------------------------- the tests

#[test]
fn a_real_server() {
    let Ok(server) = std::env::var("SMB_TEST") else {
        eprintln!("SMB_TEST is not set, no real server to test against");
        return;
    };
    let parts: Vec<&str> = server.split(':').collect();
    let [host, port, user, password, share] = parts[..] else { panic!("SMB_TEST=host:port:user:password:share") };
    let connect = |password: &str| {
        let (host, user, password) = (host.into(), user.into(), password.into());
        SmbFs::new(SmbConfig { host, port: port.parse().unwrap(), user, password }).unwrap()
    };
    let fs = connect(password);
    let shares = fs.check().unwrap();
    assert!(shares.is_empty() || shares.iter().any(|s| s == share), "{shares:?}");
    exercise(&fs, share);
    let wrong = connect("not the password");
    assert_eq!(wrong.check().unwrap_err(), FsError::Auth);
    assert_eq!(wrong.list(&format!("/{share}")).unwrap_err(), FsError::Auth);
}

#[test]
fn a_local_folder() {
    let dir = std::env::temp_dir().join(format!("familycore-share-{}", std::process::id()));
    let script = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/make_share.sh");
    let made = std::process::Command::new("bash").arg(script).arg(&dir).status().unwrap();
    assert!(made.success());
    let result = std::panic::catch_unwind(|| exercise(&DirFs::new(&dir, "Media"), "Media"));
    std::fs::remove_dir_all(&dir).unwrap();
    result.unwrap();
}

#[test]
fn deletes_in_a_local_folder() {
    let dir = std::env::temp_dir().join(format!("familycore-delete-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    fill(&dir);
    let result = std::panic::catch_unwind(|| exercise_remove(&DirFs::new(&dir, "Media"), "Media"));
    std::fs::remove_dir_all(&dir).unwrap();
    result.unwrap();
}

/// SMB_TEST_DELETE=share:folder names a share of the server of SMB_TEST that may be written to, and where it lies here.
#[test]
fn deletes_on_a_real_server() {
    let (Ok(server), Ok(place)) = (std::env::var("SMB_TEST"), std::env::var("SMB_TEST_DELETE")) else {
        eprintln!("SMB_TEST_DELETE is not set, no share to delete from");
        return;
    };
    let parts: Vec<&str> = server.split(':').collect();
    let [host, port, user, password, read_only] = parts[..] else { panic!("SMB_TEST=host:port:user:password:share") };
    let (share, dir) = place.split_once(':').expect("SMB_TEST_DELETE=share:folder");
    let fs = SmbFs::new(SmbConfig { host: host.into(), port: port.parse().unwrap(), user: user.into(), password: password.into() }).unwrap();
    fill(std::path::Path::new(dir));
    exercise_remove(&fs, share);
    // an account that may only read
    assert_eq!(fs.remove(&format!("/{read_only}/Trips/2024 Island/IMG_2.jpg")).unwrap_err(), FsError::Denied);
    assert_eq!(fs.read(Lane::List, &format!("/{read_only}/Trips/2024 Island/IMG_2.jpg"), 0, 11).unwrap(), b"picture two");
}

#[test]
fn the_small_server() {
    let server = Server::start();
    exercise(&server.fs(), "Media");
}

#[test]
fn lanes_have_their_own_connections_and_keep_them() {
    let server = Server::start();
    let fs = server.fs();
    for _ in 0..3 {
        fs.list("/Media/Trips").unwrap();
    }
    assert_eq!(server.s.connections.load(SeqCst), 1);
    for _ in 0..3 {
        fs.read(Lane::Head, "/Media/Trips/2024 Island/IMG_1.jpg", 0, 10).unwrap();
    }
    assert_eq!(server.s.connections.load(SeqCst), 2);
}

/// A concert of 12.5 GB: every offset past 4 GiB has to arrive whole. (The made up bytes need a 64-bit test machine.)
#[test]
#[cfg(target_pointer_width = "64")]
fn a_huge_video() {
    let server = Server::start();
    let size = 12_500_000_123usize;
    server.s.huge.store(size as u64, SeqCst);
    let (fs, path) = (server.fs(), format!("/Media/{VIDEO}"));
    let stat = fs.stat(&path).unwrap();
    assert_eq!(stat.size, size as u64);
    let video = fs.open(&path).unwrap();
    assert_eq!(video.size(), size as u64);
    for at in [(1usize << 32) - 1000, (3 << 32) - 7, 9_999_999_999, size - 100] {
        let want = pattern(at..size.min(at + 1_500_000));
        let mut got = vec![0; 1_500_000];
        let n = video.read_at(at as u64, &mut got).unwrap();
        assert!(got[..n] == want, "through the player at {at}");
        assert!(fs.read(Lane::Head, &path, at as u64, 1_500_000).unwrap() == want, "at once at {at}");
    }
}

#[test]
fn a_dropped_connection_is_replaced_once() {
    let server = Server::start();
    let fs = server.fs();
    let photo = "/Media/Trips/2024 Island/IMG_1.jpg";
    for lane in [Lane::List, Lane::Head] {
        assert_eq!(fs.read(lane, photo, 0, 11).unwrap(), b"picture one");
        server.s.drops.store(1, SeqCst);
        assert_eq!(fs.read(lane, photo, 0, 11).unwrap(), b"picture one");
    }
    // one drop for every opened file: a block is asked for twice, not for ever
    for _ in 0..3 {
        let video = fs.open(&format!("/Media/{VIDEO}")).unwrap();
        let mut start = [0; 10];
        assert_eq!(video.read_at(0, &mut start).unwrap(), 10);
        server.s.drops.store(1, SeqCst);
        assert!(read_all(&*video, 100_000) == pattern(0..VIDEO_SIZE));
        assert_eq!(server.s.drops.load(SeqCst), 0);
    }
    // a server that always hangs up is not asked for ever
    server.s.drops.store(isize::MAX, SeqCst);
    let before = server.s.connections.load(SeqCst);
    assert!(matches!(fs.read(Lane::Head, photo, 0, 11), Err(FsError::Offline(_))));
    assert_eq!(server.s.connections.load(SeqCst) - before, 1);
}

#[test]
fn a_refused_password_is_tried_once() {
    let server = Server::start();
    server.s.refuse.store(true, SeqCst);
    let fs = server.fs();
    std::thread::scope(|s| {
        for lane in [Lane::List, Lane::Head, Lane::Head, Lane::Play] {
            let fs = &fs;
            s.spawn(move || assert_eq!(fs.read(lane, "/Media/a.jpg", 0, 1).unwrap_err(), FsError::Auth));
        }
    });
    assert_eq!(fs.list("/Media").unwrap_err(), FsError::Auth);
    assert_eq!(fs.open("/Media/a.mp4").err(), Some(FsError::Auth));
    assert_eq!(server.s.logins.load(SeqCst), 1);
    // a person asked: once more
    assert_eq!(fs.check().unwrap_err(), FsError::Auth);
    assert_eq!(server.s.logins.load(SeqCst), 2);
    server.s.refuse.store(false, SeqCst);
    fs.check().unwrap();
    assert_eq!(fs.list("/Media").unwrap().len(), 2);
}

#[test]
fn follows_a_server_to_another_address() {
    let (stranger, computer) = (Server::start(), Server::start());
    stranger.s.refuse.store(true, SeqCst);
    let fs = stranger.fs();
    assert_eq!(fs.check().unwrap_err(), FsError::Auth);
    fs.moved("127.0.0.1", computer.port);
    assert_eq!(fs.list("/Media").unwrap().len(), 2);
    assert_eq!(fs.read(Lane::Head, "/Media/Trips/2024 Island/IMG_1.jpg", 0, 7).unwrap(), b"picture");
    assert_eq!(stranger.s.logins.load(SeqCst), 1);

    // the stranger may also let us in, and must not be asked any more either
    let stranger = Server::start();
    let fs = stranger.fs();
    fs.list("/Media").unwrap();
    fs.moved("127.0.0.1", computer.port);
    let before = computer.s.logins.load(SeqCst);
    fs.list("/Media").unwrap();
    assert_eq!((stranger.s.logins.load(SeqCst), computer.s.logins.load(SeqCst)), (1, before + 1));
}

#[test]
fn shutdown_ends_a_call_that_waits() {
    let server = Server::start();
    let fs = server.fs();
    fs.list("/Media").unwrap();
    server.s.silent.store(true, SeqCst);
    std::thread::scope(|s| {
        let reads = [Lane::List, Lane::Head].map(|lane| {
            let fs = &fs;
            s.spawn(move || fs.read(lane, "/Media/Trips/2024 Island/IMG_1.jpg", 0, 10))
        });
        std::thread::sleep(Duration::from_millis(300));
        let started = Instant::now();
        fs.shutdown();
        for read in reads {
            assert_eq!(read.join().unwrap().unwrap_err(), FsError::Cancelled);
        }
        assert!(started.elapsed() < Duration::from_secs(2));
    });
    assert_eq!(fs.list("/Media").unwrap_err(), FsError::Cancelled);
}

#[test]
fn cancel_ends_a_waiting_player() {
    let server = Server::start();
    let fs = server.fs();
    let video = Arc::new(fs.open_ahead(&format!("/Media/{VIDEO}")).unwrap());
    server.s.silent.store(true, SeqCst);
    let reader = video.clone();
    let waiting = std::thread::spawn(move || reader.read_at(0, &mut [0; 10]));
    std::thread::sleep(Duration::from_millis(200));
    video.cancel();
    assert_eq!(waiting.join().unwrap().unwrap_err(), FsError::Cancelled);
}

#[test]
fn nobody_there() {
    // a port that was free a moment ago
    let port = TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
    let fs = SmbFs::new(guest(port)).unwrap();
    assert!(matches!(fs.check(), Err(FsError::Offline(_))));
    assert!(matches!(fs.list("/Media"), Err(FsError::Offline(_))));
}

fn guest(port: u16) -> SmbConfig {
    SmbConfig { host: "127.0.0.1".into(), port, user: String::new(), password: String::new() }
}

// ---------------------------------------------------------------- the small server

/// SMB 3.0.2 for guests, just enough of it: no signing, no encryption, and only what a reading client asks.
struct Server {
    s: Arc<Shared>,
    port: u16,
}

struct Shared {
    files: BTreeMap<String, Vec<u8>>,
    /// when not 0, the video has this many bytes; they are made up, not kept
    huge: AtomicU64,
    connections: AtomicUsize,
    logins: AtomicUsize,
    /// how many of the next reads get a closed connection for an answer
    drops: AtomicIsize,
    refuse: AtomicBool,
    /// what a client that only reads never sends
    writes: Mutex<Vec<String>>,
    /// reads get no answer at all
    silent: AtomicBool,
}

impl Server {
    fn start() -> Server {
        let s = Arc::new(Shared {
            files: tree(),
            huge: AtomicU64::new(0),
            connections: AtomicUsize::new(0),
            logins: AtomicUsize::new(0),
            drops: AtomicIsize::new(0),
            refuse: AtomicBool::new(false),
            writes: Mutex::new(Vec::new()),
            silent: AtomicBool::new(false),
        });
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let shared = s.clone();
        std::thread::spawn(move || {
            for stream in listener.incoming() {
                let s = shared.clone();
                std::thread::spawn(move || {
                    s.connections.fetch_add(1, SeqCst);
                    let mut client = Client { s, opened: BTreeMap::new(), next: 1 };
                    client.serve(stream.unwrap());
                });
            }
        });
        Server { s, port }
    }

    fn fs(&self) -> SmbFs {
        SmbFs::new(guest(self.port)).unwrap()
    }
}

/// Every test with this server is also a test that reading changes nothing on the NAS.
impl Drop for Server {
    fn drop(&mut self) {
        if !std::thread::panicking() {
            assert!(self.s.writes.lock().unwrap().is_empty(), "the core tried to write: {:?}", self.s.writes);
        }
    }
}

impl Shared {
    fn size(&self, path: &str) -> u64 {
        match self.huge.load(SeqCst) {
            huge if huge > 0 && path == VIDEO => huge,
            _ => self.files.get(path).map_or(0, |f| f.len() as u64),
        }
    }
}

struct Open {
    path: String,
    listed: bool,
}

struct Client {
    s: Arc<Shared>,
    opened: BTreeMap<u64, Open>,
    next: u64,
}

enum Reply {
    Body(Vec<u8>),
    Fail(NtStatus),
    Nothing,
    HangUp,
}

fn packed(p: &dyn Pack) -> Vec<u8> {
    let mut w = WriteCursor::new();
    p.pack(&mut w);
    w.into_inner()
}

fn unpacked<T: Unpack>(body: &[u8]) -> T {
    T::unpack(&mut ReadCursor::new(body)).unwrap()
}

impl Client {
    fn serve(&mut self, mut stream: TcpStream) {
        let mut length = [0; 4];
        while stream.read_exact(&mut length).is_ok() {
            let mut frame = vec![0; u32::from_be_bytes(length) as usize];
            if stream.read_exact(&mut frame).is_err() {
                return;
            }
            // a chain of requests, each may work on the file the one before it opened
            let (mut out, mut at, mut last, mut failed) = (Vec::new(), 0, None, None);
            loop {
                let header: Header = unpacked(&frame[at..]);
                let end = if header.next_command == 0 { frame.len() } else { at + header.next_command as usize };
                let related = header.flags.is_related();
                let reply = match failed.filter(|_| related) {
                    Some(status) => Reply::Fail(status),
                    None => self.answer(&header, &frame[at + Header::SIZE..end], &mut last),
                };
                let (status, body) = match reply {
                    Reply::Body(body) => (NtStatus::SUCCESS, body),
                    Reply::Fail(status) => {
                        if status != NtStatus::MORE_PROCESSING_REQUIRED {
                            failed = Some(status);
                        }
                        (status, packed(&ErrorResponse { error_context_count: 0, error_data: vec![] }))
                    }
                    Reply::Nothing => {
                        out.clear();
                        break;
                    }
                    Reply::HangUp => return,
                };
                self.append(&mut out, &header, status, body, header.next_command != 0);
                if header.next_command == 0 {
                    break;
                }
                at = end;
            }
            if !out.is_empty() {
                let mut message = (out.len() as u32).to_be_bytes().to_vec();
                message.extend_from_slice(&out);
                if stream.write_all(&message).is_err() {
                    return;
                }
            }
        }
    }

    fn append(&self, out: &mut Vec<u8>, request: &Header, status: NtStatus, mut body: Vec<u8>, more: bool) {
        // the first answer to a login is a status that is no failure and has a body of its own
        if request.command == Command::SessionSetup && status == NtStatus::MORE_PROCESSING_REQUIRED {
            body = packed(&SessionSetupResponse { session_flags: SessionFlags(0), security_buffer: challenge() });
        }
        while more && !(Header::SIZE + body.len()).is_multiple_of(8) {
            body.push(0);
        }
        let mut header = Header::new_request(request.command);
        header.flags.set_response();
        header.status = status;
        header.credit_charge = request.credit_charge;
        header.credits = request.credit_charge.0.max(1) + 32;
        header.message_id = request.message_id;
        header.session_id = SessionId(7);
        header.tree_id = Some(TreeId(3));
        header.next_command = if more { (Header::SIZE + body.len()) as u32 } else { 0 };
        out.extend_from_slice(&packed(&header));
        out.extend_from_slice(&body);
    }

    fn answer(&mut self, header: &Header, body: &[u8], last: &mut Option<u64>) -> Reply {
        let id = |id: FileId, last: &Option<u64>| if id == FileId::SENTINEL { last.unwrap() } else { id.volatile };
        match header.command {
            Command::Negotiate => Reply::Body(packed(&NegotiateResponse {
                security_mode: SecurityMode::new(SecurityMode::SIGNING_ENABLED),
                dialect_revision: Dialect::Smb3_0_2,
                server_guid: Guid::ZERO,
                capabilities: Capabilities::new(Capabilities::LARGE_MTU),
                max_transact_size: 65536,
                max_read_size: 1 << 20,
                max_write_size: 1 << 20,
                system_time: 0,
                server_start_time: 0,
                security_buffer: vec![],
                negotiate_contexts: vec![],
            })),
            Command::SessionSetup => {
                // the client counts its messages from 0: negotiate, setup, setup
                if header.message_id.0 < 2 {
                    return Reply::Fail(NtStatus::MORE_PROCESSING_REQUIRED);
                }
                self.s.logins.fetch_add(1, SeqCst);
                if self.s.refuse.load(SeqCst) {
                    return Reply::Fail(NtStatus::LOGON_FAILURE);
                }
                let session_flags = SessionFlags(SessionFlags::IS_NULL);
                Reply::Body(packed(&SessionSetupResponse { session_flags, security_buffer: vec![] }))
            }
            Command::TreeConnect => {
                let share = unpacked::<TreeConnectRequest>(body).path;
                if !share.ends_with(r"\Media") && !share.ends_with(r"\IPC$") {
                    return Reply::Fail(NtStatus::BAD_NETWORK_NAME);
                }
                Reply::Body(packed(&TreeConnectResponse {
                    share_type: ShareType::Disk,
                    share_flags: ShareFlags::default(),
                    capabilities: ShareCapabilities::default(),
                    maximal_access: 0x0012_0089,
                }))
            }
            Command::Create => {
                let request = unpacked::<CreateRequest>(body);
                let path = request.name.replace('\\', "/");
                // the question for the names of the shares is asked through a pipe, not a file
                let only_reads = FileAccessMask::FILE_READ_DATA | FileAccessMask::FILE_READ_ATTRIBUTES | FileAccessMask::SYNCHRONIZE;
                let asks_more = request.desired_access.0 & !only_reads != 0 || request.create_options & 0x1000 != 0;
                if path != "srvsvc" && (asks_more || request.create_disposition != CreateDisposition::FileOpen) {
                    self.s.writes.lock().unwrap().push(format!("{request:?}"));
                }
                let file = self.s.files.get(&path);
                let dir = path.is_empty() || self.s.files.keys().any(|f| f.starts_with(&format!("{path}/")));
                if file.is_none() && !dir {
                    return Reply::Fail(NtStatus::OBJECT_NAME_NOT_FOUND);
                }
                if dir && request.create_options & 0x40 != 0 {
                    return Reply::Fail(NtStatus::FILE_IS_A_DIRECTORY);
                }
                let size = self.s.size(&path);
                *last = Some(self.next);
                self.opened.insert(self.next, Open { path, listed: false });
                self.next += 1;
                Reply::Body(packed(&CreateResponse {
                    oplock_level: OplockLevel::None,
                    flags: 0,
                    create_action: CreateAction::FileOpened,
                    creation_time: noon(),
                    last_access_time: noon(),
                    last_write_time: noon(),
                    change_time: noon(),
                    allocation_size: size,
                    end_of_file: size,
                    file_attributes: attributes(dir),
                    file_id: FileId { persistent: 0, volatile: self.next - 1 },
                    create_contexts: vec![],
                }))
            }
            Command::Read => {
                if self.s.silent.load(SeqCst) {
                    return Reply::Nothing;
                }
                if self.s.drops.load(SeqCst) > 0 && self.s.drops.fetch_sub(1, SeqCst) > 0 {
                    return Reply::HangUp;
                }
                let request = unpacked::<ReadRequest>(body);
                assert!(request.length <= 1 << 20, "more than MaxReadSize");
                assert_eq!(header.credit_charge.0 as u32, request.length.div_ceil(65536), "credit charge");
                let Some(open) = self.opened.get(&id(request.file_id, last)) else {
                    return Reply::Fail(NtStatus::FILE_CLOSED);
                };
                let Some(data) = self.s.files.get(&open.path) else {
                    return Reply::Fail(NtStatus::INVALID_DEVICE_REQUEST);
                };
                let (from, size) = (request.offset, self.s.size(&open.path));
                if from >= size {
                    return Reply::Fail(NtStatus::END_OF_FILE);
                }
                let to = size.min(from + request.length as u64);
                let data = if open.path == VIDEO { pattern(from as usize..to as usize) } else { data[from as usize..to as usize].to_vec() };
                Reply::Body(packed(&ReadResponse { data_offset: 80, data_remaining: 0, flags: 0, data }))
            }
            Command::QueryDirectory => {
                let request = unpacked::<QueryDirectoryRequest>(body);
                let id = id(request.file_id, last);
                self.list(id, &request)
            }
            Command::QueryInfo => {
                let request = unpacked::<QueryInfoRequest>(body);
                let open = &self.opened[&id(request.file_id, last)];
                let file = self.s.files.get(&open.path);
                let mut w = WriteCursor::new();
                match request.file_info_class {
                    4 => {
                        (0..4).for_each(|_| w.write_u64_le(noon().0));
                        w.write_u32_le(attributes(file.is_none()));
                        w.write_u32_le(0);
                    }
                    5 => {
                        let size = self.s.size(&open.path);
                        w.write_u64_le(size);
                        w.write_u64_le(size);
                        w.write_u32_le(1);
                        w.write_u8(0);
                        w.write_u8(u8::from(file.is_none()));
                        w.write_u16_le(0);
                    }
                    // like an old NAS; the chain goes on after it
                    _ => return Reply::Body(packed(&QueryInfoResponse { output_buffer: vec![0; 8] })),
                }
                Reply::Body(packed(&QueryInfoResponse { output_buffer: w.into_inner() }))
            }
            Command::Close => {
                self.opened.remove(&id(unpacked::<CloseRequest>(body).file_id, last));
                Reply::Body(packed(&CloseResponse {
                    flags: 0,
                    creation_time: FileTime::ZERO,
                    last_access_time: FileTime::ZERO,
                    last_write_time: FileTime::ZERO,
                    change_time: FileTime::ZERO,
                    allocation_size: 0,
                    end_of_file: 0,
                    file_attributes: 0,
                }))
            }
            Command::TreeDisconnect | Command::Echo | Command::Logoff => Reply::Body(vec![4, 0, 0, 0]),
            Command::Write | Command::SetInfo | Command::Flush => {
                self.s.writes.lock().unwrap().push(format!("{:?}", header.command));
                Reply::Fail(NtStatus::ACCESS_DENIED)
            }
            _ => Reply::Fail(NtStatus::NOT_SUPPORTED),
        }
    }

    fn list(&mut self, id: u64, request: &QueryDirectoryRequest) -> Reply {
        let open = self.opened.get_mut(&id).unwrap();
        if std::mem::replace(&mut open.listed, true) {
            return Reply::Fail(NtStatus::NO_MORE_FILES);
        }
        let base = if open.path.is_empty() { String::new() } else { format!("{}/", open.path) };
        let mut seen = BTreeMap::from([(".", (true, 0)), ("..", (true, 0))]);
        for (path, data) in &self.s.files {
            if let Some(rest) = path.strip_prefix(&base) {
                match rest.split_once('/') {
                    Some((dir, _)) => seen.insert(dir, (true, 0)),
                    None => seen.insert(rest, (false, data.len() as u64)),
                };
            }
        }
        let entries: Vec<_> = seen
            .into_iter()
            .map(|(name, (dir, size))| DirectoryInfoEntry {
                file_index: 0,
                creation_time: noon(),
                last_access_time: noon(),
                last_write_time: noon(),
                change_time: noon(),
                end_of_file: size,
                allocation_size: size,
                file_attributes: attributes(dir),
                ea_size: 0,
                file_id: None,
                file_name: name.into(),
            })
            .collect();
        let output_buffer = pack_entries(request.file_information_class, &entries).unwrap();
        Reply::Body(packed(&QueryDirectoryResponse { output_buffer }))
    }
}

fn noon() -> FileTime {
    FileTime((NOON as u64 + 11_644_473_600) * 10_000_000)
}

fn attributes(dir: bool) -> u32 {
    if dir { 0x10 } else { 0x80 }
}

/// The second of the three messages of an NTLM login.
fn challenge() -> Vec<u8> {
    let mut w = WriteCursor::new();
    w.write_bytes(b"NTLMSSP\0");
    w.write_u32_le(2);
    w.write_u32_le(0); // no target name
    w.write_u32_le(56);
    w.write_u32_le(0xE088_0231); // unicode, sign, seal, NTLM, extended security, target info, 128, key exchange, 56
    w.write_u64_le(0x1234_5678_9ABC_DEF0);
    w.write_u64_le(0);
    w.write_u16_le(4);
    w.write_u16_le(4);
    w.write_u32_le(56);
    w.write_u64_le(0); // version
    w.write_u32_le(0); // end of the target info
    w.into_inner()
}
