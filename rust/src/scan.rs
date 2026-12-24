//! The folders of the NAS as the box remembers them, and what an album made of them contains. No network here.
use crate::fs::{self, Entry};
use crate::kinds::{self, Kind};
use crate::names;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::ops::Bound;

/// Size of the text file a Mac writes to an SMB share instead of a symbolic link.
pub const LINK_SIZE: u64 = 1067;

/// A remembered name. Only what can be shown, or helps to show it, is remembered.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Rec {
    #[serde(rename = "n")]
    pub name: String,
    #[serde(rename = "d", default, skip_serializing_if = "is_default")]
    pub dir: bool,
    #[serde(rename = "s", default, skip_serializing_if = "is_default")]
    pub size: u64,
    #[serde(rename = "m", default, skip_serializing_if = "is_default")]
    pub mtime: i64,
    #[serde(rename = "l", default, skip_serializing_if = "Option::is_none")]
    pub link: Option<Box<Link>>,
}

fn is_default<T: Default + PartialEq>(v: &T) -> bool {
    *v == T::default()
}

/// A link made by a Mac.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Link {
    /// None until the file is read; empty when it turned out not to be a link
    #[serde(rename = "t", default, skip_serializing_if = "Option::is_none")]
    pub target: Option<String>,
    #[serde(rename = "f", default, skip_serializing_if = "Option::is_none")]
    pub found: Option<Found>,
}

/// The file a link leads to.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Found {
    #[serde(rename = "p")]
    pub path: String,
    #[serde(rename = "s")]
    pub size: u64,
    #[serde(rename = "m")]
    pub mtime: i64,
    #[serde(rename = "x", default, skip_serializing_if = "Option::is_none")]
    pub proxy: Option<String>,
    #[serde(rename = "t", default, skip_serializing_if = "Option::is_none")]
    pub poster: Option<String>,
}

/// One listed folder.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Dir {
    #[serde(rename = "p")]
    pub path: String,
    /// when it was listed, and its own time then (0 = not known)
    #[serde(rename = "at", default)]
    pub listed: i64,
    #[serde(rename = "m", default)]
    pub mtime: i64,
    #[serde(rename = "r", default)]
    pub recs: Vec<Rec>,
}

impl Dir {
    pub fn dirs(&self) -> impl Iterator<Item = &Rec> {
        self.recs.iter().filter(|r| r.dir)
    }

    /// A name as SMB compares them. Most names are ASCII, so the slow way is taken only for the others.
    pub fn find(&self, name: &str) -> Option<&Rec> {
        self.recs.iter().find(|r| r.name.eq_ignore_ascii_case(name)).or_else(|| {
            let key = (!name.is_ascii()).then(|| kinds::key(name))?;
            self.recs.iter().find(|r| !r.name.is_ascii() && kinds::key(&r.name) == key)
        })
    }
}

/// An item of an album in the shape Kotlin reads.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Item {
    pub p: String,
    pub n: String,
    /// "p" or "v"
    pub k: String,
    pub s: u64,
    pub m: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub x: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub t: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub v: Vec<String>,
    /// other files of the same album that are the same picture and are not shown
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub c: Vec<String>,
}

impl Item {
    pub fn video(&self) -> bool {
        self.k == "v"
    }
}

#[derive(Default)]
pub struct Album {
    pub items: Vec<Item>,
    /// what would be among them, had the user not hidden it
    pub hidden: Vec<Item>,
    /// false while some folder below was never listed or a link was not read
    pub complete: bool,
}

/// Where a path is relative to a Final Cut library, or to one of the Photos app.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Place {
    Folder,
    /// the library itself or an event in it
    Library,
    /// a library of the Photos app itself
    Photos,
    Originals,
}

pub fn place(path: &str) -> Place {
    let mut place = Place::Folder;
    for name in path.split('/') {
        if place == Place::Folder && kinds::is_bundle(name) {
            place = Place::Library;
        } else if place == Place::Library && kinds::key(name) == kinds::ORIGINALS {
            place = Place::Originals;
        } else if place == Place::Photos {
            place = Place::Originals;
        } else if place == Place::Folder && kinds::is_photos_library(name) {
            place = Place::Photos;
        }
    }
    place
}

