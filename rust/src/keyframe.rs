//! One whole picture out of an MP4 or MOV, still packed: its index is read, then the bytes of that picture and nothing
//! else. The players of the box read megabytes around it and one file after another.
//! Files may be damaged or made to hurt, so every offset is checked and the number of bytes and requests is limited.
use crate::fs::{Fs, FsError, Lane, Result};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Codec {
    Avc = 1,
    Hevc = 2,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct KeyFrame {
    pub codec: Codec,
    /// clockwise, in quarters of a turn
    pub turns: u8,
    /// as stored
    pub width: u32,
    pub height: u32,
    /// as shown, before the turn: old formats have pixels that are not square
    pub shown: (u32, u32),
    /// the headers of the stream, then the picture, both with start codes
    pub config: Vec<u8>,
    pub data: Vec<u8>,
}

const HEAD: usize = 4 * 1024;
/// what usually holds a whole index
const INDEX: usize = 128 * 1024;
const MAX_INDEX: u64 = 24 << 20;
const MAX_PICTURE: u64 = 8 << 20;
/// the very first picture is often black or shows the ground
const LATEST_MS: u64 = 3_000;

/// None when the file is of another kind, or its picture is not for a plain decoder (encrypted, in fragments, H.264 with 10 bits).
pub fn keyframe(fs: &dyn Fs, path: &str) -> Result<Option<KeyFrame>> {
    let Some(moov) = index(fs, path)? else { return Ok(None) };
    let Some(plan) = plan(&moov) else { return Ok(None) };
    let data = fs.read(Lane::Head, path, plan.at, plan.len as usize)?;
    if data.len() < plan.len as usize {
        return Ok(None);
    }
    Ok(start_codes(&data, plan.prefix).map(|data| KeyFrame { data, ..plan.frame }))
}

/// The inside of the "moov" box.
fn index(fs: &dyn Fs, path: &str) -> Result<Option<Vec<u8>>> {
    let mut at = 0u64;
    let mut part = fs.read(Lane::Head, path, 0, HEAD)?;
    let mut from = 0u64;
    for step in 0..32 {
        let Some(end) = at.checked_add(16) else { return Ok(None) };
        if at < from || end > from + part.len() as u64 {
            from = at;
            part = fs.read(Lane::Head, path, at, INDEX)?;
        }
        let rest = &part[(at - from) as usize..];
        let Some((kind, body, size)) = header(rest) else { return Ok(None) };
        if step == 0 && ![b"ftyp", b"moov", b"mdat", b"wide", b"free", b"skip", b"pnot"].contains(&&kind) {
            return Ok(None);
        }
        // a box that goes on to the end of the file has nothing behind it
        let Some(size) = size else { return Ok(None) };
        if &kind == b"moov" {
            if size > MAX_INDEX {
                return Ok(None);
            }
            let size = size as usize;
            let mut moov = rest[..size.min(rest.len())].to_vec();
            if moov.len() < size {
                let more = fs.read(Lane::Head, path, at + moov.len() as u64, size - moov.len())?;
                moov.extend_from_slice(&more);
            }
            return Ok((moov.len() == size).then(|| moov.split_off(body)));
        }
        let Some(next) = at.checked_add(size) else { return Ok(None) };
        at = next;
    }
    Ok(None)
}

/// Name, length of the header, and size of the box, None = to the end.
fn header(b: &[u8]) -> Option<([u8; 4], usize, Option<u64>)> {
    let kind: [u8; 4] = b.get(4..8)?.try_into().ok()?;
    let (body, size) = match be32(b, 0)? {
        0 => return Some((kind, 8, None)),
        1 => (16, u64::from(be32(b, 8)?) << 32 | u64::from(be32(b, 12)?)),
        n => (8, u64::from(n)),
    };
    (size >= body as u64).then_some((kind, body, Some(size)))
}

fn be32(b: &[u8], at: usize) -> Option<u32> {
    Some(u32::from_be_bytes(b.get(at..at.checked_add(4)?)?.try_into().ok()?))
}

fn be16(b: &[u8], at: usize) -> Option<usize> {
    Some(usize::from(*b.get(at)?) << 8 | usize::from(*b.get(at + 1)?))
}

/// The boxes lying next to each other in `b`; stops at the first damaged one.
fn boxes(b: &[u8]) -> impl Iterator<Item = ([u8; 4], &[u8])> {
    let mut rest = b;
    std::iter::from_fn(move || {
        let (kind, body, size) = header(rest)?;
        let size = size.map_or(rest.len(), |s| usize::try_from(s).unwrap_or(usize::MAX));
        let inside = rest.get(body..size)?;
        rest = &rest[size..];
        Some((kind, inside))
    })
}

fn find<'a>(b: &'a [u8], path: &[&[u8; 4]]) -> Option<&'a [u8]> {
    path.iter().try_fold(b, |b, name| boxes(b).find(|(kind, _)| kind == *name).map(|(_, inside)| inside))
}

