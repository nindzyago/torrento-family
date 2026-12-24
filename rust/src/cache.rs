//! Ready pictures on the box, limited in size: those not looked at for the longest time go first.
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, MutexGuard};
use std::time::{Duration, SystemTime};

/// One file per picture: `TFC1`, length of the key, the key, a checksum, the picture. A file cut short by a full disk
/// or a pulled plug fails the checksum and is thrown away.
pub struct Cache {
    dir: PathBuf,
    limit: AtomicU64,
    /// None until the folder is read, which takes a while with thousands of files and is not needed for reading
    index: Mutex<Option<Index>>,
    names: AtomicU64,
}

#[derive(Default)]
struct Index {
    files: HashMap<u64, (u64, SystemTime)>,
    total: u64,
}

const MAGIC: &[u8] = b"TFC1";
const EXT: &str = "pic";
/// No tile is larger than this, and hardly any picture for the whole screen is smaller.
const TILE: u64 = 64 << 10;
/// Writing the time of use every time would wear the flash for nothing.
const TOUCH: Duration = Duration::from_secs(24 * 3600);

impl Cache {
    /// Touches no files; a folder that cannot be used makes a cache that remembers nothing.
    pub fn open(dir: PathBuf, limit_bytes: u64) -> Cache {
        Cache { dir, limit: AtomicU64::new(limit_bytes), index: Mutex::new(None), names: AtomicU64::new(0) }
    }

    pub fn get(&self, key: &str) -> Option<Vec<u8>> {
        let id = hash(key.as_bytes());
        let path = self.path(id);
        let mut data = fs::read(&path).ok()?;
        let Some(start) = body(&data, key) else {
            // another key with the same hash is not a reason to delete
            if body_any(&data).is_none() {
                let mut index = self.lock();
                let _ = fs::remove_file(&path);
                if let Some(i) = index.as_mut() {
                    i.forget(id);
                }
            }
            return None;
        };
        data.drain(..start);
        self.touch(id, &path);
        Some(data)
    }

    pub fn put(&self, key: &str, data: &[u8]) {
        let size = (MAGIC.len() + 2 + key.len() + 8 + data.len()) as u64;
        if key.len() > u16::MAX as usize || data.is_empty() || size > self.limit() / 8 {
            return;
        }
        let id = hash(key.as_bytes());
        let mut file = Vec::with_capacity(size as usize);
        file.extend(MAGIC);
        file.extend((key.len() as u16).to_le_bytes());
        file.extend(key.as_bytes());
        file.extend(hash(data).to_le_bytes());
        file.extend(data);
        let temp = self.dir.join(format!("{}.tmp", self.names.fetch_add(1, Ordering::Relaxed)));
        // the system may have emptied our folder
        let written = fs::write(&temp, &file).or_else(|_| fs::create_dir_all(&self.dir).and_then(|_| fs::write(&temp, &file)));
        // the file appears and is counted in one step, or another thread could throw away the new one for the old one
        let mut index = self.lock();
        let index = self.read_index(&mut index);
        if written.and_then(|_| fs::rename(&temp, self.path(id))).is_err() {
            let _ = fs::remove_file(&temp);
            return;
        }
        index.forget(id);
        index.files.insert(id, (size, SystemTime::now()));
        index.total += size;
        if index.total > self.limit() {
            self.shrink(index);
        }
    }

    fn limit(&self) -> u64 {
        self.limit.load(Ordering::Relaxed)
    }

    /// The user has given it more room or less; with less the oldest pictures go at once.
    pub fn set_limit(&self, bytes: u64) {
        if self.limit.swap(bytes, Ordering::Relaxed) == bytes {
            return;
        }
        let mut index = self.lock();
        let index = self.read_index(&mut index);
        if index.total > bytes {
            self.shrink(index);
        }
    }

    pub fn size(&self) -> u64 {
        let mut index = self.lock();
        self.read_index(&mut index).total
    }

    pub fn clear(&self) {
        let mut index = self.lock();
        for (path, _) in self.list() {
            let _ = fs::remove_file(path);
        }
        *index = None;
    }

    fn lock(&self) -> MutexGuard<'_, Option<Index>> {
        self.index.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn path(&self, id: u64) -> PathBuf {
        self.dir.join(format!("{id:016x}.{EXT}"))
    }