/// Inside of a Final Cut library, or one itself. What it needs may lie anywhere; a library of Photos holds its own files.
pub fn in_final_cut(path: &str) -> bool {
    place(path) != Place::Folder && !path.split('/').find(|n| kinds::is_library(n)).is_some_and(kinds::is_photos_library)
}

/// The first three steps of a path, `/Share/section/trip`: what is stored together and searched for moved files.
/// The share and its sections form one unit of their own.
pub fn unit(key: &str) -> &str {
    let mut cuts = key.match_indices('/').map(|(i, _)| i).skip(1);
    let (first, second, third) = (cuts.next(), cuts.next(), cuts.next());
    match (first, second) {
        (Some(_), Some(_)) => &key[..third.unwrap_or(key.len())],
        (first, _) => &key[..first.unwrap_or(key.len())],
    }
}

/// Keeps what matters of a listing. Links already read are carried over from `old`.
pub fn sift(path: &str, entries: Vec<Entry>, old: Option<&Dir>) -> Vec<Rec> {
    let place = place(path);
    // an event keeps its files in one folder; everything beside it is made by Final Cut
    let event = place == Place::Library && entries.iter().any(|e| e.dir && kinds::key(&e.name) == kinds::ORIGINALS);
    let old: HashMap<&str, &Rec> =
        old.iter().flat_map(|d| &d.recs).filter(|r| r.link.is_some()).map(|r| (r.name.as_str(), r)).collect();
    let mut recs: Vec<Rec> = entries
        .into_iter()
        .filter(|e| match (e.dir, place) {
            (true, Place::Library) if event => kinds::key(&e.name) == kinds::ORIGINALS,
            (true, Place::Library) => !kinds::generated_dir(&e.name),
            (true, Place::Photos) => kinds::photos_originals(&e.name),
            (true, _) => !kinds::hidden_dir(&e.name),
            (false, Place::Library | Place::Photos) => false,
            (false, Place::Originals) if kinds::is_live(&e.name) => false,
            // nothing can be shown of an empty file
            (false, _) => e.size > 0 && (kinds::kind(&e.name).is_some() || kinds::is_proxy(&e.name) || kinds::is_poster(&e.name)),
        })
        .map(|e| {
            let link = (!e.dir && e.size == LINK_SIZE && kinds::kind(&e.name).is_some()).then(|| {
                old.get(e.name.as_str()).filter(|r| r.mtime == e.mtime).and_then(|r| r.link.clone()).unwrap_or_default()
            });
            Rec { name: e.name, dir: e.dir, size: if e.dir { 0 } else { e.size }, mtime: e.mtime, link }
        })
        .collect();
    recs.sort_by_cached_key(|r| Natural(kinds::key(&r.name)));
    recs
}

#[derive(PartialEq, Eq)]
pub struct Natural(pub String);

impl Ord for Natural {
    fn cmp(&self, other: &Self) -> std::cmp::Ordering {
        kinds::natural(&self.0, &other.0)
    }
}

impl PartialOrd for Natural {
    fn partial_cmp(&self, other: &Self) -> Option<std::cmp::Ordering> {
        Some(self.cmp(other))
    }
}

/// The text of a link file: `XSym`, the length, a checksum and the target, each on its own line.
pub fn link_target(data: &[u8]) -> Option<String> {
    let rest = data.strip_prefix(b"XSym\n")?;
    let len = std::str::from_utf8(rest.get(..4)?).ok()?.parse::<usize>().ok()?;
    let text = rest.get(5 + 33..)?;
    let target = String::from_utf8_lossy(&text[..len.min(text.len())]).trim_end().to_string();
    target.starts_with('/').then_some(target)
}

/// Listed folders by [kinds::key] of their path.
#[derive(Default)]
pub struct Tree {
    pub dirs: BTreeMap<String, Dir>,
    /// paths of the files the user does not want to see, spelled as in [Item::p]
    pub hidden: HashSet<String>,
}