struct Plan {
    frame: KeyFrame,
    prefix: usize,
    at: u64,
    len: u64,
}

fn plan(moov: &[u8]) -> Option<Plan> {
    let track = boxes(moov).filter(|(kind, _)| kind == b"trak").map(|(_, t)| t).find(|t| {
        find(t, &[b"mdia", b"hdlr"]).and_then(|h| h.get(8..12)) == Some(b"vide")
    })?;
    let table = find(track, &[b"mdia", b"minf", b"stbl"])?;
    let entry = find(table, &[b"stsd"])?.get(8..)?;
    let (kind, _, _) = header(entry)?;
    // the sizes, then 50 bytes nobody needs; the boxes with the headers of the stream follow
    let (width, height) = (be16(entry, 32)? as u32, be16(entry, 34)? as u32);
    let inside = entry.get(86..header(entry)?.2?.try_into().ok()?)?;
    let (codec, config, prefix) = match &kind {
        b"avc1" | b"avc3" => avc(find(inside, &[b"avcC"])?)?,
        b"hvc1" | b"hev1" => hevc(find(inside, &[b"hvcC"])?)?,
        _ => return None,
    };
    // HDR (PQ and HLG) looks pale unless it is turned into the colours of a common screen: the system can do that
    let colour = find(inside, &[b"colr"]).filter(|c| c.starts_with(b"ncl"));
    if colour.and_then(|c| be16(c, 6)).is_some_and(|transfer| transfer == 16 || transfer == 18) {
        return None;
    }
    let scale = |b: &[u8]| be32(b, if *b.first()? == 1 { 20 } else { 12 }).map(u64::from).filter(|s| *s > 0);
    let sample = near_start(table, scale(find(track, &[b"mdia", b"mdhd"])?)?)?;
    let (at, len) = place(table, sample)?;
    if len == 0 || len > MAX_PICTURE || width == 0 || height == 0 {
        return None;
    }
    let (turns, shown) = find(track, &[b"tkhd"]).and_then(shape).unwrap_or((0, (width, height)));
    Some(Plan { frame: KeyFrame { codec, turns, width, height, shown, config, data: Vec::new() }, prefix, at, len })
}

/// The turn and the size from the header of the track.
fn shape(tkhd: &[u8]) -> Option<(u8, (u32, u32))> {
    let m = if *tkhd.first()? == 1 { 52 } else { 40 };
    let at = |i: usize| be32(tkhd, m + i * 4).map(|v| v as i32);
    let turns = match (at(0)?, at(1)?, at(3)?, at(4)?) {
        (0, b, c, 0) if b > 0 && c < 0 => 1,
        (a, 0, 0, d) if a < 0 && d < 0 => 2,
        (0, b, c, 0) if b < 0 && c > 0 => 3,
        _ => 0,
    };
    let size = (be32(tkhd, m + 36)? >> 16, be32(tkhd, m + 40)? >> 16);
    (size.0 > 0 && size.1 > 0).then_some((turns, size))
}

