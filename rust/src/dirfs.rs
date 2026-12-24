//! A local folder: one on the box or on a stick, or one posing as the NAS for the demo mode of the app and for tests.
use std::fs::{Metadata, OpenOptions};
use std::io;
use std::os::unix::fs::FileExt;
use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

use crate::fs::{name, Entry, File, Fs, FsError, Lane, Result};

pub struct DirFs {
    base: PathBuf,
    share: String,
    /// `base` is the share itself, whatever lies in it
    whole: bool,
}

impl DirFs {
    /// `/share/x` is `base/share/x` when there is such a folder; otherwise `base` itself is the share.
    pub fn new(base: impl Into<PathBuf>, share: &str) -> DirFs {
        DirFs { base: base.into(), share: share.trim_matches('/').to_string(), whole: false }
    }

    /// `/share` is `base`, also when there is a folder `share` in it.
    pub fn whole(base: impl Into<PathBuf>, share: &str) -> DirFs {
        DirFs { whole: true, ..DirFs::new(base, share) }
    }

    fn nested(&self) -> bool {
        !self.whole && self.base.join(&self.share).is_dir()
    }

    fn local(&self, path: &str) -> Result<PathBuf> {
        let mut parts = path.split('/').filter(|p| !p.is_empty());
        if !self.nested() && parts.next() != Some(self.share.as_str()) {
            return Err(FsError::NotFound);
        }
        let mut out = self.base.clone();
        for part in parts {
            if part == ".." {
                return Err(FsError::NotFound);
            }
            out.push(part);
        }
        Ok(out)
    }

    /// A stick that was pulled out has no files, but they are not gone: it is away, like a NAS that is switched off.
    fn sure<T>(&self, answer: Result<T>) -> Result<T> {
        if answer.is_err() { there(self.whole.then_some(self.base.as_path()))?; }
        answer
    }

    fn file(&self, path: &str) -> Result<DirFile> {
        let file = OpenOptions::new().read(true).open(self.local(path)?).map_err(error)?;
        let meta = file.metadata().map_err(error)?;
        if meta.is_dir() {
            return Err(FsError::Bad("a folder, not a file".into()));
        }
        Ok(DirFile { size: meta.len(), file, base: self.whole.then(|| self.base.clone()) })
    }
}

fn there(base: Option<&Path>) -> Result<()> {
    match base.map(std::fs::read_dir) {
        Some(Err(e)) => Err(FsError::Offline(e.to_string())),
        _ => Ok(()),
    }
}

fn error(e: io::Error) -> FsError {
    match e.kind() {
        io::ErrorKind::NotFound => FsError::NotFound,
        io::ErrorKind::PermissionDenied => FsError::Denied,
        io::ErrorKind::NotADirectory | io::ErrorKind::IsADirectory => FsError::Bad(e.to_string()),
        _ => FsError::Other(e.to_string()),
    }
}

fn entry(name: String, meta: &Metadata) -> Entry {
    let mtime = meta.modified().map_or(0, |t| match t.duration_since(UNIX_EPOCH) {
        Ok(d) => d.as_secs() as i64,
        Err(e) => -(e.duration().as_secs() as i64),
    });
    Entry { name, dir: meta.is_dir(), size: if meta.is_dir() { 0 } else { meta.len() }, mtime }
}

fn children(dir: &Path) -> Result<Vec<Entry>> {
    let mut out = Vec::new();
    for item in std::fs::read_dir(dir).map_err(error)? {
        let item = item.map_err(error)?;
        // follows links, like a NAS does; one that leads nowhere is not shown
        if let Ok(meta) = std::fs::metadata(item.path()) {
            out.push(entry(item.file_name().to_string_lossy().into_owned(), &meta));
        }
    }
    Ok(out)
}

impl Fs for DirFs {
    fn check(&self) -> Result<Vec<String>> {
        if !self.nested() {
            std::fs::read_dir(&self.base).map_err(error)?;
            return Ok(vec![self.share.clone()]);
        }
        Ok(self.list("/")?.into_iter().map(|e| e.name).collect())
    }

