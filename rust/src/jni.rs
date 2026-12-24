//! The doors for Kotlin, one function per `external fun` of `core/FamilyCore.kt`. Handles are numbers looked up in a
//! table, not pointers: a call that comes after `close` gets an exception instead of someone else's memory.
use std::cell::RefCell;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicI64, Ordering::SeqCst};
use std::sync::{Arc, LazyLock, Mutex, MutexGuard};

use jni::errors::ErrorPolicy;
use jni::objects::{JByteArray, JClass, JObject, JString, JThrowable};
use jni::sys::{jboolean, jint, jlong};
use jni::{jni_sig, jni_str, Env, EnvUnowned, JValue};
use serde::Deserialize;

use crate::cache::Cache;
use crate::under::Under;
use crate::dirfs::DirFs;
use crate::fs::{File, Fs, FsError};
use crate::keyframe;
use crate::kinds;
use crate::library::Library;
use crate::names;
use crate::preview;
use crate::scan::Natural;
use crate::smb::{ReadAhead, SmbConfig, SmbFs};

// ---------------------------------------------------------------- handles

struct Core {
    fs: Arc<dyn Fs>,
    /// the same file server as `fs`, when it is a real one
    smb: Option<Arc<SmbFs>>,
    library: Library,
    /// none when no folder for it was given
    cache: Option<Cache>,
}

struct OpenFile {
    core: jlong,
    kind: FileKind,
}

enum FileKind {
    Ahead(ReadAhead),
    Plain(Box<dyn File>),
}

impl OpenFile {
    fn file(&self) -> &dyn File {
        match &self.kind {
            FileKind::Ahead(f) => f,
            FileKind::Plain(f) => &**f,
        }
    }

    /// A read may be waiting for the NAS on another thread; it must not outlive the close.
    fn cancel(&self) {
        if let FileKind::Ahead(f) = &self.kind {
            f.cancel();
        }
    }
}

type Table<T> = LazyLock<Mutex<HashMap<jlong, Arc<T>>>>;
static CORES: Table<Core> = LazyLock::new(Default::default);
static FILES: Table<OpenFile> = LazyLock::new(Default::default);
static NEXT: AtomicI64 = AtomicI64::new(1);

fn table<T>(t: &Table<T>) -> MutexGuard<'_, HashMap<jlong, Arc<T>>> {
    t.lock().unwrap_or_else(|e| e.into_inner())
}

fn add<T>(t: &Table<T>, value: T) -> jlong {
    let id = NEXT.fetch_add(1, SeqCst);
    table(t).insert(id, Arc::new(value));
    id
}