/// The number, from 0, of the whole picture nearest to a tenth of the length, not later than the first seconds.
fn near_start(table: &[u8], scale: u64) -> Option<u64> {
    let stts = find(table, &[b"stts"])?;
    let runs: Vec<(u64, u64)> = stts.get(8..)?.chunks_exact(8).take(be32(stts, 4)? as usize)
        .map(|r| (u64::from(be32(r, 0).unwrap_or(0)), u64::from(be32(r, 4).unwrap_or(0)))).collect();
    let length = runs.iter().fold(0u64, |sum, (n, d)| sum.saturating_add(n * d));
    let target = (length / 10).min(LATEST_MS * scale / 1000);
    let time = |sample: u64| {
        let (mut first, mut at) = (0u64, 0u64);
        for (n, d) in &runs {
            if sample < first + n {
                return at.saturating_add((sample - first) * d);
            }
            first += n;
            at = at.saturating_add(n * d);
        }
        u64::MAX
    };
    let Some(stss) = find(table, &[b"stss"]) else {
        // every picture is a whole one
        let (mut first, mut at) = (0u64, 0u64);
        for (n, d) in runs {
            if d > 0 && target < at.saturating_add(n * d) {
                return Some(first + (target - at) / d);
            }
            first += n;
            at = at.saturating_add(n * d);
        }
        return Some(0);
    };
    let whole = stss.get(8..)?.chunks_exact(4).take(be32(stss, 4)? as usize).filter_map(|c| be32(c, 0)?.checked_sub(1)).map(u64::from);
    let mut best = None;
    for sample in whole {
        let t = time(sample);
        let far = t.abs_diff(target);
        if best.is_none_or(|(least, _)| far < least) {
            best = Some((far, sample));
        }
        if t > target {
            break;
        }
    }
    best.map(|(_, sample)| sample)
}

/// Where the sample lies in the file, and its size.
fn place(table: &[u8], sample: u64) -> Option<(u64, u64)> {
    let stsz = find(table, &[b"stsz"])?;
    let same = u64::from(be32(stsz, 4)?);
    if sample >= u64::from(be32(stsz, 8)?) {
        return None;
    }
    let size = |i: u64| if same > 0 { Some(same) } else { be32(stsz, usize::try_from(i).ok()?.checked_mul(4)?.checked_add(12)?).map(u64::from) };
    // runs of chunks with the same number of samples
    let stsc = find(table, &[b"stsc"])?;
    let runs: Vec<(u64, u64, u32)> = stsc.get(8..)?.chunks_exact(12).take(be32(stsc, 4)? as usize)
        .map(|r| (u64::from(be32(r, 0).unwrap_or(0)), u64::from(be32(r, 4).unwrap_or(0)), be32(r, 8).unwrap_or(0))).collect();
    let mut first = 0u64;
    let mut found = None;
    for (i, &(chunk, per, kind)) in runs.iter().enumerate() {
        if chunk == 0 || per == 0 {
            return None;
        }
        let chunks = runs.get(i + 1).map_or(Some(u64::MAX / per), |next| next.0.checked_sub(chunk))?;
        let here = chunks.saturating_mul(per);
        if sample - first < here {
            // clips put together without packing them anew: this one has other headers than the first
            if kind != 1 {
                return None;
            }
            let n = (sample - first) / per;
            found = Some((chunk - 1 + n, first + n * per));
            break;
        }
        first += here;
    }
    let (chunk, first) = found?;
    let chunk = usize::try_from(chunk).ok()?;
    let start = match find(table, &[b"stco"]) {
        Some(stco) => u64::from(be32(stco, chunk.checked_mul(4)?.checked_add(8)?)?),
        None => {
            let co64 = find(table, &[b"co64"])?;
            let at = chunk.checked_mul(8)?.checked_add(8)?;
            u64::from(be32(co64, at)?) << 32 | u64::from(be32(co64, at + 4)?)
        }
    };
    let before = if same > 0 { (sample - first).checked_mul(same)? } else { (first..sample).try_fold(0u64, |sum, i| sum.checked_add(size(i)?))? };
    Some((start.checked_add(before)?, size(sample)?))
}

