//! The small picture a camera stores inside a photo: a tile for the price of one 64 KB read instead of a whole file.
//! Files may be damaged or made to hurt, so every offset is checked and the number of bytes and requests is limited.
use crate::fs::{Fs, FsError, Lane, Result};
use crate::kinds;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Preview {
    /// EXIF orientation, 1..8
    pub orientation: u8,
    /// size of the full picture, 0 when unknown; tells which part of the preview is black bars
    pub width: u32,
    pub height: u32,
    pub jpeg: Vec<u8>,
}

const HEAD: usize = 64 * 1024;
/// previews for tiles are 5-30 KB; more than this is not worth a tile
const SMALL: u64 = 256 * 1024;
const MIN_WIDTH: u32 = 120;
const CHUNK: usize = 1 << 20;

/// None when the file has no usable small picture.
pub fn embedded(fs: &dyn Fs, path: &str, size: u64) -> Result<Option<Preview>> {
    let name = crate::fs::name(path);
    let mut src = Source::new(fs, path, size);
    if kinds::has_ext(name, &["thm"]) {
        let data = read_all(fs, path, 0, size.min(SMALL * 2), SMALL * 2)?;
        src.parts.push((0, data.clone()));
        let info = src.jpeg_info()?;
        return Ok(shape(&data).map(|_| Preview { orientation: info.orientation, width: 0, height: 0, jpeg: data }));
    }
    let (info, small) = if kinds::has_ext(name, &["jpg", "jpeg"]) {
        let info = src.jpeg_info()?;
        let small = info.thumb;
        (info, small)
    } else if is_raw(name) {
        let (info, found) = src.raw_info()?;
        let small = found.into_iter().filter(|p| p.len <= SMALL && p.width >= MIN_WIDTH).min_by_key(|p| p.width);
        (info, small.map(|p| (p.at, p.len)))
    } else {
        return Ok(None);
    };
    let Some((at, len)) = small.filter(|s| s.1 <= SMALL) else { return Ok(None) };
    let Some(jpeg) = src.get(at, len as usize)? else { return Ok(None) };
    Ok(shape(&jpeg).filter(|s| s.width >= MIN_WIDTH && s.picture && !s.lossless).map(|_| Preview {
        orientation: info.orientation,
        width: info.width,
        height: info.height,
        jpeg,
    }))
}

/// The full picture for a decoder and the orientation to apply; 0 when the decoder reads it from the file itself.
pub fn photo(fs: &dyn Fs, path: &str, size: u64, max: u64) -> Result<(u8, Vec<u8>)> {
    if is_raw(crate::fs::name(path)) {
        let mut src = Source::new(fs, path, size);
        let (info, found) = src.raw_info()?;
        // the largest one that fits; an old camera stores 1936x1288, a newer one the full size
        if let Some(p) = found.into_iter().filter(|p| p.len <= max && p.width >= 1000).max_by_key(|p| p.width) {
            return Ok((info.orientation, read_all(fs, path, p.at, p.len, max)?));
        }
    }
    Ok((0, read_all(fs, path, 0, size, max)?))
}

fn is_raw(name: &str) -> bool {
    kinds::has_ext(name, &["cr2", "dng"])
}

/// Reads `len` bytes (0 = to the end) in pieces, never more than `max`.
fn read_all(fs: &dyn Fs, path: &str, at: u64, len: u64, max: u64) -> Result<Vec<u8>> {
    let too_big = || Err(FsError::Bad("the file is too big".into()));
    if len > max {
        return too_big();
    }
    let mut out: Vec<u8> = Vec::new();
    loop {
        // compared as u64: a size may not fit into the usize of a 32-bit box
        let want = if len == 0 { CHUNK } else { (len - out.len() as u64).min(CHUNK as u64) as usize };
        let mut part = fs.read(Lane::Head, path, at + out.len() as u64, want)?;
        part.truncate(want);
        let short = part.len() < want;
        if out.is_empty() {
            out = part;
        } else {
            // all of it at once, because growing by doubling holds a photo of 60 MB three times for a moment;
            // and too little memory should cost a photo, not the app
            let room = if len == 0 { out.try_reserve(part.len()) } else { out.try_reserve_exact((len - out.len() as u64) as usize) };
            room.map_err(|_| FsError::Other("not enough memory for the photo".into()))?;
            out.append(&mut part);
        }
        if out.len() as u64 > max {
            return too_big();
        }
        if short || (len > 0 && out.len() as u64 >= len) {
            return if out.is_empty() { Err(FsError::Bad("the file is empty".into())) } else { Ok(out) };
        }
    }
}