/// Closed meanwhile is the usual reason to find nothing, hence `cancelled`.
fn find<T>(t: &Table<T>, id: jlong) -> Result<Arc<T>, FsError> {
    table(t).get(&id).cloned().ok_or(FsError::Cancelled)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Config {
    kind: String,
    #[serde(default)]
    host: String,
    #[serde(default = "smb_port")]
    port: u16,
    #[serde(default)]
    user: String,
    #[serde(default)]
    password: String,
    /// the name the server gives itself in the network: with it, another address does not make it another server
    #[serde(default)]
    server: String,
    #[serde(default)]
    dir: String,
    share: String,
    /// the name it is shown under when that is not the name of the share
    #[serde(default, rename = "as")]
    shown: String,
    cache: Option<PathBuf>,
    /// false when the small pictures are kept by a core of the kind "pictures"
    #[serde(default = "yes")]
    pictures: bool,
    #[serde(default = "cache_mb")]
    cache_mb: u64,
}

fn smb_port() -> u16 {
    445
}

fn yes() -> bool {
    true
}

fn cache_mb() -> u64 {
    200
}

fn open(config: &str) -> Result<Core, FsError> {
    // only the place, not the text: it holds the password
    let c: Config = serde_json::from_str(config)
        .map_err(|e| FsError::Bad(format!("config, line {} column {}", e.line(), e.column())))?;
    let server = if c.server.is_empty() { format!("{}\n{}", c.host, c.port) } else { format!("{}\n", c.server) };
    let mut source = format!("{}\n{server}\n{}\n{}\n{}", c.kind, c.user, c.dir, c.share);
    if !c.shown.is_empty() {
        source = format!("{source}\n{}", c.shown);
    }
    // the small pictures of all sources together belong to nobody
    if let Some(cache) = c.cache.as_ref().filter(|_| c.kind != "pictures") {
        claim(cache, &source);
    }
    // chosen inside of a library, which its paths no longer tell
    let guarded = [&c.share, &c.dir].iter().any(|p| p.split('/').any(kinds::is_library));
    let (fs, smb): (Arc<dyn Fs>, _) = match c.kind.as_str() {
        "smb" if !c.host.trim().is_empty() => {
            let config = SmbConfig { host: c.host, port: c.port, user: c.user, password: c.password };
            let smb = Arc::new(SmbFs::new(config)?);
            (smb.clone(), Some(smb))
        }
        "dir" if !c.dir.is_empty() => (Arc::new(DirFs::new(c.dir, &c.share)), None),
        "folder" if !c.dir.is_empty() => (Arc::new(DirFs::whole(c.dir, &c.share)), None),
        "pictures" if c.cache.is_some() => (Arc::new(DirFs::whole("/nowhere", &c.share)), None),
        kind => return Err(FsError::Bad(format!("config: kind {kind:?} without an address"))),
    };
    let (fs, share, inside) = match c.shown.is_empty() {
        true => (fs, c.share.as_str(), ""),
        false => {
            let under: Arc<dyn Fs> = Arc::new(Under::new(fs, &c.shown, &c.share));
            (under, c.shown.as_str(), c.share.trim_matches('/').split_once('/').map_or("", |s| s.1))
        }
    };
    let library = c.cache.as_ref().filter(|_| c.kind != "pictures").map(|dir| dir.join(LIBRARY));
    Ok(Core {
        library: Library::new(fs.clone(), share, library).inside(inside).guarded(guarded),
        cache: c.cache.filter(|_| c.pictures).map(|dir| Cache::open(dir.join(PICTURES), c.cache_mb << 20)),
        fs,
        smb,
    })
}

const LIBRARY: &str = "library";
const PICTURES: &str = "pictures";

/// What is kept on the box belongs to one NAS and one account; for another one it is thrown away.
fn claim(cache: &Path, source: &str) {
    let mark = cache.join("source");
    if std::fs::read_to_string(&mark).is_ok_and(|s| s == source) {
        return;
    }
    for dir in [LIBRARY, PICTURES] {
        let _ = std::fs::remove_dir_all(cache.join(dir));
        let _ = std::fs::create_dir_all(cache.join(dir));
    }
    let _ = std::fs::write(mark, source);
}

fn close(id: jlong) {
    let core = table(&CORES).remove(&id);
    let Some(core) = core else { return };
    core.library.cancel_refresh();
    if let Some(smb) = &core.smb {
        smb.shutdown();
    }
    let mut files = Vec::new();
    table(&FILES).retain(|_, f| {
        let stays = f.core != id;
        if !stays {
            files.push(f.clone());
        }
        stays
    });
    files.iter().for_each(|f| f.cancel());
    core.library.close();
}

// ---------------------------------------------------------------- errors and panics -> NasException

enum Fail {
    Fs(FsError),
    Java(jni::errors::Error),
}

impl From<FsError> for Fail {
    fn from(e: FsError) -> Fail {
        Fail::Fs(e)
    }
}

impl From<jni::errors::Error> for Fail {
    fn from(e: jni::errors::Error) -> Fail {
        Fail::Java(e)
    }
}

fn explain(e: &FsError) -> &str {
    match e {
        FsError::Auth => "the NAS refused the name or the password",
        FsError::NotFound => "no such file or folder",
        FsError::Denied => "this account may not read it",
        FsError::Timeout => "the NAS did not answer in time",
        FsError::Cancelled => "closed",
        FsError::Offline(m) | FsError::Bad(m) | FsError::Other(m) => m,
    }
}

fn throw(env: &mut Env, code: &str, message: &str) -> jni::errors::Result<()> {
    let class = env.find_class(jni_str!("io/github/nindzyago/torrentofamily/core/NasException"))?;
    let (code, message) = (env.new_string(code)?, env.new_string(message)?);
    let e = env.new_object(
        class,
        jni_sig!("(Ljava/lang/String;Ljava/lang/String;)V"),
        &[JValue::from(&code), JValue::from(&message)],
    )?;
    let e = env.cast_local::<JThrowable>(e)?;
    match env.throw(e) {
        Err(jni::errors::Error::JavaException) => Ok(()), // that is how it reports success
        r => r,
    }
}

struct ThrowNas;

impl<T: Default> ErrorPolicy<T, Fail> for ThrowNas {
    type Captures<'a: 'b, 'b> = ();

    fn on_error<'a: 'b, 'b>(env: &mut Env<'a>, _: &mut (), e: Fail) -> jni::errors::Result<T> {
        if !env.exception_check() {
            match e {
                Fail::Fs(e) => throw(env, e.code(), explain(&e))?,
                Fail::Java(e) => throw(env, "other", &e.to_string())?,
            }
        }
        Ok(T::default())
    }

    fn on_panic<'a: 'b, 'b>(
        env: &mut Env<'a>,
        _: &mut (),
        panic: Box<dyn std::any::Any + Send + 'static>,
    ) -> jni::errors::Result<T> {
        let text = panic.downcast_ref::<String>().map(String::as_str);
        let text = text.or_else(|| panic.downcast_ref::<&str>().copied()).unwrap_or("no message");
        if !env.exception_check() {
            throw(env, "other", &format!("panic: {text}"))?;
        }
        Ok(T::default())
    }
}