    fn list(&self) -> Vec<(PathBuf, fs::Metadata)> {
        let Ok(dir) = fs::read_dir(&self.dir) else { return Vec::new() };
        dir.flatten()
            .filter(|e| Path::new(&e.file_name()).extension().is_some_and(|x| x == EXT))
            .filter_map(|e| Some((e.path(), e.metadata().ok()?)))
            .collect()
    }

    fn read_index<'a>(&self, slot: &'a mut Option<Index>) -> &'a mut Index {
        slot.get_or_insert_with(|| {
            let mut index = Index::default();
            for (path, meta) in self.list() {
                let Some(id) = path.file_stem().and_then(|s| u64::from_str_radix(s.to_str()?, 16).ok()) else { continue };
                index.files.insert(id, (meta.len(), meta.modified().unwrap_or(SystemTime::UNIX_EPOCH)));
                index.total += meta.len();
            }
            index
        })
    }

    /// Down to 90 % at once, so that the next pictures do not wait for it. Whole screens go first, until they have a
    /// quarter of the room: one takes as much as fourteen tiles, and an album without tiles is what people notice.
    fn shrink(&self, index: &mut Index) {
        let limit = self.limit();
        let mut all: Vec<(SystemTime, u64, u64)> = index.files.iter().map(|(id, f)| (f.1, *id, f.0)).collect();
        all.sort_unstable();
        let mut screens: u64 = all.iter().map(|f| f.2).filter(|size| *size > TILE).sum();
        for large in [true, false] {
            for (_, id, size) in &all {
                if index.total <= limit / 10 * 9 || (large && screens <= limit / 4) {
                    break;
                }
                if (large && *size <= TILE) || !index.files.contains_key(id) {
                    continue;
                }
                if *size > TILE {
                    screens = screens.saturating_sub(*size);
                }
                let _ = fs::remove_file(self.path(*id));
                index.forget(*id);
            }
        }
    }

    fn touch(&self, id: u64, path: &Path) {
        let now = SystemTime::now();
        let Ok(mut index) = self.index.try_lock() else { return };
        let last = match index.as_mut() {
            Some(i) => i.files.get_mut(&id).map(|f| std::mem::replace(&mut f.1, now)),
            None => None,
        };
        drop(index);
        let last = last.or_else(|| fs::metadata(path).and_then(|m| m.modified()).ok());
        if last.is_some_and(|t| now.duration_since(t).is_ok_and(|d| d > TOUCH)) {
            let _ = fs::File::options().append(true).open(path).and_then(|f| f.set_modified(now));
        }
    }
}

impl Index {
    fn forget(&mut self, id: u64) {
        if let Some((size, _)) = self.files.remove(&id) {
            self.total = self.total.saturating_sub(size);
        }
    }
}

/// Where the picture starts, and the key; None for a damaged file.
fn body_any(file: &[u8]) -> Option<(usize, &[u8])> {
    let rest = file.strip_prefix(MAGIC)?;
    let len = u16::from_le_bytes(rest.get(..2)?.try_into().ok()?) as usize;
    let key = rest.get(2..2 + len)?;
    let sum = u64::from_le_bytes(rest.get(2 + len..10 + len)?.try_into().ok()?);
    let data = &rest[10 + len..];
    (!data.is_empty() && hash(data) == sum).then_some((file.len() - data.len(), key))
}

fn body(file: &[u8], key: &str) -> Option<usize> {
    body_any(file).filter(|(_, k)| *k == key.as_bytes()).map(|(start, _)| start)
}

/// FNV-1a, eight bytes at a time for speed; only has to be stable and to notice damage.
pub(crate) fn hash(data: &[u8]) -> u64 {
    const PRIME: u64 = 0x100_0000_01b3;
    let chunks = data.chunks_exact(8);
    let tail = chunks.remainder();
    let mut h = 0xcbf2_9ce4_8422_2325 ^ data.len() as u64;
    for c in chunks {
        let v = c.iter().rev().fold(0u64, |v, b| v << 8 | *b as u64);
        h = (h ^ v).wrapping_mul(PRIME);
        h ^= h >> 32;
    }
    for b in tail {
        h = (h ^ *b as u64).wrapping_mul(PRIME);
    }
    h ^ h >> 29
}

#[cfg(test)]
mod tests {
    use super::*;