#[derive(Default)]
struct Info {
    orientation: u8,
    width: u32,
    height: u32,
    thumb: Option<(u64, u64)>,
}

struct Picture {
    at: u64,
    len: u64,
    width: u32,
}

/// The parts of a file read so far. Metadata of a sane file takes one or two reads.
struct Source<'a> {
    fs: &'a dyn Fs,
    path: &'a str,
    size: u64,
    parts: Vec<(u64, Vec<u8>)>,
    reads: usize,
}

impl<'a> Source<'a> {
    fn new(fs: &'a dyn Fs, path: &'a str, size: u64) -> Self {
        Source { fs, path, size, parts: Vec::new(), reads: 0 }
    }

    /// Exactly `len` bytes, or None when the file does not have them or too much was read already.
    fn get(&mut self, at: u64, len: usize) -> Result<Option<Vec<u8>>> {
        let Some(end) = at.checked_add(len as u64).filter(|e| self.size == 0 || *e <= self.size) else { return Ok(None) };
        if len > SMALL as usize {
            return Ok(None);
        }
        let have = |parts: &[(u64, Vec<u8>)]| {
            parts.iter().find(|(from, data)| *from <= at && end <= from + data.len() as u64).map(|(from, data)| {
                let i = (at - from) as usize;
                data[i..i + len].to_vec()
            })
        };
        if let Some(found) = have(&self.parts) {
            return Ok(Some(found));
        }
        if self.reads >= 12 {
            return Ok(None);
        }
        self.reads += 1;
        // the start of a file is worth 64 KB; elsewhere a little more than asked saves the next request
        let mut want = if at == 0 { len.max(HEAD) } else { len.max(8 * 1024) };
        if self.size > 0 {
            want = (self.size - at).min(want as u64) as usize;
        }
        let mut data = self.fs.read(Lane::Head, self.path, at, want)?;
        data.truncate(want);
        self.parts.push((at, data));
        Ok(have(&self.parts))
    }

    fn head(&mut self) -> Result<Vec<u8>> {
        if self.parts.is_empty() {
            self.get(0, 1)?;
        }
        Ok(self.parts.iter().find(|p| p.0 == 0).map(|p| p.1.clone()).unwrap_or_default())
    }

    fn jpeg_info(&mut self) -> Result<Info> {
        let mut info = Info { orientation: 1, ..Info::default() };
        let head = self.head()?;
        let Some(shape) = shape(&head) else { return Ok(info) };
        (info.width, info.height) = (shape.width, shape.height);
        let Some(base) = shape.exif else { return Ok(info) };
        let Some((tiff, first)) = self.tiff(base as u64)? else { return Ok(info) };
        let Some(ifd0) = self.ifd(tiff, first)? else { return Ok(info) };
        info.orientation = ifd0.orientation();
        if info.width == 0 {
            if let Some(exif) = ifd0.one(0x8769) {
                if let Some(e) = self.ifd(tiff, exif)? {
                    (info.width, info.height) = (e.one(0xA002).unwrap_or(0), e.one(0xA003).unwrap_or(0));
                }
            }
        }
        if ifd0.next != 0 && ifd0.next != first {
            if let Some(ifd1) = self.ifd(tiff, ifd0.next)? {
                info.thumb = ifd1.jpeg(tiff);
            }
        }
        Ok(info)
    }

