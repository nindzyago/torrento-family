//! The library over invented trees, and over a real archive when its inventory is at hand:
//! `FAMILY_INVENTORY=all.jsonl.gz FAMILY_LINKS=links.json.gz FAMILY_EXPECT=expect.json cargo test --test inventory -- --nocapture`.
//! Nothing about a real archive may be written here; what is expected of it stays in the file FAMILY_EXPECT.
use familycore::fs::{Entry, File, Fs, FsError, Lane, Result};
use familycore::library::Library;
use serde_json::Value;
use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering::SeqCst};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// A NAS in memory.
#[derive(Default)]
struct Mem {
    dirs: Mutex<BTreeMap<String, Vec<Entry>>>,
    links: Mutex<HashMap<String, String>>,
    /// folder -> error it answers with
    broken: Mutex<HashMap<String, FsError>>,
    /// stops answering after so many requests
    alive: AtomicUsize,
    lists: AtomicUsize,
    reads: AtomicUsize,
    slow: AtomicBool,
    log: Mutex<Vec<String>>,
}

const TIME: i64 = 1_700_000_000;

impl Mem {
    fn new(files: &[(&str, u64)]) -> Arc<Mem> {
        let m = Mem { alive: AtomicUsize::new(usize::MAX), ..Mem::default() };
        files.iter().for_each(|(p, s)| m.add(p, *s));
        Arc::new(m)
    }

    fn add(&self, path: &str, size: u64) {
        let mut dirs = self.dirs.lock().unwrap();
        let (mut p, mut dir) = (path, false);
        while let Some(i) = p.rfind('/') {
            let list = dirs.entry(p[..i].to_string()).or_default();
            if !list.iter().any(|e| e.name == p[i + 1..]) {
                list.push(Entry { name: p[i + 1..].into(), dir, size: if dir { 0 } else { size }, mtime: TIME });
            }
            (p, dir) = (&p[..i], true);
        }
    }

    fn link(&self, path: &str, target: &str) {
        self.add(path, 1067);
        self.links.lock().unwrap().insert(path.into(), target.into());
    }

    fn fail(&self, path: &str, e: FsError) {
        self.broken.lock().unwrap().insert(path.into(), e);
    }

    fn request(&self, what: &str, path: &str) -> Result<()> {
        if self.slow.load(SeqCst) {
            std::thread::sleep(Duration::from_millis(20));
        }
        self.log.lock().unwrap().push(format!("{what} {path}"));
        if self.alive.load(SeqCst) == 0 {
            return Err(FsError::Offline("gone".into()));
        }
        self.alive.fetch_sub(1, SeqCst);
        self.broken.lock().unwrap().get(path).map_or(Ok(()), |e| Err(e.clone()))
    }
}

impl Fs for Mem {
    fn check(&self) -> Result<Vec<String>> {
        Ok(vec![])
    }
    fn list(&self, path: &str) -> Result<Vec<Entry>> {
        self.lists.fetch_add(1, SeqCst);
        self.request("list", path)?;
        self.dirs.lock().unwrap().get(path).cloned().ok_or(FsError::NotFound)
    }
    fn stat(&self, path: &str) -> Result<Entry> {
        self.request("stat", path)?;
        let (dir, name) = path.rsplit_once('/').unwrap();
        let dirs = self.dirs.lock().unwrap();
        dirs.get(dir).and_then(|d| d.iter().find(|e| e.name == name)).cloned().ok_or(FsError::NotFound)
    }
    fn read(&self, lane: Lane, path: &str, offset: u64, len: usize) -> Result<Vec<u8>> {
        assert_eq!((lane, offset), (Lane::List, 0));
        self.reads.fetch_add(1, SeqCst);
        self.request("read", path)?;
        let links = self.links.lock().unwrap();
        let t = links.get(path).ok_or(FsError::NotFound)?;
        let mut data = format!("XSym\n{:04}\n{}\n{t}", t.len(), "0".repeat(32)).into_bytes();
        data.resize(1067, b' ');
        data.truncate(len);
        Ok(data)
    }
    fn open(&self, _: &str) -> Result<Box<dyn File>> {
        Err(FsError::NotFound)
    }
    fn remove(&self, path: &str) -> Result<()> {
        self.request("remove", path)?;
        let (dir, name) = path.rsplit_once('/').unwrap();
        let mut dirs = self.dirs.lock().unwrap();
        let list = dirs.get_mut(dir).ok_or(FsError::NotFound)?;
        let at = list.iter().position(|e| e.name == name && !e.dir).ok_or(FsError::NotFound)?;
        list.remove(at);
        Ok(())
    }
}