fn call<'l, T: Default>(mut env: EnvUnowned<'l>, f: impl FnOnce(&mut Env<'l>) -> Result<T, Fail>) -> T {
    env.with_env(f).resolve::<ThrowNas>()
}

/// Text out of Java; null is a mistake of the caller, not a crash.
fn text(env: &Env, s: &JString) -> Result<String, Fail> {
    if s.is_null() {
        return Err(FsError::Bad("null instead of a text".into()).into());
    }
    Ok(s.try_to_string(env)?)
}

fn some_text<'l>(env: &mut Env<'l>, s: Option<String>) -> Result<JString<'l>, Fail> {
    Ok(match s {
        Some(s) => env.new_string(s)?,
        None => JString::default(),
    })
}

/// `head` and `body` as one Java array, without putting them together on our side first: a photo may be 40 MB.
fn bytes<'l>(env: &mut Env<'l>, head: &[u8], body: &[u8]) -> Result<JByteArray<'l>, Fail> {
    let array = env.new_byte_array(head.len() + body.len())?;
    array.set_region(env, 0, signed(head))?;
    array.set_region(env, head.len() as jint, signed(body))?;
    Ok(array)
}

fn signed(b: &[u8]) -> &[i8] {
    // SAFETY: i8 and u8 have the same size, alignment and valid values
    unsafe { std::slice::from_raw_parts(b.as_ptr().cast(), b.len()) }
}

// ---------------------------------------------------------------- the functions