    /// Orientation and all ordinary JPEG pictures of a CR2 or a DNG.
    fn raw_info(&mut self) -> Result<(Info, Vec<Picture>)> {
        let mut info = Info { orientation: 1, ..Info::default() };
        let mut found: Vec<Picture> = Vec::new();
        self.head()?;
        let Some((tiff, first)) = self.tiff(0)? else { return Ok((info, found)) };
        let mut todo = vec![first];
        let mut seen: Vec<u32> = Vec::new();
        while let Some(at) = todo.pop() {
            if at == 0 || seen.contains(&at) || seen.len() >= 8 {
                continue;
            }
            seen.push(at);
            let Some(ifd) = self.ifd(tiff, at)? else { continue };
            if at == first {
                info.orientation = ifd.orientation();
                (info.width, info.height) = (ifd.one(0x100).unwrap_or(0), ifd.one(0x101).unwrap_or(0));
            }
            todo.push(ifd.next);
            if let Some(e) = ifd.entry(0x14A) {
                if e.count == 1 {
                    todo.push(e.value);
                } else if let Some(list) = self.get(tiff.at + e.value as u64, e.count.min(6) as usize * 4)? {
                    todo.extend(list.chunks_exact(4).map(|b| tiff.u32(b)));
                }
            }
            let strip = (ifd.one(0x111), ifd.one(0x117), ifd.one(0x103));
            let strip = match strip {
                (Some(o), Some(n), Some(6 | 7)) => Some((o as u64, n as u64)),
                _ => None,
            };
            for (at, len) in [ifd.jpeg(tiff), strip].into_iter().flatten() {
                if len < 4 || found.iter().any(|p| p.at == at) || at.checked_add(len).is_none_or(|e| self.size > 0 && e > self.size) {
                    continue;
                }
                let start = self.get(at, len.min(4096) as usize)?;
                // the sensor data is a JPEG too, but a lossless one that nothing here can show
                if let Some(s) = start.and_then(|d| shape(&d)).filter(|s| !s.lossless && s.width > 0) {
                    found.push(Picture { at, len, width: s.width });
                }
            }
        }
        Ok((info, found))
    }

    fn tiff(&mut self, at: u64) -> Result<Option<(Tiff, u32)>> {
        let Some(h) = self.get(at, 8)? else { return Ok(None) };
        let tiff = Tiff { at, big: h[0] == b'M' };
        let good = matches!(&h[..4], [b'I', b'I', 42, 0] | [b'M', b'M', 0, 42]);
        Ok(good.then(|| (tiff, tiff.u32(&h[4..8]))))
    }

    fn ifd(&mut self, tiff: Tiff, at: u32) -> Result<Option<Ifd>> {
        let at = tiff.at + at as u64;
        let Some(n) = self.get(at, 2)? else { return Ok(None) };
        let n = tiff.u16(&n) as usize;
        if n == 0 || n > 512 {
            return Ok(None);
        }
        let Some(data) = self.get(at + 2, n * 12)? else { return Ok(None) };
        let entries = data
            .chunks_exact(12)
            .map(|e| {
                let (kind, count) = (tiff.u16(&e[2..4]), tiff.u32(&e[4..8]));
                let value = if kind == 3 { tiff.u16(&e[8..10]) as u32 } else { tiff.u32(&e[8..12]) };
                Tag { tag: tiff.u16(e), count, value }
            })
            .collect();
        // a cut off directory may lack the link to the next one
        let next = self.get(at + 2 + n as u64 * 12, 4)?.map_or(0, |b| tiff.u32(&b));
        Ok(Some(Ifd { entries, next }))
    }
}

#[derive(Clone, Copy)]
struct Tiff {
    at: u64,
    big: bool,
}

impl Tiff {
    fn u16(&self, b: &[u8]) -> u16 {
        let b = [b[0], b[1]];
        if self.big { u16::from_be_bytes(b) } else { u16::from_le_bytes(b) }
    }
    fn u32(&self, b: &[u8]) -> u32 {
        let b = [b[0], b[1], b[2], b[3]];
        if self.big { u32::from_be_bytes(b) } else { u32::from_le_bytes(b) }
    }
}

struct Tag {
    tag: u16,
    count: u32,
    value: u32,
}

struct Ifd {
    entries: Vec<Tag>,
    next: u32,
}