impl Tree {
    /// The folder and everything below it.
    pub fn below<'a>(&'a self, key: &str) -> impl Iterator<Item = (&'a String, &'a Dir)> {
        // '0' comes right after '/'
        let (from, to) = (format!("{key}/"), format!("{key}0"));
        self.dirs.get_key_value(key).into_iter().chain(self.dirs.range((Bound::Included(from), Bound::Excluded(to))))
    }

    /// The folders stored together, see [unit].
    pub fn of_unit<'a>(&'a self, unit_key: &'a str) -> impl Iterator<Item = (&'a String, &'a Dir)> {
        self.below(unit_key).filter(move |(k, _)| unit(k) == unit_key)
    }

    pub fn remove(&mut self, key: &str) -> bool {
        let gone: Vec<String> = self.below(key).map(|(k, _)| k.clone()).collect();
        gone.iter().for_each(|k| drop(self.dirs.remove(k)));
        !gone.is_empty()
    }

    /// Stores a listing and forgets folders that are gone. Returns whether anything changed.
    pub fn put(&mut self, path: &str, entries: Vec<Entry>, now: i64, mtime: i64) -> bool {
        let key = kinds::key(path);
        let recs = sift(path, entries, self.dirs.get(&key));
        let gone: Vec<String> = self.dirs.get(&key).map_or_else(Vec::new, |old| {
            let kept: HashSet<&str> = recs.iter().filter(|r| r.dir).map(|r| r.name.as_str()).collect();
            old.dirs().filter(|r| !kept.contains(r.name.as_str())).map(|r| fs::join(&key, &kinds::key(&r.name))).collect()
        });
        for k in &gone {
            self.remove(k);
        }
        let same = self.dirs.get(&key).is_some_and(|d| d.recs == recs);
        self.dirs.insert(key, Dir { path: path.to_string(), listed: now, mtime, recs });
        !same
    }

    /// A folder that cannot be opened. What was known about it stays, unless it is gone. One that never opened is kept
    /// as an empty one, never listed: otherwise the trip around it would be counted for ever. The next refresh tries it
    /// again. Returns whether anything changed.
    pub fn refuse(&mut self, path: &str, gone: bool) -> bool {
        let key = kinds::key(path);
        match self.dirs.get(&key) {
            Some(d) if !gone || (d.listed == 0 && d.recs.is_empty()) => return false,
            _ => {}
        }
        let removed = self.remove(&key);
        let there = self.dirs.get(fs::parent(&key)).and_then(|d| d.find(fs::name(path))).is_some_and(|r| r.dir);
        if there {
            self.dirs.insert(key, Dir { path: path.to_string(), listed: 0, mtime: 0, recs: Vec::new() });
        }
        removed || there
    }

    /// Whether everything below a folder was listed and every link in it was read.
    pub fn complete(&self, key: &str) -> bool {
        self.dirs.contains_key(key)
            && self.below(key).all(|(k, d)| {
                d.recs.iter().all(|r| {
                    if r.dir { self.dirs.contains_key(&fs::join(k, &kinds::key(&r.name))) } else { r.link.as_ref().is_none_or(|l| l.target.is_some()) }
                })
            })
    }

    /// The files of a folder itself, in order. A DVD folder is one with its films.
    fn own(&self, dir: &Dir, out: &mut Vec<(Item, bool)>) {
        let mut side: HashMap<String, (Option<&Rec>, Option<&Rec>)> = HashMap::new();
        for r in dir.recs.iter().filter(|r| !r.dir) {
            let slot = match (kinds::is_proxy(&r.name), kinds::is_poster(&r.name)) {
                (false, false) => continue,
                (proxy, _) => (side.entry(kinds::key(kinds::split_ext(&r.name).0)).or_default(), proxy),
            };
            if slot.1 { slot.0 .0 = Some(r) } else { slot.0 .1 = Some(r) }
        }
        let mut dvd: BTreeMap<u8, Vec<(u8, &Rec)>> = BTreeMap::new();
        for r in dir.recs.iter().filter(|r| !r.dir) {
            let Some(kind) = kinds::kind(&r.name) else { continue };
            if let Some((title, part)) = kinds::vob(&r.name) {
                dvd.entry(title).or_default().push((part, r));
                continue;
            }
            let video = kind == Kind::Video;
            let mut item = Item {
                p: fs::join(&dir.path, &r.name),
                n: names::display(&r.name),
                k: if video { "v" } else { "p" }.into(),
                s: r.size,
                m: r.mtime,
                ..Item::default()
            };
            let mut link = false;
            match r.link.as_deref() {
                Some(Link { target: None, .. }) => continue,
                Some(Link { target: Some(t), found }) if !t.is_empty() => {
                    let Some(f) = found else { continue };
                    link = true;
                    (item.p, item.s, item.m) = (f.path.clone(), f.size, f.mtime);
                    if video {
                        (item.x, item.t) = (f.proxy.clone(), f.poster.clone());
                    }
                }
                _ => {}
            }
            if video && !side.is_empty() {
                if let Some((x, t)) = side.get(&kinds::key(kinds::split_ext(&r.name).0)) {
                    let path = |r: &Rec| fs::join(&dir.path, &r.name);
                    item.x = item.x.or_else(|| x.map(path));
                    item.t = item.t.or_else(|| t.map(path));
                }
            }
            out.push((item, link));
        }
        let several = dvd.len() > 1;
        let name = dir.path.rsplit('/').find(|n| !is_dvd_dir(n)).map(names::title).unwrap_or_default();
        for (i, mut parts) in dvd.into_values().enumerate() {
            parts.sort_by_key(|p| p.0);
            let paths: Vec<String> = parts.iter().map(|(_, r)| fs::join(&dir.path, &r.name)).collect();
            out.push((
                Item {
                    p: paths[0].clone(),
                    n: if several { format!("{name} {}", i + 1) } else { name.clone() },
                    k: "v".into(),
                    s: parts.iter().map(|(_, r)| r.size).sum(),
                    m: parts[0].1.mtime,
                    v: paths,
                    ..Item::default()
                },
                false,
            ));
        }
    }

    fn collect(&self, key: &str, depth: usize, out: &mut Vec<(Item, bool)>, complete: &mut bool) {
        let Some(dir) = self.dirs.get(key).filter(|_| depth < 64) else {
            *complete = false;
            return;
        };
        self.own(dir, out);
        for r in dir.dirs() {
            self.collect(&fs::join(key, &kinds::key(&r.name)), depth + 1, out, complete);
        }
    }

    /// Everything below a folder, each file once: the same name and size is the same file, a real one wins over a link.
    pub fn album(&self, key: &str) -> Album {
        let (mut all, mut complete) = (Vec::new(), true);
        self.collect(key, 0, &mut all, &mut complete);
        self.finish(key, all, complete)
    }

    /// Items directly in a folder; for a library (or a part of it) all of them.
    pub fn direct(&self, key: &str) -> Album {
        let Some(dir) = self.dirs.get(key) else { return Album::default() };
        if place(key) != Place::Folder || is_dvd_dir(fs::name(key)) {
            return self.album(key);
        }
        let mut all = Vec::new();
        self.own(dir, &mut all);
        for r in dir.dirs().filter(|r| is_dvd_dir(&r.name)) {
            self.collect(&fs::join(key, &kinds::key(&r.name)), 1, &mut all, &mut true);
        }
        self.finish(key, all, true)
    }

    fn finish(&self, key: &str, all: Vec<(Item, bool)>, complete: bool) -> Album {
        let same = |i: &Item| (kinds::key(&i.n), i.s);
        let mut names: HashSet<(String, u64)> = HashSet::with_capacity(all.len());
        let mut paths: HashSet<String> = HashSet::new();
        let any_link = all.iter().any(|(_, link)| *link);
        let mut keep: Vec<bool> = all.iter().map(|(i, link)| !link && names.insert(same(i))).collect();
        if any_link {
            paths.extend(all.iter().zip(&keep).filter(|(_, k)| **k).map(|((i, _), _)| i.p.clone()));
            for ((i, link), k) in all.iter().zip(&mut keep) {
                *k = *k || (*link && !paths.contains(&i.p) && names.insert(same(i)) && paths.insert(i.p.clone()));
            }
        }
        let mut copies: HashMap<(String, u64), Vec<String>> = HashMap::new();
        for ((i, _), _) in all.iter().zip(&keep).filter(|(_, k)| !**k) {
            copies.entry(same(i)).or_default().push(i.p.clone());
        }
        let mut keep = keep.into_iter();
        let mut items: Vec<Item> = all.into_iter().filter(|_| keep.next().unwrap_or(false)).map(|(i, _)| i).collect();
        if !copies.is_empty() {
            for i in &mut items {
                i.c = copies.remove(&same(i)).unwrap_or_default();
                i.c.retain(|p| *p != i.p);
            }
        }
        self.pair_lost_proxies(key, &mut items);
        // last, so that a second copy of a hidden file does not come up in its place
        let hidden = if self.hidden.is_empty() { Vec::new() } else { items.extract_if(.., |i| self.hidden.contains(&i.p)).collect() };
        Album { items, hidden, complete }
    }

    /// Light copies left in another folder of the trip when the videos were moved. Cameras start their numbers anew,
    /// so the time of the file has to be the same too.
    fn pair_lost_proxies(&self, key: &str, items: &mut [Item]) {
        if !items.iter().any(|i| i.video() && i.x.is_none()) {
            return;
        }
        let from = if unit(key).len() < key.len() { unit(key) } else { key };
        let mut lost: HashMap<(String, i64), Option<String>> = HashMap::new();
        for (_, d) in self.below(from) {
            for r in d.recs.iter().filter(|r| kinds::is_proxy(&r.name)) {
                lost.entry((kinds::key(kinds::split_ext(&r.name).0), r.mtime))
                    .and_modify(|p| *p = None)
                    .or_insert_with(|| Some(fs::join(&d.path, &r.name)));
            }
        }
        if lost.is_empty() {
            return;
        }
        for i in items.iter_mut().filter(|i| i.video() && i.x.is_none()) {
            let stem = kinds::key(kinds::split_ext(&i.n).0);
            i.x = (-2..=2).find_map(|d| lost.get(&(stem.clone(), i.m.saturating_add(d))).cloned().flatten());
        }
    }

    /// Files of a unit by name, for links whose target was moved; None when files of one name differ in size.
    pub fn by_name(&self, unit_key: &str) -> HashMap<String, Option<Found>> {
        let mut map: HashMap<String, Option<Found>> = HashMap::new();
        for (_, d) in self.below(unit_key) {
            for r in d.recs.iter().filter(|r| !r.dir && !is_link(r) && kinds::kind(&r.name).is_some()) {
                map.entry(kinds::key(&r.name))
                    .and_modify(|f| {
                        if f.as_ref().is_some_and(|f| f.size != r.size) {
                            *f = None;
                        }
                    })
                    .or_insert_with(|| Some(found(d, r)));
            }
        }
        map
    }
}