type Config = (Codec, Vec<u8>, usize);

fn unit(out: &mut Vec<u8>, data: &[u8]) {
    out.extend_from_slice(&[0, 0, 0, 1]);
    out.extend_from_slice(data);
}

fn avc(b: &[u8]) -> Option<Config> {
    // baseline, main, extended and high: 8 bits, 4:2:0
    if ![66, 77, 88, 100].contains(b.get(1)?) {
        return None;
    }
    let prefix = usize::from(b.get(4)? & 3) + 1;
    let mut out = Vec::new();
    let mut at = 5;
    for mask in [0x1f, 0xff] {
        let count = b.get(at)? & mask;
        at += 1;
        for _ in 0..count {
            let len = be16(b, at)?;
            unit(&mut out, b.get(at + 2..at + 2 + len)?);
            at += 2 + len;
        }
    }
    (!out.is_empty()).then_some((Codec::Avc, out, prefix))
}

fn hevc(b: &[u8]) -> Option<Config> {
    // 4:2:0 with 8 or 10 bits: new cameras write 10, and the chip of a TV box knows them
    if b.get(16)? & 3 != 1 || b.get(17)? & 7 > 2 || b.get(18)? & 7 > 2 {
        return None;
    }
    let prefix = usize::from(b.get(21)? & 3) + 1;
    let mut out = Vec::new();
    let mut at = 23;
    for _ in 0..*b.get(22)? {
        // parameter sets; an array of messages (SEI) is of no use here
        let wanted = (32..=34).contains(&(b.get(at)? & 0x3f));
        let count = be16(b, at + 1)?;
        at += 3;
        for _ in 0..count {
            let len = be16(b, at)?;
            let data = b.get(at + 2..at + 2 + len)?;
            if wanted {
                unit(&mut out, data);
            }
            at += 2 + len;
        }
    }
    (!out.is_empty()).then_some((Codec::Hevc, out, prefix))
}

/// Decoders want a start code before every piece, files store its length.
fn start_codes(data: &[u8], prefix: usize) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(data.len() + 64);
    let mut at = 0;
    while at + prefix <= data.len() {
        let len = data[at..at + prefix].iter().fold(0usize, |n, b| n << 8 | usize::from(*b));
        at += prefix;
        unit(&mut out, data.get(at..at.checked_add(len)?)?);
        at += len;
    }
    (!out.is_empty()).then_some(out)
}

impl KeyFrame {
    /// For Kotlin: codec, turns, stored and shown sizes as 16 bits each, the length of the headers, headers, picture.
    pub fn pack(&self) -> Vec<u8> {
        let mut out = Vec::with_capacity(14 + self.config.len() + self.data.len());
        out.extend_from_slice(&[self.codec as u8, self.turns]);
        for n in [self.width, self.height, self.shown.0, self.shown.1] {
            out.extend_from_slice(&(n.min(0xffff) as u16).to_be_bytes());
        }
        out.extend_from_slice(&(self.config.len() as u32).to_be_bytes());
        out.extend_from_slice(&self.config);
        out.extend_from_slice(&self.data);
        out
    }
}