impl Ifd {
    fn entry(&self, tag: u16) -> Option<&Tag> {
        self.entries.iter().find(|e| e.tag == tag)
    }
    /// The value of a tag that holds exactly one.
    fn one(&self, tag: u16) -> Option<u32> {
        self.entry(tag).filter(|e| e.count == 1).map(|e| e.value)
    }
    fn orientation(&self) -> u8 {
        self.one(0x112).filter(|o| (1..=8).contains(o)).unwrap_or(1) as u8
    }
    fn jpeg(&self, tiff: Tiff) -> Option<(u64, u64)> {
        Some((tiff.at + self.one(0x201)? as u64, self.one(0x202)? as u64)).filter(|p| p.1 >= 4)
    }
}

#[derive(Default)]
struct Shape {
    width: u32,
    height: u32,
    lossless: bool,
    /// the header is whole and picture data follows
    picture: bool,
    /// where the TIFF part of the EXIF block starts
    exif: Option<usize>,
}

/// Walks the segments of a JPEG as far as `d` goes. None when it is not a JPEG.
fn shape(d: &[u8]) -> Option<Shape> {
    let mut s = Shape::default();
    if !d.starts_with(&[0xFF, 0xD8]) {
        return None;
    }
    let mut i = 2;
    while let [0xFF, marker, ..] = d[i.min(d.len())..] {
        if matches!(marker, 0x01 | 0xD0..=0xD8) {
            i += 2;
            continue;
        }
        if marker == 0xFF {
            i += 1;
            continue;
        }
        let Some(&[a, b]) = d.get(i + 2..i + 4) else { break };
        let len = u16::from_be_bytes([a, b]) as usize;
        if marker == 0xD9 || len < 2 {
            break;
        }
        match marker {
            0xDA => {
                s.picture = s.width > 0;
                break;
            }
            0xC0..=0xCF if !matches!(marker, 0xC4 | 0xC8 | 0xCC) => {
                let Some(f) = d.get(i + 5..i + 9) else { break };
                (s.height, s.width) = (u16::from_be_bytes([f[0], f[1]]) as u32, u16::from_be_bytes([f[2], f[3]]) as u32);
                s.lossless = matches!(marker, 0xC3 | 0xC7 | 0xCB | 0xCF);
            }
            0xE1 if s.exif.is_none() && d.get(i + 4..i + 10) == Some(b"Exif\0\0") => s.exif = Some(i + 10),
            _ => {}
        }
        i += 2 + len;
    }
    Some(s)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fs::{Entry, File};
    use std::sync::atomic::{AtomicUsize, Ordering::Relaxed};

    struct One {
        data: Vec<u8>,
        bytes: AtomicUsize,
        reads: AtomicUsize,
    }

    impl Fs for One {
        fn check(&self) -> Result<Vec<String>> {
            Ok(vec![])
        }
        fn list(&self, _: &str) -> Result<Vec<Entry>> {
            Err(FsError::NotFound)
        }
        fn stat(&self, _: &str) -> Result<Entry> {
            Err(FsError::NotFound)
        }
        fn read(&self, lane: Lane, _: &str, offset: u64, len: usize) -> Result<Vec<u8>> {
            assert_eq!(lane, Lane::Head);
            let from = (offset.min(self.data.len() as u64)) as usize;
            let part = self.data[from..self.data.len().min(from.saturating_add(len))].to_vec();
            self.reads.fetch_add(1, Relaxed);
            self.bytes.fetch_add(part.len(), Relaxed);
            Ok(part)
        }
        fn open(&self, _: &str) -> Result<Box<dyn File>> {
            Err(FsError::NotFound)
        }
        fn remove(&self, _: &str) -> Result<()> {
            panic!("reading deletes nothing")
        }
    }

    fn one(data: &[u8]) -> One {
        One { data: data.to_vec(), bytes: AtomicUsize::new(0), reads: AtomicUsize::new(0) }
    }
    fn get(data: &[u8], name: &str) -> Option<Preview> {
        embedded(&one(data), name, data.len() as u64).unwrap()
    }

    fn jpeg(w: u16, h: u16, sof: u8, body: usize) -> Vec<u8> {
        let mut v = vec![0xFF, 0xD8, 0xFF, sof, 0, 8, 8];
        v.extend(h.to_be_bytes());
        v.extend(w.to_be_bytes());
        v.push(1);
        v.extend([0xFF, 0xDA, 0, 2]);
        v.resize(v.len() + body, 0x55);
        v.extend([0xFF, 0xD9]);
        v
    }

    struct W {
        big: bool,
    }
    impl W {
        fn s(&self, v: u16) -> [u8; 2] {
            if self.big { v.to_be_bytes() } else { v.to_le_bytes() }
        }
        fn l(&self, v: u32) -> [u8; 4] {
            if self.big { v.to_be_bytes() } else { v.to_le_bytes() }
        }
        fn head(&self, first: u32) -> Vec<u8> {
            let mut v = if self.big { b"MM".to_vec() } else { b"II".to_vec() };
            v.extend(self.s(42));
            v.extend(self.l(first));
            v
        }
        fn ifd(&self, tags: &[(u16, u16, u32)], next: u32) -> Vec<u8> {
            let mut v = self.s(tags.len() as u16).to_vec();
            for (tag, kind, value) in tags {
                v.extend(self.s(*tag));
                v.extend(self.s(*kind));
                v.extend(self.l(1));
                if *kind == 3 {
                    v.extend(self.s(*value as u16));
                    v.extend([0, 0]);
                } else {
                    v.extend(self.l(*value));
                }
            }
            v.extend(self.l(next));
            v
        }
    }

    /// A photo with an EXIF block; `thumb_at` overrides where it says the small picture is.
    fn photo_file(big: bool, orientation: u32, thumb: &[u8], thumb_at: Option<u32>, next: Option<u32>) -> Vec<u8> {
        let w = W { big };
        let mut t = w.head(8);
        let ifd1 = 8 + 2 + 12 + 4;
        t.extend(w.ifd(&[(0x112, 3, orientation)], next.unwrap_or(ifd1)));
        let at = ifd1 + 2 + 24 + 4;
        t.extend(w.ifd(&[(0x201, 4, thumb_at.unwrap_or(at)), (0x202, 4, thumb.len() as u32)], 0));
        t.extend(thumb);
        let mut v = vec![0xFF, 0xD8, 0xFF, 0xE1];
        v.extend((t.len() as u16 + 8).to_be_bytes());
        v.extend(b"Exif\0\0");
        v.extend(t);
        v.extend(&jpeg(6000, 4000, 0xC0, 200_000)[2..]);
        v
    }

    #[test]
    fn reads_a_photo() {
        let thumb = jpeg(160, 120, 0xC0, 5000);
        for big in [false, true] {
            let file = photo_file(big, 6, &thumb, None, None);
            let fs = one(&file);
            let p = embedded(&fs, "/m/a.JPG", file.len() as u64).unwrap().unwrap();
            assert_eq!((p.orientation, p.width, p.height), (6, 6000, 4000));
            assert_eq!(p.jpeg, thumb);
            assert_eq!((fs.reads.load(Relaxed), fs.bytes.load(Relaxed)), (1, HEAD));
        }
        assert_eq!(get(&photo_file(false, 77, &thumb, None, None), "a.jpg").unwrap().orientation, 1);
    }

    #[test]
    fn refuses_useless_previews() {
        assert_eq!(get(&photo_file(false, 1, &jpeg(90, 160, 0xC0, 50), None, None), "a.jpg"), None);
        assert_eq!(get(&photo_file(false, 1, b"not a jpeg at all", None, None), "a.jpg"), None);
        assert_eq!(get(&photo_file(false, 1, &jpeg(160, 120, 0xC0, 50)[..9], None, None), "a.jpg"), None);
        assert_eq!(get(&jpeg(4000, 3000, 0xC0, 90), "a.jpg"), None);
        assert_eq!(get(&photo_file(false, 1, &jpeg(160, 120, 0xC0, 50), None, None), "a.heic"), None);
        assert_eq!(get(b"", "a.jpg"), None);
    }

    #[test]
    fn follows_a_thumbnail_past_the_head() {
        let thumb = jpeg(160, 120, 0xC0, 3000);
        let mut file = photo_file(false, 1, &thumb, Some(100_000 - 12), None);
        file.truncate(100_000);
        file.extend(&thumb);
        let fs = one(&file);
        assert_eq!(embedded(&fs, "a.jpg", file.len() as u64).unwrap().unwrap().jpeg, thumb);
        assert_eq!(fs.reads.load(Relaxed), 2);
    }

    /// Like a CR2: IFD0 has the big JPEG in a strip, IFD1 the small one, IFD3 the lossless sensor data.
    fn cr2(big_at: u32) -> (Vec<u8>, Vec<u8>, Vec<u8>) {
        let w = W { big: false };
        let (small, big, raw) = (jpeg(160, 120, 0xC0, 900), jpeg(5184, 3456, 0xC0, 150_000), jpeg(2592, 3516, 0xC3, 500));
        let i0 = 16;
        let i1 = i0 + 2 + 12 * 6 + 4;
        let i3 = i1 + 2 + 12 * 2 + 4;
        let small_at = i3 + 2 + 12 * 3 + 4;
        let raw_at = small_at + small.len() as u32;
        let mut v = w.head(i0);
        v.extend(b"CR\x02\0\0\0\0\0");
        v.extend(w.ifd(&[(0x100, 3, 5184), (0x101, 3, 3456), (0x103, 3, 6), (0x111, 4, big_at), (0x112, 3, 8), (0x117, 4, big.len() as u32)], i1));
        v.extend(w.ifd(&[(0x201, 4, small_at), (0x202, 4, small.len() as u32)], i3));
        v.extend(w.ifd(&[(0x103, 3, 6), (0x111, 4, raw_at), (0x117, 4, raw.len() as u32)], 0));
        v.extend(&small);
        v.extend(raw);
        v.resize(100_000, 0);
        v.extend(&big);
        v.resize(v.len() + 1_000_000, 7);
        (v, small, big)
    }

    #[test]
    fn reads_a_cr2() {
        let (file, small, big) = cr2(100_000);
        let fs = one(&file);
        let p = embedded(&fs, "a.CR2", file.len() as u64).unwrap().unwrap();
        assert_eq!((p.orientation, p.width, p.height), (8, 5184, 3456));
        assert!(p.jpeg == small);
        assert!(fs.bytes.load(Relaxed) < 80_000);
        let (o, data) = photo(&fs, "a.CR2", file.len() as u64, 1 << 26).unwrap();
        assert!(o == 8 && data == big);
        // no usable picture inside: the whole file, the decoder may know better
        let (file, ..) = cr2(5);
        let (o, data) = photo(&one(&file), "a.cr2", file.len() as u64, 1 << 26).unwrap();
        assert!(o == 0 && data == file);
    }

    #[test]
    fn reads_whole_files() {
        for len in [1usize, CHUNK - 1, CHUNK, CHUNK * 2 + 5] {
            let data: Vec<u8> = (0..len).map(|i| i as u8).collect();
            for size in [0, len as u64] {
                assert!(photo(&one(&data), "a.png", size, 1 << 30).unwrap() == (0, data.clone()));
            }
            assert!(photo(&one(&data), "a.png", 0, len as u64 - 1).is_err());
        }
        assert_eq!(photo(&one(&[1; 50]), "a.jpg", 50, 49).unwrap_err().code(), "bad");
        assert_eq!(photo(&one(&[]), "a.jpg", 10, 49).unwrap_err().code(), "bad");
    }

    #[test]
    fn reads_a_thm() {
        let thm = photo_file(false, 1, &jpeg(160, 120, 0xC0, 10), None, None);
        let p = get(&thm, "a.THM").unwrap();
        assert_eq!((p.width, p.height), (0, 0));
        assert!(p.jpeg == thm);
        assert_eq!(get(b"text", "a.thm"), None);
        assert!(embedded(&one(&[]), "a.thm", 0).is_err());
    }

    #[test]
    fn hostile_files_end_quickly() {
        let w = W { big: false };
        let thumb = jpeg(160, 120, 0xC0, 50);
        let mut files = vec![
            photo_file(false, 1, &thumb, Some(u32::MAX), None),
            photo_file(false, 1, &thumb, None, Some(8)),
            photo_file(false, 1, &thumb, None, Some(u32::MAX)),
            [vec![0xFF, 0xD8], vec![0xFF; 70_000]].concat(),
            [vec![0xFF, 0xD8], [0xFF, 0xD0].repeat(40_000)].concat(),
            [vec![0xFF, 0xD8], [0xFF, 0xE0, 0, 2].repeat(40_000)].concat(),
            vec![0xFF, 0xD8, 0xFF, 0xE1, 0, 0],
        ];
        // directories that point at each other and at themselves
        let mut t = w.head(16);
        t.resize(16, 0);
        let i1 = 16 + 2 + 36 + 4;
        t.extend(w.ifd(&[(0x14A, 4, 16), (0x201, 4, u32::MAX), (0x202, 4, u32::MAX)], i1));
        t.extend(w.ifd(&[(0x14A, 4, i1), (0x111, 4, 1), (0x117, 4, u32::MAX)], 16));
        files.push(t.clone());
        // a chain of directories without an end
        let mut chain = w.head(8);
        for i in 0..20_000u32 {
            chain.extend(w.ifd(&[(0x100, 3, 1)], 8 + (i + 1) * 18));
        }
        files.push(chain);
        files.push([w.head(8), vec![0xFF; 5000]].concat());
        for f in &files {
            for name in ["a.jpg", "a.cr2", "a.dng", "a.thm"] {
                for size in [f.len() as u64, 0, u64::MAX, 10] {
                    let fs = one(f);
                    let _ = embedded(&fs, name, size);
                    assert!(fs.reads.load(Relaxed) <= 13 && fs.bytes.load(Relaxed) <= 1 << 20, "{name}");
                    let _ = photo(&fs, name, size, 1 << 20);
                }
            }
        }
    }

    /// Sizes that do not fit into 32 bits, as a listing of a damaged disk may tell them.
    #[test]
    fn sizes_beyond_four_gigabytes() {
        let small = jpeg(160, 120, 0xC0, 3000);
        let mut data = small.clone();
        data.resize(300_000, 0);
        for size in [1 << 32, (1 << 32) + 1, u64::MAX] {
            assert_eq!(embedded(&one(&data), "a.jpg", size).unwrap(), None);
            assert!(embedded(&one(&small), "a.thm", size).unwrap().is_some());
            assert!(matches!(photo(&one(&data), "a.jpg", size, 64 << 20), Err(FsError::Bad(_))));
        }
        assert_eq!(photo(&one(&vec![1; 5 << 20]), "a.jpg", 5 << 20, 64 << 20).unwrap().1.len(), 5 << 20);
        assert_eq!(photo(&one(&vec![1; 5 << 20]), "a.jpg", 0, 64 << 20).unwrap().1.len(), 5 << 20);
    }

    #[test]
    fn damaged_files_never_panic() {
        let (raw, ..) = cr2(2000);
        let photo_ = photo_file(true, 6, &jpeg(160, 120, 0xC0, 300), None, None);
        let mut seed = 1u32;
        let mut next = move || {
            seed ^= seed << 13;
            seed ^= seed >> 17;
            seed ^= seed << 5;
            seed as usize
        };
        for (file, name, head) in [(&raw[..8000], "a.cr2", 1200), (&photo_[..2000], "a.jpg", 420)] {
            for cut in 0..head {
                let _ = get(&file[..cut], name);
            }
            for _ in 0..20_000 {
                let mut f = file.to_vec();
                for _ in 0..1 + next() % 4 {
                    f[next() % head] = next() as u8;
                }
                let fs = one(&f);
                let _ = embedded(&fs, name, f.len() as u64);
                assert!(fs.reads.load(Relaxed) <= 13);
                let _ = photo(&fs, name, f.len() as u64, 1 << 20);
            }
        }
    }
}