type Class<'l> = JClass<'l>;

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_open<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    config: JString<'l>,
) -> jlong {
    call(env, |env| Ok(add(&CORES, open(&text(env, &config)?)?)))
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_close<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
) {
    call(env, |_| {
        close(handle);
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_check<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
) -> JString<'l> {
    call(env, |env| {
        let shares = find(&CORES, handle)?.fs.check()?;
        let json = serde_json::to_string(&shares).map_err(|e| FsError::Other(e.to_string()))?;
        Ok(env.new_string(json)?)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_folders<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    path: JString<'l>,
) -> JString<'l> {
    call(env, |env| {
        let core = find(&CORES, handle)?;
        let smb = core.smb.as_ref().ok_or(FsError::Bad("not a file server".into()))?;
        let json = serde_json::to_string(&choices(&**smb, &text(env, &path)?)?).map_err(|e| FsError::Other(e.to_string()))?;
        Ok(env.new_string(json)?)
    })
}

/// The folders in a folder, or the shares, as `[name, how it is shown]`; without those nobody keeps pictures in.
fn choices(fs: &dyn Fs, path: &str) -> Result<Vec<[String; 2]>, FsError> {
    let mut names: Vec<String> = fs.list(path)?.into_iter().filter(|e| e.dir).map(|e| e.name).collect();
    names.retain(|n| !n.ends_with('$') && !kinds::hidden_dir(n) && !kinds::is_library(n));
    names.sort_by_cached_key(|n| Natural(kinds::key(n)));
    Ok(names.into_iter().map(|n| { let shown = names::display(&n); [n, shown] }).collect())
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_moved<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    host: JString<'l>,
    port: jint,
) {
    call(env, |env| {
        if let Some(smb) = &find(&CORES, handle)?.smb {
            smb.moved(&text(env, &host)?, port as u16);
        }
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_configure<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    settings: JString<'l>,
) {
    call(env, |env| Ok(find(&CORES, handle)?.library.configure(&text(env, &settings)?)?))
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_library<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
) -> JString<'l> {
    call(env, |env| Ok(env.new_string(find(&CORES, handle)?.library.snapshot_json())?))
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_refresh<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    listener: JObject<'l>,
) {
    call(env, |env| {
        let core = find(&CORES, handle)?;
        let env = RefCell::new(env);
        let tell = |done: u32, total: u32| {
            if listener.is_null() {
                return;
            }
            let mut env = env.borrow_mut();
            let args = [JValue::Int(done as jint), JValue::Int(total as jint)];
            if env.call_method(&listener, jni_str!("onChange"), jni_sig!("(II)V"), &args).is_err() {
                // a listener that fails must not spoil the scan, nor the calls that follow
                env.exception_clear();
            }
        };
        Ok(core.library.refresh(&tell)?)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_cancelRefresh<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
) {
    call(env, |_| {
        find(&CORES, handle)?.library.cancel_refresh();
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_folder<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    path: JString<'l>,
    fresh: jboolean,
) -> JString<'l> {
    call(env, |env| {
        let json = find(&CORES, handle)?.library.folder_json(&text(env, &path)?, fresh)?;
        some_text(env, json)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_album<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    path: JString<'l>,
    fresh: jboolean,
) -> JString<'l> {
    call(env, |env| {
        let json = find(&CORES, handle)?.library.album_json(&text(env, &path)?, fresh)?;
        some_text(env, json)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_needed<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    names: JString<'l>,
) -> JString<'l> {
    call(env, |env| {
        let needed = find(&CORES, handle)?.library.needed(&text(env, &names)?)?;
        Ok(env.new_string(needed)?)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_remove<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    files: JString<'l>,
) -> JString<'l> {
    call(env, |env| {
        let answers = find(&CORES, handle)?.library.remove(&text(env, &files)?)?;
        Ok(env.new_string(answers)?)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_search<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    query: JString<'l>,
) -> JString<'l> {
    call(env, |env| {
        let json = find(&CORES, handle)?.library.search_json(&text(env, &query)?);
        Ok(env.new_string(json)?)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_preview<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    path: JString<'l>,
    size: jlong,
) -> JByteArray<'l> {
    call(env, |env| {
        let core = find(&CORES, handle)?;
        let Some(p) = preview::embedded(&*core.fs, &text(env, &path)?, size.max(0) as u64)? else {
            return Ok(JByteArray::default());
        };
        let quarter = |n: u32| ((n / 4).min(0xffff) as u16).to_be_bytes();
        let ([w0, w1], [h0, h1]) = (quarter(p.width), quarter(p.height));
        bytes(env, &[p.orientation, 0, w0, w1, h0, h1], &p.jpeg)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_keyframe<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    path: JString<'l>,
) -> JByteArray<'l> {
    call(env, |env| {
        let core = find(&CORES, handle)?;
        match keyframe::packed(&*core.fs, &text(env, &path)?)? {
            Some(data) => bytes(env, &[], &data),
            None => Ok(JByteArray::default()),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_photo<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    path: JString<'l>,
    size: jlong,
    max_bytes: jlong,
) -> JByteArray<'l> {
    call(env, |env| {
        let core = find(&CORES, handle)?;
        let path = text(env, &path)?;
        let (orientation, data) = preview::photo(&*core.fs, &path, size.max(0) as u64, max_bytes.max(0) as u64)?;
        bytes(env, &[orientation], &data)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_fopen<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    path: JString<'l>,
) -> jlong {
    call(env, |env| {
        let core = find(&CORES, handle)?;
        let path = text(env, &path)?;
        let kind = match &core.smb {
            Some(smb) => FileKind::Ahead(smb.open_ahead(&path)?),
            None => FileKind::Plain(core.fs.open(&path)?),
        };
        let id = add(&FILES, OpenFile { core: handle, kind });
        // closed while the NAS was opening the file: then nobody else would close this one
        if find(&CORES, handle).is_err() {
            table(&FILES).remove(&id);
            return Err(FsError::Cancelled.into());
        }
        Ok(id)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_fsize<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    file: jlong,
) -> jlong {
    call(env, |_| Ok(find(&FILES, file)?.file().size() as jlong))
}

/// One piece of a read on its way through our memory into the Java array.
const PIECE: usize = 256 * 1024;

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_fread<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    file: jlong,
    offset: jlong,
    buffer: JByteArray<'l>,
    start: jint,
    length: jint,
) -> jint {
    call(env, |env| {
        let file = find(&FILES, file)?;
        let room = buffer.len(env)?;
        if offset < 0 || start < 0 || length < 0 || start as usize + length as usize > room {
            return Err(FsError::Bad(format!("read of {length} at {offset} into {start} of {room}")).into());
        }
        if length == 0 {
            return Ok(0);
        }
        let mut piece = vec![0u8; PIECE.min(length as usize)];
        let mut done = 0;
        while done < length as usize {
            let want = PIECE.min(length as usize - done);
            let n = match file.file().read_at(offset as u64 + done as u64, &mut piece[..want]) {
                Ok(n) => n,
                // what has come is good; the failure will come again with the next read
                Err(e) if done == 0 || e == FsError::Cancelled => return Err(e.into()),
                Err(_) => break,
            };
            buffer.set_region(env, start + done as jint, signed(&piece[..n]))?;
            done += n;
            if n < want {
                break;
            }
        }
        Ok(if done == 0 { -1 } else { done as jint })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_fclose<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    file: jlong,
) {
    call(env, |_| {
        let file = table(&FILES).remove(&file);
        if let Some(file) = file {
            file.cancel();
        }
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_cacheGet<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    key: JString<'l>,
) -> JByteArray<'l> {
    call(env, |env| {
        let core = find(&CORES, handle)?;
        let key = text(env, &key)?;
        match core.cache.as_ref().and_then(|c| c.get(&key)) {
            Some(data) => bytes(env, &[], &data),
            None => Ok(JByteArray::default()),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_cachePut<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    key: JString<'l>,
    data: JByteArray<'l>,
) {
    call(env, |env| {
        let core = find(&CORES, handle)?;
        if let Some(cache) = &core.cache {
            cache.put(&text(env, &key)?, &env.convert_byte_array(&data)?);
        }
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_cacheSize<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
) -> jlong {
    call(env, |_| Ok(find(&CORES, handle)?.cache.as_ref().map_or(0, |c| c.size()) as jlong))
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_cacheLimit<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
    megabytes: jint,
) {
    call(env, |_| {
        if let Some(cache) = &find(&CORES, handle)?.cache {
            cache.set_limit((megabytes.max(1) as u64) << 20);
        }
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_nindzyago_torrentofamily_core_FamilyCore_cacheClear<'l>(
    env: EnvUnowned<'l>,
    _: Class<'l>,
    handle: jlong,
) {
    call(env, |_| {
        if let Some(cache) = &find(&CORES, handle)?.cache {
            cache.clear();
        }
        Ok(())
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn folders_to_choose_from() {
        let base = std::env::temp_dir().join(format!("choices-{}", std::process::id()));
        for dir in ["Media/IMG 10", "Media/IMG 2", "Media/.Trash", "Media/@eaDir", "Media/a.fcpbundle", "Media/Lake 23\u{f022}25"] {
            std::fs::create_dir_all(base.join(dir)).unwrap();
        }
        std::fs::write(base.join("Media/a.jpg"), b"1").unwrap();
        let found = choices(&DirFs::new(&base, "Media"), "/Media").unwrap();
        let expected = [["IMG 2", "IMG 2"], ["IMG 10", "IMG 10"], ["Lake 23\u{f022}25", "Lake 23/25"]];
        assert_eq!(found, expected.map(|p| p.map(String::from)));
        let _ = std::fs::remove_dir_all(base);
    }
}