    fn dir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("tf-cache-{}-{name}", std::process::id()));
        let _ = fs::remove_dir_all(&d);
        d
    }

    #[test]
    fn keeps_and_returns() {
        let d = dir("keep");
        let c = Cache::open(d.clone(), 1 << 20);
        assert_eq!((c.get("a"), c.size()), (None, 0));
        c.put("a", b"one");
        c.put("a", b"three");
        c.put("ключ", &[7; 1000]);
        c.put("empty", b"");
        c.put("huge", &vec![0; 1 << 20]);
        assert_eq!(c.get("a").as_deref(), Some(&b"three"[..]));
        let size = c.size();
        let again = Cache::open(d.clone(), 1 << 20);
        assert_eq!(again.get("ключ").map(|v| v.len()), Some(1000));
        assert_eq!((again.size(), again.get("empty"), again.get("huge")), (size, None, None));
        fs::write(d.join("other.txt"), "not ours").unwrap();
        again.clear();
        assert_eq!((again.size(), again.get("a"), d.join("other.txt").exists()), (0, None, true));
        let _ = fs::remove_dir_all(d);
    }

    #[test]
    fn the_oldest_go_first() {
        let d = dir("lru");
        let c = Cache::open(d.clone(), 100_000);
        for i in 0..200 {
            c.put(&format!("k{i}"), &[1; 1000]);
            assert!(c.get("k0").is_some(), "in use, must stay ({i})");
            assert!(c.size() <= 100_000);
        }
        assert!(c.get("k1").is_none() && c.get("k199").is_some());
        let _ = fs::remove_dir_all(d);
    }

    #[test]
    fn whole_screens_give_way_to_tiles() {
        let d = dir("kinds");
        let c = Cache::open(d.clone(), 4 << 20);
        for i in 0..40 {
            c.put(&format!("tile{i}"), &[1; 20_000]);
        }
        for i in 0..30 {
            c.put(&format!("screen{i}"), &vec![2; 200_000]);
        }
        assert!((0..40).all(|i| c.get(&format!("tile{i}")).is_some()));
        assert!(c.get("screen0").is_none() && c.get("screen29").is_some());
        // tiles alone may take it all
        for i in 40..400 {
            c.put(&format!("tile{i}"), &[1; 20_000]);
        }
        assert!(c.size() <= 4 << 20 && c.size() > 3 << 20);
        assert!(c.get("tile399").is_some() && c.get("tile40").is_none());
        c.set_limit(1 << 20);
        assert!(c.size() <= 1 << 20 && c.size() > 700_000 && c.get("tile399").is_some());
        let _ = fs::remove_dir_all(d);
    }

    #[test]
    fn survives_damage() {
        let d = dir("damage");
        let c = Cache::open(d.clone(), 1 << 20);
        c.put("a", &[9; 500]);
        let path = c.path(hash(b"a"));
        let good = fs::read(&path).unwrap();
        for cut in 0..good.len() {
            fs::write(&path, &good[..cut]).unwrap();
            assert_eq!(c.get("a"), None, "{cut}");
            assert!(!path.exists());
        }
        let mut bad = good.clone();
        *bad.last_mut().unwrap() ^= 1;
        fs::write(&path, bad).unwrap();
        assert_eq!(c.get("a"), None);
        // the system empties caches when it needs space
        fs::remove_dir_all(&d).unwrap();
        c.put("a", b"back");
        assert_eq!(c.get("a").as_deref(), Some(&b"back"[..]));
        // a place where nothing can be written
        let file = d.join("file");
        fs::write(&file, "x").unwrap();
        let none = Cache::open(file, 1 << 20);
        none.put("a", b"x");
        assert_eq!((none.get("a"), none.size()), (None, 0));
        let _ = fs::remove_dir_all(d);
    }

    #[test]
    fn many_threads() {
        let d = dir("threads");
        let c = Cache::open(d.clone(), 60_000);
        std::thread::scope(|s| {
            for t in 0..4 {
                let c = &c;
                s.spawn(move || {
                    for i in 0..300 {
                        let k = format!("k{}", (i * 7 + t) % 90);
                        if let Some(v) = c.get(&k) {
                            assert!(v.iter().all(|b| *b == v[0]) && v.len() == 900);
                        }
                        c.put(&k, &[t as u8; 900]);
                    }
                });
            }
        });
        assert!(c.size() <= 60_000);
        let on_disk: u64 = c.list().iter().map(|f| f.1.len()).sum();
        assert_eq!(on_disk, c.size());
        let _ = fs::remove_dir_all(d);
    }
}