/// `VIDEO_TS` is not a folder for people, its parent is the film.
pub fn is_dvd_dir(name: &str) -> bool {
    name.eq_ignore_ascii_case("VIDEO_TS")
}

pub fn is_link(r: &Rec) -> bool {
    r.link.as_ref().is_some_and(|l| l.target.as_ref().is_none_or(|t| !t.is_empty()))
}

/// A file with the light copy and the small picture that lie next to it.
pub fn found(d: &Dir, r: &Rec) -> Found {
    let stem = kinds::key(kinds::split_ext(&r.name).0);
    let beside = |what: fn(&str) -> bool| {
        d.recs
            .iter()
            .find(|o| !o.dir && what(&o.name) && kinds::key(kinds::split_ext(&o.name).0) == stem)
            .map(|o| fs::join(&d.path, &o.name))
    };
    let video = kinds::kind(&r.name) == Some(Kind::Video);
    Found {
        path: fs::join(&d.path, &r.name),
        size: r.size,
        mtime: r.mtime,
        proxy: video.then(|| beside(kinds::is_proxy)).flatten(),
        poster: video.then(|| beside(kinds::is_poster)).flatten(),
    }
}

/// Up to `max` items spread evenly over an album, photos first: the frames of a film.
pub fn frames(items: &[Item], max: usize) -> Vec<Item> {
    pick(&items.iter().collect::<Vec<_>>(), max)
}

