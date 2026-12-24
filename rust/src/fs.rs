//! What the rest of the core sees of a file server. The only call that changes anything is [`Fs::remove`]: one file, by its
//! path, and only [`crate::library::Library::remove`] makes it. There is no way to write, move or rename.
use std::fmt;

/// One name in a folder. `mtime` is unix time in seconds.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Entry {
    pub name: String,
    pub dir: bool,
    pub size: u64,
    pub mtime: i64,
}

/// Requests of different lanes travel over different connections, so a slow one never blocks the others.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Lane {
    /// folder listings and link files
    List,
    /// previews and whole photos
    Head,
    /// the video being watched
    Play,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum FsError {
    /// name or password refused; never retried automatically, the NAS blocks an address after several refusals
    Auth,
    NotFound,
    Denied,
    /// the server does not answer or dropped the connection
    Offline(String),
    Timeout,
    Cancelled,
    /// the data or the request makes no sense
    Bad(String),
    Other(String),
}

impl FsError {
    /// The code Kotlin gets in NasException.
    pub fn code(&self) -> &'static str {
        match self {
            FsError::Auth => "auth",
            FsError::NotFound => "notfound",
            FsError::Denied => "denied",
            FsError::Offline(_) => "offline",
            FsError::Timeout => "timeout",
            FsError::Cancelled => "cancelled",
            FsError::Bad(_) => "bad",
            FsError::Other(_) => "other",
        }
    }
}

impl fmt::Display for FsError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            FsError::Offline(m) | FsError::Bad(m) | FsError::Other(m) => write!(f, "{}: {m}", self.code()),
            _ => f.write_str(self.code()),
        }
    }
}

impl std::error::Error for FsError {}

pub type Result<T> = std::result::Result<T, FsError>;

/// An open file; reads may come from any thread.
pub trait File: Send + Sync {
    fn size(&self) -> u64;
    /// Fills `buf` from `offset`; returns fewer bytes only at the end of the file, 0 past it.
    fn read_at(&self, offset: u64, buf: &mut [u8]) -> Result<usize>;
}

/// A file server. Paths are `/Share/folder/file`, spelled as the server spells them. All calls block.
pub trait Fs: Send + Sync {
    /// Checks the connection and the password. Returns the names of the shares when the server tells them.
    fn check(&self) -> Result<Vec<String>>;
    /// Everything in a folder, unsorted and unfiltered, without `.` and `..`.
    fn list(&self, path: &str) -> Result<Vec<Entry>>;
    fn stat(&self, path: &str) -> Result<Entry>;
    /// Up to `len` bytes from `offset`; shorter only at the end of the file.
    fn read(&self, lane: Lane, path: &str, offset: u64, len: usize) -> Result<Vec<u8>>;
    /// Opens a file for watching: reads ahead on the Play lane.
    fn open(&self, path: &str) -> Result<Box<dyn File>>;
    /// Deletes one file, never a folder. After a broken connection the answer may be `NotFound` for a file that this very
    /// call has deleted.
    fn remove(&self, path: &str) -> Result<()>;
}

/// `/a/b/c` -> `/a/b`; `/a` -> ``.
pub fn parent(path: &str) -> &str {
    path.rfind('/').map_or("", |i| &path[..i])
}

/// `/a/b/c` -> `c`.
pub fn name(path: &str) -> &str {
    path.rfind('/').map_or(path, |i| &path[i + 1..])
}

pub fn join(dir: &str, name: &str) -> String {
    format!("{}/{}", dir.trim_end_matches('/'), name)
}
