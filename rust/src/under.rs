//! Several sources side by side: two servers may both have a share "Media", and a source may be a folder deep in a share.
//! Each source is shown under a name of its own, `/Name/...`; this is where that name becomes the real place.
use std::sync::Arc;

use crate::fs::{Entry, File, Fs, FsError, Lane, Result};

/// `/shown/x` is `/real/x` of the server. Nothing else of the server can be reached.
pub struct Under {
    fs: Arc<dyn Fs>,
    shown: String,
    real: String,
}

impl Under {
    /// `real` is `Share` or `Share/folder`.
    pub fn new(fs: Arc<dyn Fs>, shown: &str, real: &str) -> Under {
        let path = |p: &str| p.split('/').filter(|s| !s.is_empty()).fold(String::new(), |out, s| out + "/" + s);
        Under { fs, shown: path(shown), real: path(real) }
    }

    fn real(&self, path: &str) -> Result<String> {
        match path.trim_end_matches('/').strip_prefix(&self.shown) {
            Some(rest) if (rest.is_empty() || rest.starts_with('/')) && !rest.split('/').any(|s| s == "..") => Ok(format!("{}{rest}", self.real)),
            _ => Err(FsError::NotFound),
        }
    }
}

impl Fs for Under {
    fn check(&self) -> Result<Vec<String>> {
        self.fs.check()
    }
    fn list(&self, path: &str) -> Result<Vec<Entry>> {
        self.fs.list(&self.real(path)?)
    }
    fn stat(&self, path: &str) -> Result<Entry> {
        self.fs.stat(&self.real(path)?)
    }
    fn read(&self, lane: Lane, path: &str, offset: u64, len: usize) -> Result<Vec<u8>> {
        self.fs.read(lane, &self.real(path)?, offset, len)
    }
    fn open(&self, path: &str) -> Result<Box<dyn File>> {
        self.fs.open(&self.real(path)?)
    }
    fn remove(&self, path: &str) -> Result<()> {
        self.fs.remove(&self.real(path)?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dirfs::DirFs;

    #[test]
    fn a_folder_of_a_share_under_another_name() {
        let base = std::env::temp_dir().join(format!("under-{}", std::process::id()));
        let trip = base.join("Public/Фото/Озеро");
        std::fs::create_dir_all(&trip).unwrap();
        std::fs::write(trip.join("a.jpg"), b"12345").unwrap();
        std::fs::write(base.join("Public/secret.jpg"), b"1").unwrap();
        let fs = Under::new(Arc::new(DirFs::new(&base, "Public")), "Фото 2", "Public/Фото/");
        assert_eq!(fs.list("/Фото 2").unwrap()[0].name, "Озеро");
        assert_eq!(fs.stat("/Фото 2/Озеро/a.jpg").unwrap().size, 5);
        assert_eq!(fs.read(Lane::List, "/Фото 2/Озеро/a.jpg", 1, 3).unwrap(), b"234");
        assert_eq!(fs.open("/Фото 2/Озеро/a.jpg").unwrap().size(), 5);
        for outside in ["/Public/Фото/Озеро", "/Фото 22/Озеро", "/Фото 2/../secret.jpg", "/"] {
            assert_eq!(fs.list(outside).unwrap_err(), FsError::NotFound, "{outside}");
        }
        assert_eq!(fs.remove("/Public/secret.jpg").unwrap_err(), FsError::NotFound);
        fs.remove("/Фото 2/Озеро/a.jpg").unwrap();
        assert!(!trip.join("a.jpg").exists() && base.join("Public/secret.jpg").exists());
        let _ = std::fs::remove_dir_all(base);
    }
}