/// A read that failed because the file is not there is told as it is; everything else about the file means "no picture".
pub fn packed(fs: &dyn Fs, path: &str) -> Result<Option<Vec<u8>>> {
    match keyframe(fs, path) {
        Ok(found) => Ok(found.map(|f| f.pack())),
        Err(FsError::Bad(_)) => Ok(None),
        Err(e) => Err(e),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fs::{Entry, File};
    use std::sync::Mutex;

    struct One(Vec<u8>, Mutex<Vec<(u64, usize)>>);

    impl One {
        fn new(data: Vec<u8>) -> One {
            One(data, Default::default())
        }
    }

    impl Fs for One {
        fn check(&self) -> Result<Vec<String>> {
            Ok(vec![])
        }
        fn list(&self, _: &str) -> Result<Vec<Entry>> {
            Ok(vec![])
        }
        fn stat(&self, _: &str) -> Result<Entry> {
            Err(FsError::NotFound)
        }
        fn read(&self, _: Lane, _: &str, offset: u64, len: usize) -> Result<Vec<u8>> {
            self.1.lock().unwrap().push((offset, len));
            let from = (offset.min(self.0.len() as u64)) as usize;
            Ok(self.0[from..from.saturating_add(len).min(self.0.len())].to_vec())
        }
        fn open(&self, _: &str) -> Result<Box<dyn File>> {
            Err(FsError::NotFound)
        }
        fn remove(&self, _: &str) -> Result<()> {
            panic!("reading deletes nothing")
        }
    }

    fn bx(kind: &[u8; 4], parts: &[&[u8]]) -> Vec<u8> {
        let body = parts.concat();
        [&(body.len() as u32 + 8).to_be_bytes()[..], kind, &body].concat()
    }

    fn words(v: &[u32]) -> Vec<u8> {
        v.iter().flat_map(|n| n.to_be_bytes()).collect()
    }

    /// 100 pictures of 25 a second in chunks of 3, whole ones are 1, 11, 21…; picture `i` holds one piece of `50 + i` bytes.
    fn movie(front: bool, turned: bool, profile: u8) -> Vec<u8> {
        film(front, turned, profile, 1, 1)
    }

    /// `transfer`: how the brightness is written, `kind`: which headers the chunks after the third belong to.
    fn film(front: bool, turned: bool, profile: u8, transfer: u8, kind: u32) -> Vec<u8> {
        let samples: Vec<Vec<u8>> = (0..100u32).map(|i| [&(50 + i).to_be_bytes()[..], &vec![i as u8; 50 + i as usize]].concat()).collect();
        let build = |base: u32| {
            let mut chunks = vec![];
            let mut at = base;
            for c in samples.chunks(3) {
                chunks.push(at);
                at += c.iter().map(|s| s.len() as u32).sum::<u32>();
            }
            let sizes: Vec<u32> = samples.iter().map(|s| s.len() as u32).collect();
            let avcc = bx(b"avcC", &[&[1, profile, 0, 51, 0xff, 0xe1, 0, 3, 0x67, 1, 2, 1, 0, 2, 0x68, 9]]);
            let mut entry = vec![0u8; 78];
            entry[24..28].copy_from_slice(&[0x0f, 0, 0x08, 0x70]);
            let entry = bx(b"avc1", &[&entry, &avcc, &bx(b"colr", &[b"nclx", &[0, 9, 0, transfer, 0, 9, 0]])]);
            let whole: Vec<u32> = (0..10).map(|i| i * 10 + 1).collect();
            let table = bx(b"stbl", &[
                &bx(b"stsd", &[&words(&[0, 1]), &entry]),
                &bx(b"stts", &[&words(&[0, 1, 100, 1000])]),
                &bx(b"stss", &[&words(&[0, 10]), &words(&whole)]),
                &bx(b"stsc", &[&words(&[0, 3, 1, 3, 1, 3, 3, kind, 34, 1, kind])]),
                &bx(b"stsz", &[&words(&[0, 0, 100]), &words(&sizes)]),
                &bx(b"stco", &[&words(&[0, chunks.len() as u32]), &words(&chunks)]),
            ]);
            let one = 0x10000u32;
            let m = if turned { [0, one, 0, one.wrapping_neg(), 0, 0, 0, 0, 0x4000_0000] } else { [one, 0, 0, 0, one, 0, 0, 0, 0x4000_0000] };
            let tkhd = bx(b"tkhd", &[&[0; 40], &words(&m), &words(&[3840 << 16, 2160 << 16])]);
            let video = bx(b"mdia", &[
                &bx(b"mdhd", &[&words(&[0, 0, 0, 25_000, 100_000, 0])]),
                &bx(b"hdlr", &[&[0; 8], b"vide", &[0; 12]]),
                &bx(b"minf", &[&table]),
            ]);
            let sound = bx(b"trak", &[&bx(b"mdia", &[&bx(b"hdlr", &[&[0; 8], b"soun", &[0; 12]])])]);
            bx(b"moov", &[&bx(b"mvhd", &[&[0; 100]]), &sound, &bx(b"trak", &[&tkhd, &video])])
        };
        let ftyp = bx(b"ftyp", &[b"qt  ", &[0; 4]]);
        let mdat = bx(b"mdat", &[&samples.concat()]);
        if front {
            let len = build(0).len();
            [ftyp.clone(), build((ftyp.len() + len + 8) as u32), mdat].concat()
        } else {
            // a hole as in a real file, so that the index is far away
            let hole = bx(b"free", &[&vec![0; 300_000]]);
            [ftyp.clone(), mdat, hole, build(ftyp.len() as u32 + 8)].concat()
        }
    }

    #[test]
    fn takes_the_whole_picture_near_a_tenth() {
        for front in [true, false] {
            let fs = One::new(movie(front, true, 100));
            let k = keyframe(&fs, "a.mov").unwrap().unwrap();
            // 4 s long: at 0.4 s, the tenth picture, is the eleventh picture the nearest whole one
            assert_eq!(k.data, [&[0, 0, 0, 1][..], &[10; 60]].concat());
            assert_eq!(k.config, [0, 0, 0, 1, 0x67, 1, 2, 0, 0, 0, 1, 0x68, 9]);
            assert_eq!((k.codec, k.turns, k.width, k.height, k.shown), (Codec::Avc, 1, 3840, 2160, (3840, 2160)));
            let reads = fs.1.lock().unwrap();
            assert!(reads.len() <= 4, "{reads:?}");
            let p = k.pack();
            assert_eq!(p[..14], [1, 1, 0x0f, 0, 0x08, 0x70, 0x0f, 0, 0x08, 0x70, 0, 0, 0, 13]);
            assert_eq!(p.len(), 14 + 13 + 64);
        }
    }

    #[test]
    fn leaves_what_it_cannot_do_to_others() {
        assert_eq!(keyframe(&One::new(movie(true, false, 110)), "a.mov"), Ok(None));
        assert!(keyframe(&One::new(film(true, false, 100, 1, 1)), "a.mov").unwrap().is_some());
        // HDR, and a second clip with headers of its own
        assert_eq!(keyframe(&One::new(film(true, false, 100, 18, 1)), "a.mov"), Ok(None));
        assert_eq!(keyframe(&One::new(film(true, false, 100, 1, 2)), "a.mov"), Ok(None));
        let far = [&bx(b"ftyp", &[b"qt  ", &[0; 4]])[..], &[0, 0, 0, 1], b"free", &(u64::MAX - 20).to_be_bytes(), &[0; 64]].concat();
        assert_eq!(keyframe(&One::new(far), "a.mov"), Ok(None));
        for data in [&b""[..], b"RIFF....AVI LIST", &[0; 100], b"\0\0\0\x08ftyp\0\0\0\0mdat"] {
            assert_eq!(keyframe(&One::new(data.to_vec()), "a.mov"), Ok(None), "{data:?}");
        }
    }

    #[test]
    fn damaged_files_do_no_harm() {
        let good = movie(true, false, 100);
        for cut in (0..good.len()).step_by(37) {
            let _ = keyframe(&One::new(good[..cut].to_vec()), "a.mov");
        }
        let mut seed = 7u32;
        for _ in 0..4000 {
            let mut bad = good.clone();
            for _ in 0..3 {
                seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                let at = (seed >> 8) as usize % 2200.min(bad.len());
                bad[at] = if seed & 1 == 0 { 0xff } else { (seed >> 24) as u8 };
            }
            let _ = keyframe(&One::new(bad), "a.mov");
        }
    }
}