fn library(fs: &Arc<Mem>, dir: Option<&PathBuf>) -> Library {
    Library::new(fs.clone(), "Media", dir.cloned())
}
fn shown(l: &Library) -> Value {
    serde_json::from_str(&l.snapshot_json()).unwrap()
}
fn page(text: Result<Option<String>>) -> Option<Value> {
    text.unwrap().map(|t| serde_json::from_str(&t).unwrap())
}
/// `title photos/videos`
fn short(list: &Value) -> Vec<String> {
    list.as_array().unwrap().iter().map(|n| format!("{} {}/{}", n["n"].as_str().unwrap(), n["ph"], n["vi"])).collect()
}
fn names(list: &Value) -> Vec<&str> {
    list.as_array().unwrap().iter().map(|n| n["n"].as_str().unwrap()).collect()
}
fn temp(name: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("tf-library-{}-{name}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    d
}
fn files(dir: &Path) -> Vec<PathBuf> {
    let mut v: Vec<PathBuf> = std::fs::read_dir(dir.join("library")).unwrap().map(|f| f.unwrap().path()).collect();
    v.sort();
    v
}
const QUIET: &dyn Fn(u32, u32) = &|_, _| {};
const MB: u64 = 1 << 20;

fn small() -> Arc<Mem> {
    let m = Mem::new(&[
        ("/Media/Поездки/Озеро 2024/IMG_20240502_1.jpg", 3 * MB),
        ("/Media/Поездки/Озеро 2024/IMG_20240503_1.jpg", 3 * MB),
        ("/Media/Поездки/Озеро 2024/Raw/D_10.MP4", 900 * MB),
        ("/Media/Поездки/Озеро 2024/Raw/D_10.LRF", 9 * MB),
        ("/Media/Поездки/Озеро 2024/Raw/D_2.MP4", 800 * MB),
        ("/Media/Поездки/Озеро 2024/Raw/Thumbs.db", 5),
        ("/Media/Поездки/Озеро 2024/@eaDir/a.jpg", 5),
        ("/Media/Поездки/Озеро 2024.fcpbundle/День 1/Original Media/IMG_20240502_1.jpg", 3 * MB),
        ("/Media/Поездки/Озеро 2024.fcpbundle/День 1/Render Files/x.mov", 5),
        ("/Media/Поездки/Горы/Горы 2023/a.jpg", 2 * MB),
        ("/Media/Поездки/Горы/Горы 2025.fcpbundle/Утро/Original Media/b.mov", 7 * MB),
        ("/Media/Поездки/Пусто 2020/readme.txt", 5),
        ("/Media/Праздники/2014/Новый год 2014/n.jpg", 2 * MB),
        ("/Media/Праздники/ДР/VIDEO_TS/VTS_01_1.VOB", 90 * MB),
        ("/Media/Праздники/ДР/VIDEO_TS/VTS_01_2.VOB", 80 * MB),
        ("/Media/Год/2022/2022-08 Море/m.jpg", 2 * MB),
        ("/Media/Музыка/song.mp3", MB),
        ("/Media/#recycle/z.jpg", 2 * MB),
        ("/home/Phone/05/PXL_20240502_1.mp4", 40 * MB),
    ]);
    m.link("/Media/Поездки/Озеро 2024.fcpbundle/День 1/Original Media/D_10-1.mp4", "/Volumes/Old Disk/Поездки/Озеро 2024/Raw/D_10.mp4");
    m.link("/Media/Поездки/Озеро 2024.fcpbundle/День 1/Original Media/phone.mp4", "/Volumes/home/Phone/05/PXL_20240502_1.mp4");
    // through another link
    m.link("/Media/Поездки/Горы/Горы 2025.fcpbundle/Утро/Original Media/c.mov", "/Volumes/Media/Проекты/Общее/c.mov");
    m.link("/Media/Проекты/Общее/c.mov", "/Volumes/Media/Проекты/Там/C.MOV");
    m.link("/Media/Проекты/Общее/round.mov", "/Volumes/Media/Проекты/Общее/round.mov");
    m.add("/Media/Проекты/Там/c.mov", 6 * MB);
    m.link("/Media/Поездки/Озеро 2024.fcpbundle/День 1/Original Media/lost.mp4", "/Users/somebody/lost.mp4");
    m
}

const FILMS: [&str; 5] = ["Горы 2025 0/2", "Озеро 2024 2/2", "Озеро 2024, монтаж 1/2", "Горы 2023 1/0", "Море 1/0"];

#[test]
fn finds_films_and_folders() {
    let fs = small();
    let l = library(&fs, None);
    assert!(l.search_json("озеро").contains("[]") && l.folder_json("/Media", false).unwrap().is_none());
    let steps = Mutex::new(Vec::new());
    l.refresh(&|d, t| steps.lock().unwrap().push((d, t))).unwrap();
    let s = shown(&l);
    assert_eq!(short(&s["films"]), FILMS);
    assert_eq!(names(&s["sections"]), ["Год", "Поездки", "Праздники", "Проекты"]);
    assert_eq!(s["broken"], 2);
    assert!(s["scanned"].as_i64().unwrap() > TIME);
    let steps = steps.into_inner().unwrap();
    let total = steps.last().unwrap().1;
    assert_eq!((steps[0], steps[1], *steps.last().unwrap()), ((0, 0), (0, total), (total, total)));
    let lake = &s["films"][1];
    assert_eq!((lake["d"].as_str(), lake["y"].as_i64(), lake["kids"].as_bool()), (Some("май 2024"), Some(2024), Some(true)));
    assert_eq!((s["films"][4]["n"].as_str(), s["films"][4]["d"].as_str()), (Some("Море"), Some("август 2022")));
    assert_eq!(s["films"][2]["lib"], true);

    let album = page(l.album_json("/Media/Поездки/Озеро 2024", false)).unwrap();
    assert_eq!(names(&album["items"]), ["IMG_20240502_1.jpg", "IMG_20240503_1.jpg", "D_2.MP4", "D_10.MP4"]);
    assert_eq!(album["items"][3]["x"], "/Media/Поездки/Озеро 2024/Raw/D_10.LRF");
    let cut = page(l.folder_json("/Media/Поездки/Озеро 2024.fcpbundle", false)).unwrap();
    assert_eq!(names(&cut["items"]), ["D_10-1.mp4", "IMG_20240502_1.jpg", "phone.mp4"]);
    assert_eq!(cut["items"][0]["p"], "/Media/Поездки/Озеро 2024/Raw/D_10.MP4");
    assert_eq!(cut["items"][0]["x"], "/Media/Поездки/Озеро 2024/Raw/D_10.LRF");
    assert_eq!(cut["items"][2]["p"], "/home/Phone/05/PXL_20240502_1.mp4");
    let party = page(l.folder_json("/Media/Праздники/ДР/", false)).unwrap();
    assert_eq!((names(&party["items"]), party["kids"].as_array().unwrap().len()), (vec!["ДР"], 0));
    assert_eq!(party["items"][0]["v"].as_array().unwrap().len(), 2);
    let root = page(l.folder_json("/Media", false)).unwrap();
    assert_eq!(names(&root["kids"]), ["Год", "Поездки", "Праздники", "Проекты"]);
    let trips = page(l.folder_json("/Media/Поездки", false)).unwrap();
    assert_eq!(names(&trips["kids"]), ["Горы", "Озеро 2024", "Озеро 2024, монтаж"]);
    let hits = |q: &str| -> Value { serde_json::from_str::<Value>(&l.search_json(q)).unwrap()["hits"].take() };
    assert_eq!(names(&hits("покажи озеро")), ["Озеро 2024", "Озеро 2024, монтаж"]);
    let day = hits("утро");
    assert_eq!((names(&day), day[0]["d"].as_str()), (vec!["Утро"], Some("Горы 2025")));
    assert!(fs.log.lock().unwrap().iter().all(|r| !r.contains("Render Files") && !r.contains("eaDir") && !r.contains("recycle")));
}

#[test]
fn a_folder_with_nothing_to_see_is_not_a_folder_inside() {
    let m = Mem::new(&[
        ("/Media/Поездки/Море/Camera/IMG_1.jpg", 9),
        ("/Media/Поездки/Море/Camera/thumbnails/index.dat", 9),
        ("/Media/Поездки/Море/Raw/2023/a.txt", 9),
        ("/Media/Поездки/Мини/IMG_3.jpg", 9),
        ("/Media/Поездки/Море/Raw/2023/b/IMG_2.jpg", 9),
    ]);
    // as long as a link, but it leads nowhere: shown as a picture
    m.link("/Media/Поездки/Мини/ещё/IMG_4.jpg", "beside.jpg");
    let l = library(&m, None);
    l.refresh(&|_, _| {}).unwrap();
    let kids = |p: &str| page(l.folder_json(p, false)).unwrap()["node"]["kids"].as_bool().unwrap_or(false);
    assert!(!kids("/Media/Поездки/Море/Camera"), "only a folder without pictures");
    assert!(kids("/Media/Поездки/Море"));
    assert!(kids("/Media/Поездки/Мини"));
    assert!(kids("/Media/Поездки/Море/Raw"), "the pictures are two folders deeper");
    let root = page(l.folder_json("/Media", false)).unwrap();
    assert_eq!((root["node"]["ph"].as_i64(), names(&root["kids"])), (Some(-1), vec!["Поездки"]));
}

#[test]
fn an_album_has_enough_pictures_of_either_kind() {
    let photos: Vec<String> = (0..20).map(|i| format!("/Media/Поездки/Море/P_{i}.jpg")).collect();
    let videos: Vec<String> = (0..20).map(|i| format!("/Media/Поездки/Море/V_{i}.mp4")).collect();
    let mut all: Vec<(&str, u64)> = photos.iter().chain(&videos).map(|p| (p.as_str(), 3 << 20)).collect();
    all.push(("/Media/Поездки/Фото/P_1.jpg", 9));
    let l = library(&Mem::new(&all), None);
    l.refresh(QUIET).unwrap();
    let node = |p: &str| page(l.folder_json(p, false)).unwrap()["node"].clone();
    let sea = node("/Media/Поездки/Море");
    let (f, o) = (names(&sea["f"]), names(&sea["o"]));
    let both: Vec<&str> = f.iter().chain(&o).copied().collect();
    let count = |c: char| both.iter().filter(|n| n.starts_with(c)).count();
    assert_eq!((f.len(), count('P'), count('V')), (7, 7, 7), "{both:?}");
    let mut once = both.clone();
    once.sort_unstable();
    once.dedup();
    assert_eq!(once.len(), both.len(), "none of them twice");
    assert!(node("/Media/Поездки/Фото")["o"].is_null(), "one kind needs nothing more");
}

#[test]
fn settings() {
    let fs = small();
    let dir = temp("settings");
    let l = library(&fs, Some(&dir));
    assert_eq!(l.configure("{oops").unwrap_err().code(), "bad");
    l.configure(r#"{"cinema":{"/Media/Поездки":false,"/Media/Праздники":true},"covers":{"/Media/Праздники/ДР":"/nowhere.jpg"}}"#).unwrap();
    l.refresh(QUIET).unwrap();
    assert_eq!(short(&shown(&l)["films"]), ["ДР 0/1", "Море 1/0", "Новый год 2014 1/0"]);
    let cover = "/Media/Поездки/Озеро 2024/Raw/D_2.MP4";
    l.configure(&format!(r#"{{"cinema":{{}},"covers":{{"/Media/Поездки/Озеро 2024":"{cover}"}}}}"#)).unwrap();
    assert_eq!(short(&shown(&l)["films"]), FILMS);
    assert_eq!(shown(&l)["films"][1]["f"][0]["p"], cover);
    // settings are remembered and the network is not needed
    let requests = fs.lists.load(SeqCst);
    let again = library(&fs, Some(&dir));
    assert_eq!(shown(&again), shown(&l));
    again.configure("{}").unwrap();
    assert_eq!(short(&shown(&again)["films"]), FILMS);
    assert_ne!(shown(&again)["films"][1]["f"][0]["p"], cover);
    assert_eq!(fs.lists.load(SeqCst), requests);
    let _ = std::fs::remove_dir_all(dir);
}

#[test]
fn a_source_without_trips() {
    // a stick with folders of pictures
    let fs = Mem::new(&[("/Media/Дача/a.jpg", 1), ("/Media/Коты/b.jpg", 2), ("/Media/c.jpg", 3)]);
    let l = library(&fs, None);
    l.refresh(QUIET).unwrap();
    assert_eq!(short(&shown(&l)["films"]), ["Дача 1/0", "Коты 1/0"]);
    l.configure(&serde_json::json!({ "cinema": { "/Media/Дача": false } }).to_string()).unwrap();
    assert_eq!(short(&shown(&l)["films"]), ["Коты 1/0"]);
    // on again: the others stay as they are
    l.configure(&serde_json::json!({ "cinema": { "/Media/Дача": true } }).to_string()).unwrap();
    assert_eq!(short(&shown(&l)["films"]), ["Дача 1/0", "Коты 1/0"]);
    // the only trips are switched off: other folders do not become films for that
    let fs = Mem::new(&[("/Media/Поездки/Озеро 2024/a.jpg", 1), ("/Media/Поездки/Горы 2023/b.jpg", 2), ("/Media/Разное/c.jpg", 3)]);
    let l = library(&fs, None);
    l.refresh(QUIET).unwrap();
    assert_eq!(short(&shown(&l)["films"]).len(), 2);
    l.configure(&serde_json::json!({ "cinema": { "/Media/Поездки": false } }).to_string()).unwrap();
    assert!(short(&shown(&l)["films"]).is_empty());
    // one folder with nothing but pictures
    let fs = Mem::new(&[("/Media/a.jpg", 1), ("/Media/b.mp4", 2)]);
    let l = library(&fs, None);
    l.refresh(QUIET).unwrap();
    assert_eq!(short(&shown(&l)["films"]), ["Media 1/1"]);
    assert_eq!(names(&page(l.album_json("/Media", true)).unwrap()["items"]), ["a.jpg", "b.mp4"]);
}

#[test]
fn links_to_a_folder_of_a_share_and_to_another_source() {
    let files = [("/Public/Фото/Поездки/Озеро 2024/a.jpg", 1), ("/Public/Фото/Поездки/Озеро 2024/b.jpg", 2)];
    let fs = Mem::new(&files);
    let events = "/Public/Фото/Поездки/Горы 2023.fcpbundle/День/Original Media";
    fs.link(&format!("{events}/one.jpg"), "/Volumes/Public/Фото/Поездки/Озеро 2024/a.jpg");
    fs.link(&format!("{events}/two.jpg"), "/Volumes/Other/Кино/c.jpg");
    let l = Library::new(Arc::new(familycore::under::Under::new(fs.clone(), "Фото 2", "Public/Фото")), "Фото 2", None).inside("Public/Фото".split_once('/').unwrap().1);
    l.refresh(QUIET).unwrap();
    let album = page(l.album_json("/Фото 2/Поездки/Горы 2023.fcpbundle", false)).unwrap();
    assert_eq!(album["items"][0]["p"], "/Фото 2/Поездки/Озеро 2024/a.jpg");
    assert_eq!(l.needed(r#"["a.jpg","b.jpg","C.JPG","one.jpg"]"#).unwrap(), r#"["a.jpg","C.JPG"]"#);
    assert_eq!(remove(&l, &[("/Фото 2/Поездки/Озеро 2024/a.jpg", 1), ("/Фото 2/Поездки/Озеро 2024/b.jpg", 2)]), ["kept", "ok"]);
}

fn hide(l: &Library, paths: &[&str]) {
    l.configure(&serde_json::json!({ "hidden": paths }).to_string()).unwrap();
}

#[test]
fn hidden_files_are_seen_nowhere() {
    let fs = Mem::new(&[
        ("/Media/Поездки/Озеро 2024/a.jpg", 1),
        ("/Media/Поездки/Озеро 2024/b.jpg", 2),
        ("/Media/Поездки/Озеро 2024/Видео/c.mp4", 3),
        // the same picture once more
        ("/Media/Поездки/Озеро 2024/Копия/a.jpg", 1),
        ("/Media/Поездки/Горы 2023/d.jpg", 4),
    ]);
    fs.link("/Media/Поездки/Горы 2023.fcpbundle/День/Original Media/c.mp4", "/Volumes/Media/Поездки/Озеро 2024/Видео/c.mp4");
    let dir = temp("hidden");
    let l = library(&fs, Some(&dir));
    l.refresh(QUIET).unwrap();
    let films = ["Озеро 2024 2/1", "Горы 2023 1/0", "Горы 2023, монтаж 0/1"];
    assert_eq!(short(&shown(&l)["films"]), films);
    let requests = fs.log.lock().unwrap().len();
    let (a, c) = ("/Media/Поездки/Озеро 2024/a.jpg", "/Media/Поездки/Озеро 2024/Видео/c.mp4");
    hide(&l, &[a, c]);
    // the library that only leads to the video has nothing to show any more
    assert_eq!(short(&shown(&l)["films"]), ["Озеро 2024 1/0", "Горы 2023 1/0"]);
    assert_eq!(names(&shown(&l)["films"][0]["f"]), ["b.jpg"]);
    let album = page(l.album_json("/Media/Поездки/Озеро 2024", false)).unwrap();
    assert_eq!((names(&album["items"]), names(&album["hidden"])), (vec!["b.jpg"], vec!["a.jpg", "c.mp4"]));
    let folder = page(l.folder_json("/Media/Поездки/Озеро 2024", false)).unwrap();
    assert_eq!((names(&folder["items"]), names(&folder["hidden"])), (vec!["b.jpg"], vec!["a.jpg"]));
    assert_eq!(album["hidden"][0]["c"], serde_json::json!(["/Media/Поездки/Озеро 2024/Копия/a.jpg"]));
    // the folder of the video is not worth opening, the one with the copy is
    assert_eq!(names(&folder["kids"]), ["Копия"]);
    let inside = page(l.album_json("/Media/Поездки/Озеро 2024/Видео", false)).unwrap();
    assert_eq!((names(&inside["items"]).len(), names(&inside["hidden"])), (0, vec!["c.mp4"]));
    // the next start knows it before anything is asked
    drop(l);
    let l = library(&fs, Some(&dir));
    assert_eq!(short(&shown(&l)["films"]), ["Озеро 2024 1/0", "Горы 2023 1/0"]);
    assert_eq!(names(&page(l.album_json("/Media/Поездки/Озеро 2024", false)).unwrap()["items"]), ["b.jpg"]);
    hide(&l, &[]);
    assert_eq!(short(&shown(&l)["films"]), films);
    assert_eq!(fs.log.lock().unwrap().len(), requests, "hiding asked the NAS for something");
    let _ = std::fs::remove_dir_all(dir);
}

fn remove(l: &Library, files: &[(&str, u64)]) -> Vec<String> {
    let files: Vec<Value> = files.iter().map(|(p, s)| serde_json::json!({ "p": p, "s": s, "m": TIME })).collect();
    serde_json::from_str(&l.remove(&Value::from(files).to_string()).unwrap()).unwrap()
}

#[test]
fn deletes_only_what_it_was_told_to() {
    const T: &str = "/Media/Поездки/Озеро 2024";
    let all = [
        "a.CR2", "a.JPG", "a.xmp", "b.CR2", "b.CR2.xmp", "b.xmp", "bb.xmp", "D_1.MP4", "D_1.LRF", "d_1.thm", "keep.jpg", "notes.txt", "used.mov", "lost.mov",
        "D/VIDEO_TS/VTS_01_1.VOB", "old.jpg", "r.JPG", "r.CR3", "r.xmp", "moved.xmp", "moved.LRF",
    ];
    let paths: Vec<String> = all.iter().map(|n| format!("{T}/{n}")).collect();
    let fs = Mem::new(&paths.iter().map(|p| (p.as_str(), 5)).collect::<Vec<_>>());
    let bundle = format!("{T}/Клип.fcpbundle/День/Original Media");
    fs.add(&format!("{bundle}/own.mov"), 5);
    fs.link(&format!("{bundle}/used.mov"), "/Volumes/Media/Поездки/Озеро 2024/used.mov");
    fs.link(&format!("{bundle}/lost.mov"), "/Volumes/Media/Нет/lost.mov");
    // leads nowhere, but there is a file with this name in another trip
    fs.link(&format!("{bundle}/far.mov"), "/Volumes/Media/Нет/far.mov");
    fs.add("/Media/Поездки/Горы 2023/far.mov", 5);
    let l = library(&fs, None);
    let file = |n: &str| format!("{T}/{n}");
    // before the first walk nobody knows what the libraries need
    assert_eq!(remove(&l, &[(&file("a.CR2"), 5)]), ["early"]);
    l.refresh(QUIET).unwrap();
    fs.log.lock().unwrap().clear();

    let own = format!("{bundle}/own.mov");
    let kept = [
        own.as_str(), &file("used.mov"), &file("lost.mov"), "/Media/Поездки/Горы 2023/far.mov", &file("D/VIDEO_TS/VTS_01_1.VOB"), &file("notes.txt"), &file("a.xmp"), T, "/Media", "/Other/x.jpg",
        "/Mediaother/x.jpg", "/Media/Поездки/../Поездки/Озеро 2024/keep.jpg", "",
    ];
    let answers = remove(&l, &kept.iter().map(|p| (*p, 5)).collect::<Vec<_>>());
    assert!(answers.iter().all(|a| a == "kept"), "{answers:?}");
    assert!(fs.log.lock().unwrap().is_empty(), "the NAS was asked: {:?}", fs.log);

    // another file is there now
    assert_eq!(remove(&l, &[(&file("old.jpg"), 6), (&file("gone.jpg"), 5)]), ["changed", "ok"]);
    // it was not deleted here but moved: its notes stay for it, and so do the notes of a raw file the app cannot show
    assert_eq!(remove(&l, &[(&file("moved.MP4"), 5), (&file("r.JPG"), 5)]), ["ok", "ok"]);
    assert_eq!(remove(&l, &[(&file("a.CR2"), 5), (&file("b.CR2"), 5), (&file("D_1.MP4"), 5)]), ["ok", "ok", "ok"]);
    let mut left: Vec<String> = fs.list(T).unwrap().into_iter().filter(|e| !e.dir).map(|e| e.name).collect();
    left.sort();
    // the notes of a.CR2 belong to a.JPG as well
    assert_eq!(left, ["a.JPG", "a.xmp", "bb.xmp", "keep.jpg", "lost.mov", "moved.LRF", "moved.xmp", "notes.txt", "old.jpg", "r.CR3", "r.xmp", "used.mov"]);
    let album = page(l.album_json(T, false)).unwrap();
    assert!(!names(&album["items"]).contains(&"D_1.MP4"));

    // no right to delete, and a NAS that goes away in the middle
    fs.fail(&file("keep.jpg"), FsError::Denied);
    assert_eq!(remove(&l, &[(&file("keep.jpg"), 5), (&file("old.jpg"), 5)]), ["denied", "ok"]);
    fs.alive.store(1, SeqCst);
    assert_eq!(remove(&l, &[(&file("a.JPG"), 5), ("/Media/Другое/z.jpg", 5)]), ["offline", "offline"]);
    fs.alive.store(usize::MAX, SeqCst);
    assert!(fs.list(T).unwrap().iter().any(|e| e.name == "a.JPG"));

    fs.broken.lock().unwrap().clear();
    // the NAS goes away between two files: the first one does not come back (each takes a look and a deletion)
    fs.alive.store(3, SeqCst);
    assert_eq!(remove(&l, &[(&file("a.JPG"), 5), (&file("keep.jpg"), 5)]), ["ok", "offline"]);
    fs.alive.store(usize::MAX, SeqCst);
    let album = page(l.album_json(T, false)).unwrap();
    assert!(!names(&album["items"]).contains(&"a.JPG"), "{:?}", names(&album["items"]));
}

#[test]
fn deletes_nothing_while_a_library_is_unknown() {
    let fs = Mem::new(&[("/Media/Поездки/Озеро 2024/a.jpg", 1), ("/Media/Поездки/Озеро 2024/b.jpg", 2)]);
    let bundle = "/Media/Поездки/Горы 2023.fcpbundle";
    fs.link(&format!("{bundle}/День/Original Media/a.jpg"), "/Volumes/Media/Поездки/Озеро 2024/a.jpg");
    fs.fail(&format!("{bundle}/День"), FsError::Denied);
    let dir = temp("unknown");
    let l = library(&fs, Some(&dir));
    l.refresh(QUIET).unwrap();
    assert_eq!(remove(&l, &[("/Media/Поездки/Озеро 2024/b.jpg", 2)]), ["early"]);
    fs.broken.lock().unwrap().clear();
    l.refresh(QUIET).unwrap();
    assert_eq!(remove(&l, &[("/Media/Поездки/Озеро 2024/a.jpg", 1)]), ["kept"]);
    drop(l);
    // the list of the library is damaged: known again only after the next walk
    for f in files(&dir).iter().filter(|f| std::fs::read_to_string(f).is_ok_and(|t| t.contains("fcpbundle") && t.contains("Original Media"))) {
        std::fs::write(f, "{").unwrap();
    }
    let l = library(&fs, Some(&dir));
    assert_eq!(remove(&l, &[("/Media/Поездки/Озеро 2024/a.jpg", 1)]), ["early"]);
    l.refresh(QUIET).unwrap();
    assert_eq!(remove(&l, &[("/Media/Поездки/Озеро 2024/a.jpg", 1), ("/Media/Поездки/Озеро 2024/b.jpg", 2)]), ["kept", "ok"]);
    let _ = std::fs::remove_dir_all(dir);
}

#[test]
fn a_library_of_photos_keeps_its_files_and_is_in_nobodys_way() {
    let own = "/Media/Mac/Photos Library.photoslibrary/originals/A/1.heic";
    let closed = "/Media/Mac/Old.photoslibrary";
    let fs = Mem::new(&[(own, 1), ("/Media/Mac/Photos Library.photoslibrary/resources/1.jpg", 1), ("/Media/Поездки/a.jpg", 2)]);
    fs.add(&format!("{closed}/originals/B/2.heic"), 1);
    // macOS may refuse a look into it
    fs.fail(closed, FsError::Denied);
    let l = library(&fs, None);
    l.refresh(QUIET).unwrap();
    assert_eq!(names(&page(l.album_json("/Media/Mac", false)).unwrap()["items"]), ["1.heic"]);
    assert_eq!(remove(&l, &[(own, 1), ("/Media/Поездки/a.jpg", 2)]), ["kept", "ok"]);
    // a source chosen inside of a library
    let l = library(&Mem::new(&[("/Media/A/1.heic", 1)]), None).guarded(true);
    l.refresh(QUIET).unwrap();
    assert_eq!(remove(&l, &[("/Media/A/1.heic", 1)]), ["kept"]);
}

#[test]
fn second_refresh_is_cheap_and_sees_changes() {
    let fs = small();
    let l = library(&fs, None);
    l.refresh(QUIET).unwrap();
    let (lists, reads) = (fs.lists.swap(0, SeqCst), fs.reads.swap(0, SeqCst));
    assert_eq!(reads, 6);
    // nothing in memory knows the time of a folder here except through its parent, all are settled
    l.refresh(QUIET).unwrap();
    assert_eq!(fs.reads.load(SeqCst), 0);
    assert!(fs.lists.load(SeqCst) < lists, "{} of {lists}", fs.lists.load(SeqCst));
    // a new file changes the time of its folder
    fs.add("/Media/Поездки/Горы/Горы 2023/c.jpg", 2 * MB);
    fs.dirs.lock().unwrap().get_mut("/Media/Поездки/Горы").unwrap().iter_mut().for_each(|e| e.mtime += 5);
    // a folder is gone
    fs.dirs.lock().unwrap().get_mut("/Media/Поездки").unwrap().retain(|e| !e.name.ends_with("fcpbundle"));
    l.refresh(QUIET).unwrap();
    assert_eq!(short(&shown(&l)["films"]), ["Горы 2025 0/2", "Озеро 2024 2/2", "Горы 2023 2/0", "Море 1/0"]);
    // the times of the folders survive a restart
    let dir = temp("cheap");
    library(&fs, Some(&dir)).refresh(QUIET).unwrap();
    fs.lists.store(0, SeqCst);
    library(&fs, Some(&dir)).refresh(QUIET).unwrap();
    let one = fs.lists.load(SeqCst);
    library(&fs, Some(&dir)).refresh(QUIET).unwrap();
    assert_eq!(fs.lists.load(SeqCst), one * 2);
    assert!(one < lists);
    let _ = std::fs::remove_dir_all(dir);
    assert_eq!(shown(&l)["broken"], 1);
}

#[test]
fn failures_keep_what_was_known() {
    let fs = small();
    let l = library(&fs, None);
    // from nothing: a folder that refuses is left out, and the rest of the trip is counted
    for e in [FsError::Denied, FsError::NotFound, FsError::Other("?".into())] {
        fs.fail("/Media/Поездки/Озеро 2024/Raw", e);
        l.refresh(QUIET).unwrap();
        assert_eq!(short(&shown(&l)["films"])[1], "Озеро 2024 2/0");
        assert!(short(&shown(&l)["sections"]).iter().all(|s| !s.contains("-1")));
        assert_eq!(page(l.album_json("/Media/Поездки/Озеро 2024", false)).unwrap()["items"].as_array().unwrap().len(), 2);
    }
    // a name nobody listed leaves no trace
    assert_eq!(l.folder_json("/Media/Поездки/Нет", true).unwrap_err(), FsError::NotFound);
    assert!(l.folder_json("/Media/Поездки/Нет", false).unwrap().is_none());
    fs.broken.lock().unwrap().clear();
    l.refresh(QUIET).unwrap();
    let good = shown(&l);
    assert_eq!(short(&good["films"]), FILMS);
    // a refusal or an unknown error of a folder known before changes nothing
    for (path, e) in [
        ("/Media/Поездки/Озеро 2024/Raw", FsError::Other("?".into())),
        ("/Media/Поездки/Горы", FsError::Denied),
        ("/Media/Поездки", FsError::Bad("?".into())),
    ] {
        fs.fail(path, e);
        l.refresh(QUIET).unwrap();
        assert_eq!(short(&shown(&l)["films"]), FILMS, "{path}");
    }
    fs.broken.lock().unwrap().clear();
    // the NAS goes away after any number of requests
    let total = {
        fs.lists.store(0, SeqCst);
        library(&fs, None).refresh(QUIET).unwrap();
        fs.lists.load(SeqCst) + 3
    };
    for n in 0..total {
        fs.alive.store(n, SeqCst);
        let fresh = library(&fs, None);
        assert_eq!(fresh.refresh(QUIET).unwrap_err().code(), "offline", "{n}");
        let _ = l.refresh(QUIET);
        assert_eq!((&shown(&l)["films"], &shown(&l)["broken"]), (&good["films"], &good["broken"]), "{n}");
        // and what was cut short is finished later
        fs.alive.store(usize::MAX, SeqCst);
        fresh.refresh(QUIET).unwrap();
        assert_eq!(shown(&fresh)["films"], good["films"], "{n}");
    }
    fs.fail("/Media", FsError::Auth);
    assert_eq!(l.refresh(QUIET).unwrap_err().code(), "auth");
    assert_eq!(l.folder_json("/Media", true).unwrap_err().code(), "auth");
    assert_eq!(shown(&l)["films"], good["films"]);
}

#[test]
fn damaged_caches() {
    let fs = small();
    let dir = temp("damaged");
    library(&fs, Some(&dir)).refresh(QUIET).unwrap();
    let good = shown(&library(&fs, Some(&dir)));
    let all = files(&dir);
    assert!(all.len() > 8 && all.iter().all(|f| f.extension().is_some_and(|e| e != "tmp")));
    let originals: Vec<Vec<u8>> = all.iter().map(|f| std::fs::read(f).unwrap()).collect();
    let restore = || {
        let _ = std::fs::remove_dir_all(dir.join("library"));
        std::fs::create_dir_all(dir.join("library")).unwrap();
        all.iter().zip(&originals).for_each(|(f, d)| std::fs::write(f, d).unwrap());
    };
    fs.alive.store(0, SeqCst);
    for (i, (file, data)) in all.iter().zip(&originals).enumerate() {
        for cut in [0, 1, data.len() / 3, data.len() / 2, data.len() - 1] {
            for junk in [false, true] {
                restore();
                let mut broken = data[..cut].to_vec();
                if junk {
                    broken.resize(data.len(), 0xFF);
                }
                std::fs::write(file, broken).unwrap();
                let l = library(&fs, Some(&dir));
                // without the network: the films are there, whichever file is damaged
                assert_eq!(l.refresh(QUIET).unwrap_err().code(), "offline");
                // (one that turned out to be empty may be back until it is looked through again)
                let films = || short(&shown(&l)["films"]).into_iter().filter(|f| !f.ends_with("-1/-1")).collect::<Vec<_>>();
                assert_eq!(films(), FILMS, "file {i} cut at {cut}");
                l.configure(r#"{"covers":{"/x":"/y"}}"#).unwrap();
                assert_eq!(films(), FILMS, "file {i} cut at {cut}");
                let _ = (l.search_json("озеро"), l.folder_json("/Media/Поездки", false), l.album_json("/Media/Поездки", false));
            }
        }
    }
    // all of them at once, then the network is back
    restore();
    for (f, d) in all.iter().zip(&originals) {
        std::fs::write(f, &d[..d.len() / 2]).unwrap();
    }
    let l = library(&fs, Some(&dir));
    assert_eq!(shown(&l)["films"].as_array().unwrap().len(), 0);
    fs.alive.store(usize::MAX, SeqCst);
    l.refresh(QUIET).unwrap();
    assert_eq!(shown(&l)["films"], good["films"]);
    assert_eq!(shown(&library(&fs, Some(&dir)))["films"], good["films"]);
    // the cache of another share is not ours
    assert_eq!(shown(&Library::new(fs.clone(), "Other", Some(dir.clone())))["films"].as_array().unwrap().len(), 0);
    let _ = std::fs::remove_dir_all(dir);
}

#[test]
fn cancel_and_priorities() {
    let fs = small();
    let l = library(&fs, None);
    // cancelled from the callback, at every step
    for stop in 0..9 {
        let n = AtomicUsize::new(0);
        let r = l.refresh(&|_, _| {
            if n.fetch_add(1, SeqCst) == stop {
                l.cancel_refresh();
            }
        });
        assert_eq!(r, Err(FsError::Cancelled), "{stop}");
    }
    l.refresh(QUIET).unwrap();
    assert_eq!(short(&shown(&l)["films"]), FILMS);

    // a person is served while the refresh runs, a second refresh returns at once
    fs.slow.store(true, SeqCst);
    let fresh = library(&fs, None);
    fs.log.lock().unwrap().clear();
    std::thread::scope(|s| {
        let refresh = s.spawn(|| fresh.refresh(QUIET));
        std::thread::sleep(Duration::from_millis(50));
        let t = Instant::now();
        fresh.refresh(QUIET).unwrap();
        assert!(t.elapsed() < Duration::from_millis(300));
        let p = page(fresh.album_json("/Media/Год", true)).unwrap();
        assert_eq!(names(&p["items"]), ["m.jpg"]);
        assert!(t.elapsed() < Duration::from_millis(800), "{:?}", t.elapsed());
        assert!(!refresh.is_finished());
        fresh.cancel_refresh();
        assert_eq!(refresh.join().unwrap(), Err(FsError::Cancelled));
        assert!(t.elapsed() < Duration::from_millis(1200));
    });
}

/// The folder may belong to another account as soon as the library is closed.
#[test]
fn a_closed_library_writes_nothing() {
    let fs = small();
    let dir = temp("closed");
    for wait in [0, 30, 120, 300] {
        let l = library(&fs, Some(&dir));
        fs.slow.store(true, SeqCst);
        std::thread::scope(|s| {
            let refresh = s.spawn(|| l.refresh(QUIET));
            let person = s.spawn(|| l.album_json("/Media/Поездки", true));
            std::thread::sleep(Duration::from_millis(wait));
            l.close();
            let _ = std::fs::remove_dir_all(&dir);
            assert_eq!(refresh.join().unwrap(), Err(FsError::Cancelled));
            // a busy machine may sleep for so long that the album was read before the close
            let person = person.join().unwrap();
            assert!(wait > 0 && person.is_ok() || person == Err(FsError::Cancelled), "{wait}: {person:?}");
        });
        assert!(!dir.exists(), "written after the close ({wait})");
        assert_eq!(l.refresh(QUIET), Err(FsError::Cancelled));
    }
    // what was found before the close is kept
    fs.slow.store(false, SeqCst);
    let l = library(&fs, Some(&dir));
    l.album_json("/Media/Год", true).unwrap();
    l.close();
    assert!(page(library(&fs, Some(&dir)).album_json("/Media/Год", false)).is_some());
    let _ = std::fs::remove_dir_all(dir);
}

#[test]
fn both_spellings_of_one_letter() {
    // "Музей Чайковского", й in two parts on the disk, in one part in the link and in what is asked
    let nfd = "/Media/Поездки/Музеи\u{306} 2024";
    let fs = Mem::new(&[(&format!("{nfd}/Чаи\u{306}ка.MOV"), 5 * MB), (&format!("{nfd}/x.jpg"), 2 * MB)]);
    fs.link(&format!("{nfd}/К.fcpbundle/e/Original Media/й.mov"), "/Volumes/Media/Поездки/Музей 2024/чайка.mov");
    let l = library(&fs, None);
    l.refresh(QUIET).unwrap();
    let s = shown(&l);
    assert_eq!((short(&s["films"]), s["broken"].as_i64()), (vec!["Музей 2024 1/1".to_string()], Some(0)));
    assert_eq!(s["films"][0]["p"], nfd);
    let p = page(l.album_json("/Media/Поездки/Музей 2024/К.fcpbundle", false)).unwrap();
    assert_eq!(p["items"][0]["p"], format!("{nfd}/Чаи\u{306}ка.MOV"));
    assert_eq!(p["items"][0]["n"], "й.mov");
    let hits: Value = serde_json::from_str(&l.search_json("музеи\u{306}")).unwrap();
    assert_eq!(hits["hits"][0]["p"], nfd);
}

#[test]
fn a_person_asks_first() {
    let fs = small();
    let l = library(&fs, None);
    let p = page(l.folder_json("/Media/Поездки/Озеро 2024", true)).unwrap();
    assert_eq!((names(&p["items"]).len(), short(&p["kids"])), (2, vec!["Raw -1/-1".to_string()]));
    let a = page(l.album_json("/Media/Поездки/Озеро 2024.fcpbundle", true)).unwrap();
    assert_eq!(names(&a["items"]), ["D_10-1.mp4", "IMG_20240502_1.jpg", "phone.mp4"]);
    assert_eq!(l.folder_json("/Media/Нет", true).unwrap_err().code(), "notfound");
    assert_eq!(l.album_json("/Media/Нет", true).unwrap_err().code(), "notfound");
    assert!(l.album_json("/Media/Нет", false).unwrap().is_none());
    assert!(l.folder_json("", false).unwrap().is_none());
}

#[test]
fn a_person_does_not_wait_for_thousands_of_links() {
    let fs = Mem::new(&[("/Media/Поездки/Море 2024/a.jpg", 2 * MB), ("/Media/Поездки/Море 2024/Raw/x.mov", 9 * MB)]);
    for i in 0..400 {
        fs.link(&format!("/Media/Поездки/Море 2024/Л.fcpbundle/e/Original Media/{i}.mov"), "/Volumes/Media/Поездки/Море 2024/Raw/x.mov");
    }
    let l = library(&fs, None);
    fs.slow.store(true, SeqCst);
    let t = Instant::now();
    let a = page(l.album_json("/Media/Поездки/Море 2024", true)).unwrap();
    assert!(t.elapsed() < Duration::from_secs(5), "{:?}", t.elapsed());
    assert_eq!((names(&a["items"]), a["node"]["ph"].as_i64()), (vec!["a.jpg", "x.mov"], Some(-1)));
    fs.slow.store(false, SeqCst);
    l.refresh(QUIET).unwrap();
    assert_eq!((short(&shown(&l)["films"]), fs.reads.load(SeqCst)), (vec!["Море 2024 1/1".to_string()], 400));
}

#[test]
fn everything_at_once() {
    let fs = small();
    let dir = temp("threads");
    let l = library(&fs, Some(&dir));
    std::thread::scope(|s| {
        s.spawn(|| (0..30).for_each(|_| drop(l.refresh(&|_, _| drop(l.snapshot_json())))));
        s.spawn(|| (0..100).for_each(|i| drop(l.folder_json(["/Media", "/Media/Поездки", "/Media/Поездки/Озеро 2024.fcpbundle"][i % 3], i % 2 == 0))));
        s.spawn(|| (0..100).for_each(|i| drop(l.album_json("/Media/Поездки", i % 2 == 0))));
        s.spawn(|| (0..100).for_each(|_| drop(l.search_json("озеро 2024"))));
        s.spawn(|| (0..40).for_each(|i| l.configure(&format!(r#"{{"cinema":{{"/Media/Праздники":{}}}}}"#, i % 2 == 0)).unwrap()));
        s.spawn(|| (0..20).for_each(|_| l.cancel_refresh()));
    });
    l.configure("{}").unwrap();
    l.refresh(QUIET).unwrap();
    assert_eq!(short(&shown(&l)["films"]), FILMS);
    assert_eq!(short(&shown(&library(&fs, Some(&dir)))["films"]), FILMS);
    let _ = std::fs::remove_dir_all(dir);
}

#[test]
fn library_is_shared_between_threads() {
    fn check<T: Send + Sync>() {}
    check::<Library>();
}

// ---- the real archive ----

fn unzip(path: &str) -> Vec<u8> {
    if path.ends_with(".gz") {
        let out = std::process::Command::new("gzip").args(["-dc", path]).output().expect("gzip");
        assert!(out.status.success(), "gzip failed");
        return out.stdout;
    }
    std::fs::read(path).expect("inventory")
}

fn archive() -> Option<Arc<Mem>> {
    let m = Mem { alive: AtomicUsize::new(usize::MAX), ..Mem::default() };
    let text = String::from_utf8(unzip(&std::env::var("FAMILY_INVENTORY").ok()?)).unwrap();
    let mut dirs: BTreeMap<String, Vec<Entry>> = BTreeMap::new();
    for line in text.lines() {
        let r: Value = serde_json::from_str(line).unwrap();
        let path = r["p"].as_str().unwrap();
        let (up, name) = path.rsplit_once('/').unwrap();
        let dir = r["d"] == 1;
        if dir {
            dirs.entry(path.into()).or_default();
        }
        let e = Entry { name: name.into(), dir, size: r["s"].as_u64().unwrap_or(0), mtime: r["m"].as_i64().unwrap_or(0) };
        dirs.entry(up.into()).or_default().push(e);
    }
    *m.dirs.lock().unwrap() = dirs;
    if let Ok(links) = std::env::var("FAMILY_LINKS") {
        // the list of links is composed, the inventory is as the server spells it
        let key = familycore::kinds::key;
        let rows: Value = serde_json::from_slice(&unzip(&links)).unwrap();
        let real: HashMap<String, String> = {
            let dirs = m.dirs.lock().unwrap();
            dirs.iter().flat_map(|(d, l)| l.iter().filter(|e| e.size == 1067).map(move |e| format!("{d}/{}", e.name))).map(|p| (key(&p), p)).collect()
        };
        let mut map = m.links.lock().unwrap();
        for r in rows.as_array().unwrap() {
            if let Some(p) = real.get(&key(r[1].as_str().unwrap())) {
                map.insert(p.clone(), r[2].as_str().unwrap().into());
            }
        }
    }
    Some(Arc::new(m))
}

#[test]
fn the_real_archive() {
    let Some(fs) = archive() else {
        eprintln!("FAMILY_INVENTORY is not set, skipped");
        return;
    };
    let dir = temp("real");
    let l = library(&fs, Some(&dir));
    let time = Instant::now();
    l.refresh(QUIET).unwrap();
    println!("first refresh {:?}, {} listings, {} links read", time.elapsed(), fs.lists.swap(0, SeqCst), fs.reads.swap(0, SeqCst));
    let time = Instant::now();
    l.refresh(QUIET).unwrap();
    println!("second refresh {:?}, {} listings, {} links read", time.elapsed(), fs.lists.swap(0, SeqCst), fs.reads.swap(0, SeqCst));
    let size: u64 = files(&dir).iter().map(|f| f.metadata().unwrap().len()).sum();
    println!("cache: {} files, {} KB", files(&dir).len(), size / 1024);
    let time = Instant::now();
    let again = library(&fs, Some(&dir));
    let s = shown(&again);
    println!("start from the cache {:?}", time.elapsed());
    assert_eq!(s["films"], shown(&l)["films"]);
    let time = Instant::now();
    let _ = again.search_json("проверка");
    println!("first search {:?}", time.elapsed());
    let line = |n: &Value| {
        let kinds: String = n["f"].as_array().map_or(String::new(), |f| f.iter().map(|i| i["k"].as_str().unwrap()).collect());
        println!("  {:<44} {:>5}/{:<5} {:<18} {} {kinds}  {}", n["n"].as_str().unwrap(), n["ph"], n["vi"], n["d"].as_str().unwrap_or("-"), n["y"], n["p"].as_str().unwrap());
    };
    println!("films, {} links lead nowhere", s["broken"]);
    // all libraries are known after a walk, so something may be deleted; there is no such file
    let nothing = format!("{}/no such file.jpg", s["films"][0]["p"].as_str().unwrap());
    println!("deleting is possible: {:?}", remove(&again, &[(&nothing, 1)]));
    s["films"].as_array().unwrap().iter().for_each(line);
    println!("sections");
    s["sections"].as_array().unwrap().iter().for_each(line);

    // to look at one folder closely
    if let (Ok(p), Ok(to)) = (std::env::var("FAMILY_ALBUM"), std::env::var("FAMILY_ALBUM_TO")) {
        let text = if p.is_empty() { Some(again.snapshot_json()) } else { again.album_json(&p, false).unwrap() };
        std::fs::write(to, text.unwrap_or_default()).unwrap();
    }

    let Ok(expect) = std::env::var("FAMILY_EXPECT") else { return };
    let expect: Value = serde_json::from_slice(&std::fs::read(expect).unwrap()).unwrap();
    let mut wrong = Vec::new();
    let mut hit = 0;
    let queries = expect["queries"].as_array().cloned().unwrap_or_default();
    for q in &queries {
        let answer: Value = serde_json::from_str(&again.search_json(q[0].as_str().unwrap())).unwrap();
        println!("  «{}» -> {:?}", q[0].as_str().unwrap(), names(&answer["hits"]));
        let first = answer["hits"][0]["p"].as_str().unwrap_or("").to_string();
        let good = q[1].as_str().unwrap();
        if first == good { hit += 1 } else { wrong.push(format!("«{}»: {first} instead of {good}", q[0].as_str().unwrap())) }
    }
    println!("search: {hit} of {} right", queries.len());
    for (part, key) in [("films", "films"), ("sections", "sections")] {
        let Some(want) = expect[key].as_object() else { continue };
        let have: BTreeMap<&str, (i64, i64)> =
            s[part].as_array().unwrap().iter().map(|n| (n["p"].as_str().unwrap(), (n["ph"].as_i64().unwrap(), n["vi"].as_i64().unwrap()))).collect();
        for (p, c) in want {
            let c = (c[0].as_i64().unwrap(), c[1].as_i64().unwrap());
            match have.get(p.as_str()) {
                Some(h) if *h == c => {}
                other => wrong.push(format!("{p}: {other:?} instead of {c:?}")),
            }
        }
        wrong.extend(have.keys().filter(|p| !want.contains_key(**p)).map(|p| format!("unexpected in {part}: {p}")));
    }
    if let Some(b) = expect["broken"].as_i64() {
        if s["broken"] != b {
            wrong.push(format!("broken links: {} instead of {b}", s["broken"]));
        }
    }
    let _ = std::fs::remove_dir_all(dir);
    assert!(wrong.is_empty(), "{:#?}", wrong);
}