    fn list(&self, path: &str) -> Result<Vec<Entry>> {
        if path.trim_matches('/').is_empty() {
            if !self.nested() {
                return Ok(vec![Entry { name: self.share.clone(), dir: true, size: 0, mtime: 0 }]);
            }
            let mut shares = children(&self.base)?;
            shares.retain(|e| e.dir && !e.name.starts_with('.'));
            return Ok(shares);
        }
        let found = self.sure(self.local(path).and_then(|p| children(&p)))?;
        // what is pulled out in the middle looks like a folder with less in it
        there(self.whole.then_some(self.base.as_path()))?;
        Ok(found)
    }

    fn stat(&self, path: &str) -> Result<Entry> {
        let meta = self.sure(self.local(path).and_then(|p| std::fs::metadata(p).map_err(error)))?;
        Ok(entry(name(path.trim_end_matches('/')).to_string(), &meta))
    }

    fn read(&self, _lane: Lane, path: &str, offset: u64, len: usize) -> Result<Vec<u8>> {
        let file = self.sure(self.file(path))?;
        let mut out = vec![0; file.size.saturating_sub(offset).min(len as u64) as usize];
        let n = file.read_at(offset, &mut out)?;
        out.truncate(n);
        Ok(out)
    }

    fn open(&self, path: &str) -> Result<Box<dyn File>> {
        Ok(Box::new(self.sure(self.file(path))?))
    }

    fn remove(&self, path: &str) -> Result<()> {
        let file = self.local(path)?;
        if self.sure(std::fs::symlink_metadata(&file).map_err(error))?.is_dir() {
            return Err(FsError::Bad("a folder, not a file".into()));
        }
        self.sure(std::fs::remove_file(file).map_err(error))
    }
}

struct DirFile {
    file: std::fs::File,
    size: u64,
    /// what has to be there for an error to be one of this file
    base: Option<PathBuf>,
}

impl File for DirFile {
    fn size(&self) -> u64 {
        self.size
    }