/// What the frames of an album lack to have `max` photos and `max` videos: for looking at only one of the two.
pub fn more_frames(items: &[Item], frames: &[Item], max: usize) -> Vec<Item> {
    let (videos, photos): (Vec<&Item>, Vec<&Item>) = items.iter().partition(|i| i.video());
    if videos.is_empty() || photos.is_empty() {
        return Vec::new();
    }
    [photos, videos]
        .iter()
        .flat_map(|all| {
            let have = frames.iter().filter(|f| f.video() == all[0].video()).count();
            let others: Vec<&Item> = all.iter().filter(|i| frames.iter().all(|f| f.p != i.p)).copied().collect();
            pick(&others, max.saturating_sub(have))
        })
        .collect()
}

fn pick(items: &[&Item], max: usize) -> Vec<Item> {
    const MB: u64 = 1 << 20;
    let photo = |i: &Item, exts: &[&str], size: u64| !i.video() && i.s > size && kinds::has_ext(&i.n, exts);
    // screenshots, covers and downloaded pictures lie in such folders
    let extra = |i: &Item| {
        let k = kinds::key(fs::parent(&i.p));
        let n = kinds::key(&i.n);
        k.rsplit('/').take(2).any(|d| ["asset", "insta", "музык", "music", "коллаж"].iter().any(|w| d.contains(w)))
            || ["screenshot", "снимок экрана", "collage"].iter().any(|w| n.contains(w))
    };
    let tiers: [&dyn Fn(&Item) -> bool; 7] = [
        &|i| photo(i, &["jpg", "jpeg"], MB) && !extra(i),
        &|i| photo(i, &["heic", "cr2"], MB) && !extra(i),
        &|i| photo(i, &["jpg", "jpeg", "png", "webp"], 100_000) && !extra(i),
        &|i| i.video() && (i.x.is_some() || i.t.is_some()),
        &|i| i.video() && i.s < 150 * MB,
        &|i| !i.video(),
        &|_| true,
    ];
    let mut chosen: Vec<usize> = Vec::new();
    for tier in tiers {
        if chosen.len() >= max {
            break;
        }
        let fit: Vec<usize> = (0..items.len()).filter(|i| tier(items[*i]) && !chosen.contains(i)).collect();
        let want = (max - chosen.len()).min(fit.len());
        chosen.extend((0..want).map(|n| fit[(2 * n + 1) * fit.len() / (2 * want)]));
    }
    chosen.into_iter().map(|i| items[i].clone()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn f(name: &str, size: u64) -> Entry {
        Entry { name: name.into(), dir: false, size, mtime: 1000 }
    }
    fn d(name: &str) -> Entry {
        Entry { name: name.into(), dir: true, size: 0, mtime: 1000 }
    }
    fn names(a: &[Item]) -> Vec<&str> {
        a.iter().map(|i| i.n.as_str()).collect()
    }

    #[test]
    fn units() {
        for (k, u) in [("/m", "/m"), ("/m/s", "/m"), ("/m/s/t", "/m/s/t"), ("/m/s/t/a/b", "/m/s/t"), ("", ""), ("m", "m")] {
            assert_eq!(unit(k), u, "{k}");
        }
    }

    #[test]
    fn places() {
        assert_eq!(place("/m/a.fcpbundle"), Place::Library);
        assert_eq!(place("/m/a.fcpbundle/ev/Original Media"), Place::Originals);
        assert_eq!(place("/m/Original Media/x"), Place::Folder);
        assert_eq!(place("/m/Photos Library.photoslibrary"), Place::Photos);
        assert_eq!(place("/m/Photos Library.photoslibrary/originals/A"), Place::Originals);
    }

    #[test]
    fn reads_links() {
        let mut t = format!("XSym\n0008\n{}\n/Volumes/x", "0".repeat(32)).into_bytes();
        t.resize(1067, b' ');
        assert_eq!(link_target(&t).as_deref(), Some("/Volumes"));
        t[5..9].copy_from_slice(b"9999");
        assert_eq!(link_target(&t).as_deref(), Some("/Volumes/x"));
        for bad in [&b""[..], b"XSym\n", b"XSym\n00", b"XSym\nabcd\n", b"JFIF", &[0xff; 1067], &t[..40]] {
            assert_eq!(link_target(bad), None);
        }
    }

    #[test]
    fn library_shows_originals_only() {
        let mut t = Tree::default();
        t.put("/m/p/P.photoslibrary", vec![d("originals"), d("resources"), d("database"), f("a.jpg", 5)], 0, 0);
        t.put("/m/p/P.photoslibrary/originals", vec![d("A")], 0, 0);
        let live = "1B2C3D4E-0000-4111-8222-ABCDEF012345";
        t.put("/m/p/P.photoslibrary/originals/A", vec![f(&format!("{live}.heic"), 7), f(&format!("{live}_3.mov"), 9)], 0, 0);
        assert!(t.complete("/m/p/p.photoslibrary"));
        assert_eq!(t.album("/m/p/p.photoslibrary").items.iter().map(|i| i.s).collect::<Vec<_>>(), [7]);
        t.put("/m/s/L.fcpbundle", vec![d("ev"), d("__Temp"), d("Motion Templates.localized"), d(".lock"), f("a.jpg", 5)], 0, 0);
        assert_eq!(t.dirs["/m/s/l.fcpbundle"].recs.len(), 1);
        t.put("/m/s/L.fcpbundle/ev", vec![d("Original Media"), d("Transcoded Media"), d("Project 1")], 0, 0);
        assert!(!t.complete("/m/s/l.fcpbundle"));
        t.put("/m/s/L.fcpbundle/ev/Original Media", vec![f("b.mov", 7), f("b.lrf", 3)], 0, 0);
        assert!(t.complete("/m/s/l.fcpbundle"));
        let a = t.direct("/m/s/l.fcpbundle").items;
        assert_eq!(names(&a), ["b.mov"]);
        assert_eq!(a[0].x.as_deref(), Some("/m/s/L.fcpbundle/ev/Original Media/b.lrf"));
    }

    #[test]
    fn dvd_is_one_video() {
        let mut t = Tree::default();
        t.put("/m/s/Праздник", vec![d("VIDEO_TS")], 0, 0);
        let parts = vec![f("VTS_01_2.VOB", 2), f("VTS_01_1.VOB", 1), f("VTS_01_0.VOB", 9), f("VIDEO_TS.IFO", 9), f("VIDEO_TS.VOB", 9)];
        t.put("/m/s/Праздник/VIDEO_TS", parts.clone(), 0, 0);
        let a = t.direct("/m/s/праздник").items;
        assert_eq!((names(&a), a[0].s, a[0].v.len()), (vec!["Праздник"], 3, 2));
        assert!(a[0].v[0].ends_with("VTS_01_1.VOB") && a[0].p == a[0].v[0]);
        t.put("/m/s/Праздник/VIDEO_TS", [parts, vec![f("VTS_02_1.VOB", 5)]].concat(), 0, 0);
        assert_eq!(names(&t.album("/m/s/праздник").items), ["Праздник 1", "Праздник 2"]);
    }

    #[test]
    fn same_file_once_and_real_wins() {
        let mut t = Tree::default();
        t.put("/m/s/T", vec![d("a.fcpbundle"), d("Raw"), f("x10.jpg", 4), f("x2.jpg", 4)], 0, 0);
        t.put("/m/s/T/a.fcpbundle", vec![d("e")], 0, 0);
        t.put("/m/s/T/a.fcpbundle/e", vec![d("Original Media")], 0, 0);
        t.put("/m/s/T/a.fcpbundle/e/Original Media", vec![f("V1-2.MP4", LINK_SIZE), f("gone.mp4", LINK_SIZE), f("X2.JPG", 4)], 0, 0);
        t.put("/m/s/T/Raw", vec![f("v1.mp4", 50), f("v1.THM", 1)], 0, 0);
        assert!(!t.complete("/m/s/t"));
        let found = t.by_name("/m/s/t")["v1.mp4"].clone();
        assert!(found.as_ref().is_some_and(|f| f.poster.is_some()));
        for r in &mut t.dirs.get_mut("/m/s/t/a.fcpbundle/e/original media").unwrap().recs {
            if let Some(l) = &mut r.link {
                l.target = Some("/Volumes/x".into());
                l.found = if r.name.starts_with('V') { found.clone() } else { None };
            }
        }
        assert!(t.complete("/m/s/t"));
        assert_eq!(names(&t.album("/m/s/t").items), ["x2.jpg", "x10.jpg", "v1.mp4"]);
        let lib = t.album("/m/s/t/a.fcpbundle").items;
        assert_eq!(names(&lib), ["V1-2.MP4", "X2.JPG"]);
        assert_eq!((lib[0].p.as_str(), lib[0].s), ("/m/s/T/Raw/v1.mp4", 50));
    }

    #[test]
    fn links_are_read_once() {
        let mut t = Tree::default();
        t.put("/m/s/T", vec![f("a.mp4", LINK_SIZE)], 0, 0);
        t.dirs.get_mut("/m/s/t").unwrap().recs[0].link = Some(Box::new(Link { target: Some("/x".into()), found: None }));
        assert!(!t.put("/m/s/T", vec![f("a.mp4", LINK_SIZE)], 1, 0));
        let mut changed = f("a.mp4", LINK_SIZE);
        changed.mtime += 1;
        assert!(t.put("/m/s/T", vec![changed], 1, 0));
        assert_eq!(t.dirs["/m/s/t"].recs[0].link, Some(Box::default()));
    }

    #[test]
    fn vanished_folders_are_forgotten() {
        let mut t = Tree::default();
        t.put("/m/s", vec![d("a"), d("a b")], 0, 0);
        t.put("/m/s/a", vec![d("c")], 0, 0);
        t.put("/m/s/a/c", vec![], 0, 0);
        t.put("/m/s/a b", vec![], 0, 0);
        assert!(t.put("/m/s", vec![d("a b")], 0, 0));
        assert_eq!(t.dirs.keys().collect::<Vec<_>>(), ["/m/s", "/m/s/a b"]);
    }

    #[test]
    fn proxies_find_moved_videos() {
        let mut t = Tree::default();
        t.put("/m/s/T", vec![d("Raw"), d("Video")], 0, 0);
        t.put("/m/s/T/Raw", vec![f("D_1.LRF", 5), f("D_2.LRF", 5)], 0, 0);
        let mut other = f("D_2.MP4", 90);
        other.mtime = 9_000_000;
        t.put("/m/s/T/Video", vec![f("D_1.MP4", 90), other], 0, 0);
        for a in [t.album("/m/s/t").items, t.album("/m/s/t/video").items] {
            assert_eq!(a.iter().map(|i| i.x.as_deref()).collect::<Vec<_>>(), [Some("/m/s/T/Raw/D_1.LRF"), None]);
        }
    }

    #[test]
    fn picks_frames() {
        let item = |n: &str, k: &str, s| Item { p: format!("/m/{n}"), n: n.into(), k: k.into(), s, ..Item::default() };
        let mut v: Vec<Item> = (0..70).map(|i| item(&format!("{i}.jpg"), "p", 3 << 20)).collect();
        v.insert(0, item("Screenshot_1.png", "p", 3 << 20));
        let f = frames(&v, 7);
        assert_eq!(names(&f), ["5.jpg", "15.jpg", "25.jpg", "35.jpg", "45.jpg", "55.jpg", "65.jpg"]);
        let few = frames(&[item("a.mp4", "v", 1 << 40), item("b.jpg", "p", 2 << 20)], 7);
        assert_eq!(names(&few), ["b.jpg", "a.mp4"]);
        assert!(frames(&[], 7).is_empty());
    }
}