    fn read_at(&self, offset: u64, buf: &mut [u8]) -> Result<usize> {
        let mut done = 0;
        while done < buf.len() {
            match self.file.read_at(&mut buf[done..], offset + done as u64) {
                Ok(0) => break,
                Ok(n) => done += n,
                Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
                Err(e) => {
                    there(self.base.as_deref())?;
                    return Err(error(e));
                }
            }
        }
        Ok(done)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A folder of its own per test, removed at the end.
    struct Temp(PathBuf);

    impl Temp {
        fn new(name: &str) -> Temp {
            let dir = std::env::temp_dir().join(format!("familycore-{}-{name}", std::process::id()));
            let _ = std::fs::remove_dir_all(&dir);
            std::fs::create_dir_all(&dir).unwrap();
            Temp(dir)
        }

        fn put(&self, path: &str, data: &[u8]) {
            let file = self.0.join(path);
            std::fs::create_dir_all(file.parent().unwrap()).unwrap();
            std::fs::write(file, data).unwrap();
        }
    }

    impl Drop for Temp {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    fn names(mut entries: Vec<Entry>) -> Vec<String> {
        entries.sort_by(|a, b| a.name.cmp(&b.name));
        entries.into_iter().map(|e| e.name).collect()
    }

    #[test]
    fn the_folder_is_the_share() {
        let t = Temp::new("flat");
        t.put("Trips/a.jpg", b"0123456789");
        let fs = DirFs::new(&t.0, "Media");
        assert_eq!(fs.check().unwrap(), ["Media"]);
        assert_eq!(names(fs.list("/").unwrap()), ["Media"]);
        assert_eq!(names(fs.list("/Media").unwrap()), ["Trips"]);
        let file = fs.list("/Media/Trips").unwrap().remove(0);
        assert_eq!((file.name.as_str(), file.dir, file.size), ("a.jpg", false, 10));
        assert!(file.mtime > 1_700_000_000);
        assert_eq!(fs.stat("/Media/Trips/a.jpg").unwrap(), file);
        assert!(fs.stat("/Media/Trips").unwrap().dir);
        assert_eq!(fs.list("/Other").unwrap_err(), FsError::NotFound);
    }

    #[test]
    fn the_folder_holds_shares() {
        let t = Temp::new("nested");
        t.put("Media/Trips/a.jpg", b"x");
        t.put("Old/b.jpg", b"y");
        t.put("stray.txt", b"z");
        let fs = DirFs::new(&t.0, "Media");
        assert_eq!(names(fs.list("").unwrap()), ["Media", "Old"]);
        assert_eq!(names(fs.list("/Old").unwrap()), ["b.jpg"]);
        assert_eq!(fs.read(Lane::Head, "/Media/Trips/a.jpg", 0, 10).unwrap(), b"x");
    }

    #[test]
    fn reading() {
        let t = Temp::new("read");
        t.put("a.bin", b"0123456789");
        let fs = DirFs::new(&t.0, "Media");
        let read = |offset, len| fs.read(Lane::List, "/Media/a.bin", offset, len).unwrap();
        assert_eq!(read(0, 4), b"0123");
        assert_eq!(read(8, 100), b"89");
        assert_eq!(read(10, 5), b"");
        assert_eq!(read(1000, 5), b"");
        assert_eq!(read(0, usize::MAX), b"0123456789");
        let file = fs.open("/Media/a.bin").unwrap();
        let mut buf = [0; 4];
        assert_eq!((file.size(), file.read_at(7, &mut buf).unwrap()), (10, 3));
        assert_eq!(&buf[..3], b"789");
    }

    #[test]
    fn errors() {
        let t = Temp::new("errors");
        t.put("in/a.jpg", b"x");
        let fs = DirFs::new(t.0.join("in"), "Media");
        assert_eq!(fs.read(Lane::Head, "/Media/none.jpg", 0, 1).unwrap_err(), FsError::NotFound);
        assert_eq!(fs.list("/Media/../in").unwrap_err(), FsError::NotFound);
        assert!(matches!(fs.open("/Media"), Err(FsError::Bad(_))));
        assert_eq!(DirFs::new(t.0.join("gone"), "Media").check().unwrap_err(), FsError::NotFound);
    }

    #[test]
    fn a_stick_that_is_pulled_out_is_away() {
        let t = Temp::new("stick");
        t.put("in/Trips/a.jpg", b"x");
        let fs = DirFs::whole(t.0.join("in"), "Stick");
        assert_eq!(fs.stat("/Stick/none.jpg").unwrap_err(), FsError::NotFound);
        std::fs::rename(t.0.join("in"), t.0.join("out")).unwrap();
        let away = |e: FsError| assert_eq!(e.code(), "offline");
        away(fs.list("/Stick/Trips").unwrap_err());
        away(fs.stat("/Stick/Trips/a.jpg").unwrap_err());
        away(fs.read(Lane::Head, "/Stick/Trips/a.jpg", 0, 1).unwrap_err());
        away(fs.open("/Stick/Trips/a.jpg").err().unwrap());
        away(fs.remove("/Stick/Trips/a.jpg").unwrap_err());
        // the reason goes to the user: not there, or no access
        assert_eq!(fs.check().unwrap_err(), FsError::NotFound);
        std::fs::rename(t.0.join("out"), t.0.join("in")).unwrap();
        assert_eq!(names(fs.list("/Stick/Trips").unwrap()), ["a.jpg"]);
    }

    #[test]
    fn a_dead_link_is_not_shown() {
        let t = Temp::new("links");
        t.put("a.jpg", b"x");
        std::os::unix::fs::symlink("nowhere", t.0.join("b.jpg")).unwrap();
        assert_eq!(names(DirFs::new(&t.0, "Media").list("/Media").unwrap()), ["a.jpg"]);
    }
}
