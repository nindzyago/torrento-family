//! The library: which folders are trips, what is in them, kept between starts and refreshed in the background.
use crate::fs::{self, Entry, Fs, FsError, Lane, Result};
use crate::kinds;
use crate::names;
use crate::scan::{self, Found, Item, Link, Natural, Place, Tree};
use crate::search::{self, Doc};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const FRAMES: usize = 7;
const VERSION: u32 = 1;
/// A folder without subfolders whose time did not change is not listed again, unless something may still be being
/// copied into it or the listing is old: replacing a file in place does not change the time of its folder.
const SETTLED: i64 = 6 * 3600;
const STALE: i64 = 7 * DAY;
const DAY: i64 = 24 * 3600;
/// How long a person waits for unread links of an album; the refresh reads the rest.
const LINK_PATIENCE: Duration = Duration::from_secs(3);

/// In place of the target of a link that could not be read.
const UNREADABLE: &str = "?";

/// A folder or a film in the shape Kotlin reads.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Node {
    pub p: String,
    pub n: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub d: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub y: Option<i32>,
    /// month of a film, 0 when it is not known: films of several sources are sorted together
    #[serde(default, skip_serializing_if = "is_zero")]
    pub mo: u8,
    pub ph: i32,
    pub vi: i32,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub lib: bool,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub kids: bool,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub f: Vec<Item>,
    /// more of them for looking at photos or videos alone, see scan::more_frames
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub o: Vec<Item>,
}

fn is_zero(n: &u8) -> bool {
    *n == 0
}

impl Node {
    fn empty(&self) -> bool {
        self.ph == 0 && self.vi == 0
    }
}

/// What the user decided; see FamilyCore.configure.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
struct Choices {
    #[serde(default)]
    cinema: HashMap<String, bool>,
    #[serde(default)]
    covers: HashMap<String, String>,
    /// paths of the files that are not shown
    #[serde(default, skip_serializing_if = "BTreeSet::is_empty")]
    hidden: BTreeSet<String>,
}

impl Choices {
    fn cover(&self, key: &str) -> Option<&String> {
        self.covers.iter().find(|(k, _)| kinds::key(k) == key).map(|(_, v)| v)
    }
}

#[derive(Default, Serialize, Deserialize)]
struct Shown {
    films: Vec<Node>,
    sections: Vec<Node>,
    #[serde(default)]
    scanned: i64,
    #[serde(default)]
    broken: usize,
}

/// `library.json`: what is on the main screen, ready to be shown before anything else is read.
#[derive(Serialize, Deserialize)]
struct Saved<S, C> {
    version: u32,
    share: String,
    choices: C,
    shown: S,
}

/// `<hash>.json`: the listings of one trip, or of the share and its sections.
#[derive(Serialize, Deserialize)]
struct SavedUnit<D> {
    version: u32,
    unit: String,
    dirs: Vec<D>,
}

struct Known {
    node: Node,
    /// something changed below; still good to show while it is being looked through
    stale: bool,
    /// the picture the user chose: its path and the item, if it is still in the album
    cover: Option<(String, Option<Item>)>,
}

#[derive(Default)]
struct State {
    loaded: bool,
    tree: Tree,
    nodes: HashMap<String, Known>,
    choices: Choices,
    shown: Shown,
    docs: Option<Arc<Vec<Doc>>>,
    /// units and the main screen that differ from what is on the disk
    unsaved: BTreeSet<String>,
    shown_unsaved: bool,
}

pub struct Library {
    fs: Arc<dyn Fs>,
    /// `/Media`
    root: String,
    /// the folder of the share that `root` stands for, `photos/old/`; empty for a whole share
    inside: String,
    /// `root` is a folder inside of a library of Final Cut or Photos: nothing may be deleted
    guarded: bool,
    dir: Option<PathBuf>,
    state: Mutex<State>,
    /// writing files, one at a time
    disk: Mutex<()>,
    closed: AtomicBool,
    refreshing: AtomicBool,
    cancelled: AtomicBool,
    /// one request at a time, those of a person before those of the refresh
    lane: Mutex<()>,
    people: Mutex<usize>,
    nobody: Condvar,
}

/// One walk over the NAS.
struct Walk {
    /// asked for by a person who is waiting
    person: bool,
    /// folders already listed in this walk
    done: HashSet<String>,
    /// folders of other shares, which only links lead to
    others: HashMap<String, Option<Vec<Entry>>>,
    /// links read in this walk; several may lead through the same one
    texts: HashMap<String, String>,
    /// when a waiting person's links began to be read
    since: Option<Instant>,
}

impl Walk {
    fn new(person: bool) -> Walk {
        Walk { person, done: HashSet::new(), others: HashMap::new(), texts: HashMap::new(), since: None }
    }

    fn late(&mut self) -> bool {
        self.person && self.since.get_or_insert_with(Instant::now).elapsed() > LINK_PATIENCE
    }
}

struct Person<'a>(&'a Library);

impl Drop for Person<'_> {
    fn drop(&mut self) {
        *lock(&self.0.people) -= 1;
        self.0.nobody.notify_all();
    }
}

struct Refreshing<'a>(&'a AtomicBool);

impl Drop for Refreshing<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::SeqCst);
    }
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn now() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs() as i64)
}

/// Errors that concern one folder. After the others there is no point in asking for the next one.
fn local(e: &FsError) -> bool {
    matches!(e, FsError::NotFound | FsError::Denied | FsError::Bad(_) | FsError::Other(_))
}

fn json<T: Serialize>(v: &T) -> String {
    serde_json::to_string(v).unwrap_or_default()
}

impl Library {
    /// Reads only `library.json`; the network is not touched.
    pub fn new(fs: Arc<dyn Fs>, main_share: &str, cache_dir: Option<PathBuf>) -> Library {
        let root = format!("/{}", main_share.trim_matches('/'));
        let dir = cache_dir.map(|d| d.join("library"));
        let mut state = State::default();
        if let Some(saved) = dir.as_deref().and_then(|d| read_shown(d, &root)) {
            state.choices = saved.choices;
            state.tree.hidden = state.choices.hidden.iter().cloned().collect();
            state.shown = saved.shown;
            for n in state.shown.films.iter().chain(&state.shown.sections).filter(|n| n.ph >= 0) {
                state.nodes.insert(kinds::key(&n.p), Known { node: n.clone(), stale: true, cover: None });
            }
        }
        Library {
            fs,
            root,
            inside: String::new(),
            guarded: false,
            dir,
            state: Mutex::new(state),
            disk: Mutex::new(()),
            closed: AtomicBool::new(false),
            refreshing: AtomicBool::new(false),
            cancelled: AtomicBool::new(false),
            lane: Mutex::new(()),
            people: Mutex::new(0),
            nobody: Condvar::new(),
        }
    }

    /// The archive is not a share but a `folder` in it: links to its files go through that folder.
    pub fn inside(mut self, folder: &str) -> Library {
        self.inside = folder.split('/').filter(|s| !s.is_empty()).map(|s| kinds::key(s) + "/").collect();
        self
    }

    pub fn guarded(mut self, guarded: bool) -> Library {
        self.guarded = guarded;
        self
    }

    pub fn configure(&self, text: &str) -> Result<()> {
        let choices: Choices = serde_json::from_str(text).map_err(|e| FsError::Bad(format!("settings: {e}")))?;
        {
            let mut st = lock(&self.state);
            if st.choices == choices {
                return Ok(());
            }
            self.load(&mut st);
            let old = std::mem::replace(&mut st.choices, choices);
            let changed: Vec<String> = old
                .covers
                .iter()
                .filter(|(k, v)| st.choices.covers.get(*k) != Some(*v))
                .map(|(k, _)| kinds::key(k))
                .collect();
            for k in changed {
                if let Some(n) = st.nodes.get_mut(&k) {
                    n.stale = true;
                }
            }
            if old.hidden != st.choices.hidden {
                hide(&mut st, &old.hidden);
            }
            self.rebuild(&mut st);
            st.shown_unsaved = true;
        }
        self.save(true);
        Ok(())
    }

    pub fn snapshot_json(&self) -> String {
        json(&lock(&self.state).shown)
    }

    /// Walks the whole share. `on_change(done, total)` is called after every album; a second call while one runs
    /// returns at once. What was found stays when it ends with an error.
    pub fn refresh(&self, on_change: &dyn Fn(u32, u32)) -> Result<()> {
        if self.refreshing.swap(true, Ordering::SeqCst) {
            return Ok(());
        }
        let _running = Refreshing(&self.refreshing);
        self.cancelled.store(false, Ordering::SeqCst);
        self.load(&mut lock(&self.state));
        let done = self.refresh_all(on_change);
        self.save(true);
        done
    }

    pub fn cancel_refresh(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
        self.nobody.notify_all();
    }

    /// Writes what is not written yet and ends everything. Calls still running get `Cancelled` and write nothing any
    /// more: the folder may belong to another account the moment this returns.
    pub fn close(&self) {
        self.cancel_refresh();
        self.save(true);
        let _one = lock(&self.disk);
        self.closed.store(true, Ordering::SeqCst);
    }

    fn refresh_all(&self, on_change: &dyn Fn(u32, u32)) -> Result<()> {
        let mut w = Walk::new(false);
        self.list(&mut w, &self.root, None)?;
        // titles first: the sections, then what is in them
        let sections = self.subdirs(&self.root);
        for (s, _) in &sections {
            self.soft(self.list(&mut w, s, None))?;
        }
        let mut parts: Vec<(String, i64)> = sections.iter().flat_map(|(s, _)| self.subdirs(s)).collect();
        self.publish();
        on_change(0, 0);
        for (p, time) in &parts {
            self.soft(self.list(&mut w, p, Some(*time)))?;
        }
        self.publish();

        let films: Vec<String> = lock(&self.state).shown.films.iter().map(|f| f.p.clone()).collect();
        let is_film: HashSet<&str> = films.iter().map(String::as_str).collect();
        parts.retain(|p| !is_film.contains(p.0.as_str()));
        let albums: Vec<String> = films.iter().cloned().chain(parts.into_iter().map(|p| p.0)).collect();
        let total = albums.len() as u32;
        on_change(0, total);
        let mut saved = Instant::now();
        for (i, path) in albums.iter().enumerate() {
            self.walk(&mut w, path)?;
            self.links(&mut w, path)?;
            self.publish();
            // the main screen is written now and then: it is one file, and the flash of the box is not eternal
            let time = saved.elapsed() > Duration::from_secs(10);
            self.save(time);
            if time {
                saved = Instant::now();
            }
            on_change(i as u32 + 1, total);
        }
        // now everything is known: links whose files were found in albums walked later
        self.links(&mut w, &self.root)?;
        {
            let mut st = lock(&self.state);
            st.shown.scanned = now();
            st.shown_unsaved = true;
        }
        self.publish();
        on_change(total, total);
        Ok(())
    }

    /// A folder; for a Final Cut library everything in it.
    pub fn folder_json(&self, path: &str, fresh: bool) -> Result<Option<String>> {
        let path = clean(path);
        if fresh {
            let _person = self.person();
            let mut w = Walk::new(true);
            if scan::place(path) == Place::Folder {
                self.list(&mut w, path, None)?;
                for (kid, _) in self.subdirs(path).iter().filter(|k| scan::is_dvd_dir(fs::name(&k.0))) {
                    self.soft(self.list(&mut w, kid, None))?;
                }
                self.links_of(&mut w, vec![kinds::key(path)])?;
            } else {
                self.walk(&mut w, path)?;
                self.links(&mut w, path)?;
            }
            self.publish_and_save();
        }
        let mut st = lock(&self.state);
        self.load(&mut st);
        let key = kinds::key(path);
        let Some(dir) = st.tree.dirs.get(&key) else { return Ok(None) };
        let kids: Vec<String> = if scan::place(path) == Place::Folder {
            dir.dirs().filter(|r| !scan::is_dvd_dir(&r.name)).map(|r| fs::join(&dir.path, &r.name)).collect()
        } else {
            Vec::new()
        };
        let mut kids: Vec<Node> = kids.iter().map(|k| node(&mut st, k)).filter(|n| !n.empty()).collect();
        name_twins(&mut kids);
        #[derive(Serialize)]
        struct Page {
            node: Node,
            kids: Vec<Node>,
            items: Vec<Item>,
            #[serde(skip_serializing_if = "Vec::is_empty")]
            hidden: Vec<Item>,
        }
        let own = if key == kinds::key(&self.root) {
            // nobody looks through the whole archive as one album: its numbers are not shown and take long to count
            let mut n = describe(&st.tree, path, &[]);
            (n.ph, n.vi) = (-1, -1);
            n
        } else {
            node(&mut st, path)
        };
        let direct = st.tree.direct(&key);
        let page = Page { node: own, kids, items: direct.items, hidden: direct.hidden };
        Ok(Some(json(&page)))
    }

    /// Everything below a folder.
    pub fn album_json(&self, path: &str, fresh: bool) -> Result<Option<String>> {
        let path = clean(path);
        if fresh {
            let _person = self.person();
            let mut w = Walk::new(true);
            self.list(&mut w, path, None)?;
            self.walk(&mut w, path)?;
            self.links(&mut w, path)?;
            self.publish_and_save();
        }
        let mut st = lock(&self.state);
        self.load(&mut st);
        let key = kinds::key(path);
        let album = st.tree.album(&key);
        if !st.tree.dirs.contains_key(&key) || (!fresh && !album.complete && album.items.is_empty() && album.hidden.is_empty()) {
            return Ok(None);
        }
        #[derive(Serialize)]
        struct Page {
            node: Node,
            items: Vec<Item>,
            #[serde(skip_serializing_if = "Vec::is_empty")]
            hidden: Vec<Item>,
        }
        Ok(Some(json(&Page { node: node(&mut st, path), items: album.items, hidden: album.hidden })))
    }

    pub fn search_json(&self, query: &str) -> String {
        let docs = {
            let mut st = lock(&self.state);
            self.load(&mut st);
            if st.docs.is_none() {
                st.docs = Some(Arc::new(self.documents(&st)));
            }
            st.docs.clone().unwrap_or_default()
        };
        let found = search::search(&docs, query, 40);
        let mut st = lock(&self.state);
        let hits: Vec<Node> = found
            .iter()
            .map(|k| {
                let path = st.tree.dirs.get(*k).map(|d| d.path.clone()).or_else(|| st.nodes.get(*k).map(|n| n.node.p.clone()));
                let mut n = node(&mut st, path.as_deref().unwrap_or(k));
                match st.shown.films.iter().find(|f| f.p == n.p) {
                    Some(f) => n.n = f.n.clone(),
                    // "2023" or "Raw" says little without the folder it is in
                    None if !fs::parent(fs::parent(&n.p)).is_empty() => n.d = context(&n.p).or(n.d),
                    None => {}
                }
                n
            })
            .filter(|n| !n.empty())
            .take(20)
            .collect();
        #[derive(Serialize)]
        struct Hits {
            hits: Vec<Node>,
        }
        json(&Hits { hits })
    }

    // ---- deleting ----

    /// Deletes files and what the camera or an editor has put beside them. `what` is JSON, `[{"p":path,"s":size,"m":mtime}]`
    /// as [Self::album_json] gave them. Answers with one word for each: `ok` (also when it was gone already), `changed`
    /// (another file stands there now), `kept` (see [Self::deletable]), `early` (no walk has seen the whole archive and all
    /// Final Cut libraries yet, so nobody knows what they need), or the code of an error. Folders are never deleted.
    pub fn remove(&self, what: &str) -> Result<String> {
        #[derive(Deserialize)]
        struct Doomed {
            p: String,
            s: u64,
            m: i64,
        }
        let files: Vec<Doomed> = serde_json::from_str(what).map_err(|e| FsError::Bad(format!("files: {e}")))?;
        let used = {
            let mut st = lock(&self.state);
            self.load(&mut st);
            (st.shown.scanned > 0 && libraries_known(&st.tree)).then(|| used_by_libraries(&st.tree))
        };
        let Some(used) = used else { return Ok(json(&vec!["early"; files.len()])) };
        let _person = self.person();
        let mut w = Walk::new(true);
        let mut answers = vec!["kept"; files.len()];
        let mut folders: Vec<(&str, Vec<usize>)> = Vec::new();
        for (i, f) in files.iter().enumerate().filter(|(_, f)| self.deletable(&f.p, &used)) {
            let dir = fs::parent(&f.p);
            match folders.iter_mut().find(|(d, _)| *d == dir) {
                Some((_, all)) => all.push(i),
                None => folders.push((dir, vec![i])),
            }
        }
        let mut away: Option<FsError> = None;
        for (dir, all) in folders {
            let mut gone: Vec<&str> = Vec::new();
            for i in all {
                if let Some(e) = &away {
                    answers[i] = e.code();
                    continue;
                }
                let f = &files[i];
                // looked at right before: what the user saw may be long ago
                let done = self.ask(&w, |f_s| f_s.stat(&f.p)).and_then(|now| {
                    if now.dir || (now.size, now.mtime) != (f.s, f.m) {
                        return Ok(false);
                    }
                    match self.ask(&w, |f_s| f_s.remove(&f.p)) {
                        // somebody was faster, or the connection broke after the NAS had done it
                        Err(FsError::NotFound) => Ok(true),
                        r => r.map(|_| true),
                    }
                });
                answers[i] = match done {
                    Ok(true) => {
                        gone.push(fs::name(&f.p));
                        "ok"
                    }
                    Ok(false) => "changed",
                    // gone before this call, maybe only moved: what lies beside it is not touched
                    Err(FsError::NotFound) => "ok",
                    Err(e) => {
                        let code = e.code();
                        if !local(&e) {
                            away = Some(e);
                        }
                        code
                    }
                };
            }
            // even when the NAS goes away now, these must not come up again
            let key = kinds::key(dir);
            self.change(&key, |t| {
                let Some(d) = t.dirs.get_mut(&key) else { return false };
                let before = d.recs.len();
                d.recs.retain(|r| r.dir || !gone.contains(&r.name.as_str()));
                d.recs.len() != before
            });
            if away.is_some() {
                continue;
            }
            if gone.is_empty() {
                let _ = self.list(&mut w, dir, None);
                continue;
            }
            for name in self.ask(&w, |f| f.list(dir)).map(|left| companions(&left, &gone)).unwrap_or_default() {
                // nothing to tell the user about: such a file is not shown anywhere
                let _ = self.ask(&w, |f| f.remove(&fs::join(dir, &name)));
            }
            if let Err(e) = self.list(&mut w, dir, None) {
                away = Some(e).filter(|e| !local(e));
            }
        }
        self.publish_and_save();
        Ok(json(&answers))
    }

    /// Only a photo or a video of the main share that lies in an ordinary folder: a Final Cut project would lose what is
    /// taken out of its library, or what its library leads to, and a DVD would not play without one of its parts.
    fn deletable(&self, path: &str, used: &Used) -> bool {
        let name = fs::name(path);
        !self.guarded
            && path.strip_prefix(&self.root).is_some_and(|rest| rest.starts_with('/'))
            && !path.split('/').any(|s| s == "." || s == "..")
            && !path.contains('\\')
            && kinds::kind(name).is_some()
            && kinds::vob(name).is_none()
            && !path.split('/').any(scan::is_dvd_dir)
            && scan::place(path) == Place::Folder
            && !used.paths.contains(&kinds::key(path))
            && !used.names.contains(&kinds::key(name))
    }

    /// Which of the file `names`, a JSON array, some Final Cut library here may need: it may lead to files of another
    /// source, and there nobody knows about it.
    pub fn needed(&self, names: &str) -> Result<String> {
        let names: Vec<String> = serde_json::from_str(names).map_err(|e| FsError::Bad(format!("names: {e}")))?;
        let mut st = lock(&self.state);
        self.load(&mut st);
        if st.shown.scanned == 0 || !libraries_known(&st.tree) {
            return Err(FsError::Bad("not read to the end yet".into()));
        }
        let used = used_by_libraries(&st.tree);
        let by_path: HashSet<&str> = used.paths.iter().map(|p| fs::name(p)).collect();
        let needed = |n: &&String| {
            let key = kinds::key(n);
            used.names.contains(&key) || by_path.contains(key.as_str())
        };
        Ok(json(&names.iter().filter(needed).collect::<Vec<_>>()))
    }

    // ---- the network ----

    fn person(&self) -> Person<'_> {
        *lock(&self.people) += 1;
        Person(self)
    }

    /// Runs one request. The refresh lets people go first and stops here when it is cancelled.
    fn ask<T>(&self, w: &Walk, request: impl FnOnce(&dyn Fs) -> Result<T>) -> Result<T> {
        if !w.person {
            let mut people = lock(&self.people);
            while *people > 0 && !self.cancelled.load(Ordering::SeqCst) {
                people = self.nobody.wait_timeout(people, Duration::from_millis(200)).unwrap_or_else(|e| e.into_inner()).0;
            }
            drop(people);
            if self.cancelled.load(Ordering::SeqCst) {
                return Err(FsError::Cancelled);
            }
        }
        let _one = lock(&self.lane);
        if self.closed.load(Ordering::SeqCst) {
            return Err(FsError::Cancelled);
        }
        request(self.fs.as_ref())
    }

    /// Lists a folder into the tree. `time` is its own time as its parent told it.
    fn list(&self, w: &mut Walk, path: &str, time: Option<i64>) -> Result<()> {
        let key = kinds::key(path);
        if w.done.contains(&key) {
            return Ok(());
        }
        if let (Some(time), Some(d)) = (time.filter(|t| *t > 0), lock(&self.state).tree.dirs.get(&key)) {
            let now = now();
            if d.mtime == time && d.listed > time + SETTLED && (0..STALE).contains(&(now - d.listed)) && d.dirs().next().is_none() {
                w.done.insert(key);
                return Ok(());
            }
        }
        match self.ask(w, |f| f.list(path)) {
            Ok(entries) => {
                let (now, time) = (now(), time.unwrap_or(0));
                let mut old = (0, 0);
                self.change(&key, |t| {
                    old = t.dirs.get(&key).map_or((0, 0), |d| (d.listed, d.mtime));
                    t.put(path, entries, now, time)
                });
                // the same names, but it is worth remembering that they were looked at
                if time != 0 && (old.1 != time || now - old.0 > DAY) {
                    lock(&self.state).unsaved.insert(scan::unit(&key).to_string());
                }
                w.done.insert(key);
                Ok(())
            }
            Err(e) => {
                if local(&e) && key != kinds::key(&self.root) {
                    self.change(&key, |t| t.refuse(path, e == FsError::NotFound));
                }
                Err(e)
            }
        }
    }

    /// Changes the tree; whatever was counted above the folder is counted again later.
    fn change(&self, key: &str, action: impl FnOnce(&mut Tree) -> bool) {
        let mut st = lock(&self.state);
        self.load(&mut st);
        if !action(&mut st.tree) {
            return;
        }
        st.docs = None;
        let mut up = key;
        while !up.is_empty() {
            if let Some(n) = st.nodes.get_mut(up) {
                n.stale = true;
            }
            up = fs::parent(up);
        }
        st.unsaved.insert(scan::unit(key).to_string());
    }

    fn soft(&self, r: Result<()>) -> Result<()> {
        r.or_else(|e| if local(&e) { Ok(()) } else { Err(e) })
    }

    fn subdirs(&self, path: &str) -> Vec<(String, i64)> {
        let st = lock(&self.state);
        st.tree.dirs.get(&kinds::key(path)).map_or_else(Vec::new, |d| d.dirs().map(|r| (fs::join(&d.path, &r.name), r.mtime)).collect())
    }

    /// Lists everything below a folder. A folder that refuses keeps what was known about it.
    fn walk(&self, w: &mut Walk, path: &str) -> Result<()> {
        self.soft(self.list(w, path, None))?;
        let mut todo = self.subdirs(path);
        todo.reverse();
        while let Some((p, time)) = todo.pop() {
            // a loop of folders is impossible on a disk, but not in a damaged file system
            if p.matches('/').count() > 40 {
                continue;
            }
            self.soft(self.list(w, &p, Some(time)))?;
            todo.extend(self.subdirs(&p).into_iter().rev());
        }
        Ok(())
    }

    // ---- links ----

    fn links(&self, w: &mut Walk, path: &str) -> Result<()> {
        let dirs = lock(&self.state).tree.below(&kinds::key(path)).map(|(k, _)| k.clone()).collect();
        self.links_of(w, dirs)
    }

    /// Reads new links in the folders and looks where all of them lead now.
    fn links_of(&self, w: &mut Walk, dirs: Vec<String>) -> Result<()> {
        let mut by_name: (String, HashMap<String, Option<Found>>) = Default::default();
        for key in dirs {
            let links: Vec<(String, Option<Found>, Option<String>)> = {
                let st = lock(&self.state);
                let Some(d) = st.tree.dirs.get(&key) else { continue };
                let links = d.recs.iter().filter_map(|r| Some((r, r.link.as_ref()?)));
                links.map(|(r, l)| (fs::join(&d.path, &r.name), l.found.clone(), l.target.clone())).collect()
            };
            let mut news: HashMap<String, Link> = HashMap::new();
            let mut stopped = Ok(());
            for (path, before, target) in links {
                if w.late() {
                    break;
                }
                let target = match target.filter(|t| t != UNREADABLE) {
                    Some(t) => t,
                    None => match self.read_link(w, &path) {
                        Ok(t) => t,
                        Err(e) => {
                            stopped = Err(e);
                            break;
                        }
                    },
                };
                let found = if target.is_empty() { Ok(None) } else { self.follow(w, &path, &target, &mut by_name) };
                let (found, end) = match found {
                    Ok(f) => (f, Ok(())),
                    // the text of the link is worth keeping even when the NAS went away right after it
                    Err(e) => (before, Err(e)),
                };
                news.insert(fs::name(&path).to_string(), Link { target: Some(target), found });
                if end.is_err() {
                    stopped = end;
                    break;
                }
            }
            if !news.is_empty() {
                self.change(&key, |t| {
                    let Some(d) = t.dirs.get_mut(&key) else { return false };
                    let mut changed = false;
                    for r in d.recs.iter_mut() {
                        if let (Some(l), Some(new)) = (r.link.as_deref_mut(), news.remove(&r.name)) {
                            changed |= *l != new;
                            *l = new;
                        }
                    }
                    changed
                });
            }
            stopped?;
        }
        Ok(())
    }

    /// The file a link leads to: by its path, through the main share when the disk had another name on the Mac,
    /// or the only file with that name in the same trip. A link may lead to another link.
    fn follow(&self, w: &mut Walk, link: &str, target: &str, by_name: &mut (String, HashMap<String, Option<Found>>)) -> Result<Option<Found>> {
        let mut target = target.to_string();
        for _ in 0..4 {
            let place = match target.strip_prefix("/Volumes/").and_then(|t| t.split_once('/')) {
                Some((share, rest)) if share != "." && share != ".." => {
                    let other = kinds::key(share) != kinds::key(fs::name(&self.root)) && self.other(w, &format!("/{share}"))?;
                    if other { self.locate(w, &format!("/{share}/{rest}"))? } else { self.locate(w, &format!("{}/{}", self.root, self.below(rest)))? }
                }
                _ => None,
            };
            match place {
                Some((found, None)) => return Ok(Some(found)),
                Some((_, Some(next))) => target = next,
                None => break,
            }
        }
        let link_key = kinds::key(link);
        let unit = scan::unit(&link_key);
        if by_name.0 != unit {
            *by_name = (unit.to_string(), lock(&self.state).tree.by_name(unit));
        }
        Ok(by_name.1.get(&kinds::key(fs::name(&target))).cloned().flatten())
    }

    /// A path in the share as a path in the archive.
    fn below<'a>(&self, path: &'a str) -> &'a str {
        let steps = self.inside.matches('/').count();
        let cut = if steps == 0 { None } else { path.match_indices('/').nth(steps - 1).map(|(i, _)| i + 1) };
        cut.filter(|&i| kinds::key(&path[..i]) == self.inside).map_or(path, |i| &path[i..])
    }

    /// Finds a file by a path spelled by a Mac: letters in another case, `й` in two parts. When the file is a link
    /// itself, its target comes along.
    fn locate(&self, w: &mut Walk, path: &str) -> Result<Option<(Found, Option<String>)>> {
        let steps: Vec<&str> = path.split('/').filter(|s| !s.is_empty()).collect();
        let [share, folders @ .., file] = steps.as_slice() else { return Ok(None) };
        let mut dir = format!("/{share}");
        let main = kinds::key(&dir) == kinds::key(&self.root);
        if main {
            dir = self.root.clone();
        }
        for name in folders {
            let next = if main {
                self.known(w, &dir)?;
                let st = lock(&self.state);
                st.tree.dirs.get(&kinds::key(&dir)).and_then(|d| d.find(name)).filter(|r| r.dir).map(|r| r.name.clone())
            } else if self.other(w, &dir)? {
                let key = kinds::key(name);
                w.others[&dir].iter().flatten().find(|e| e.dir && kinds::key(&e.name) == key).map(|e| e.name.clone())
            } else {
                None
            };
            let Some(next) = next else { return Ok(None) };
            dir = fs::join(&dir, &next);
        }
        let hit = |d: &scan::Dir| d.find(file).filter(|r| !r.dir).map(|r| (scan::found(d, r), r.link.clone()));
        let hit = if main {
            self.known(w, &dir)?;
            lock(&self.state).tree.dirs.get(&kinds::key(&dir)).and_then(hit)
        } else if self.other(w, &dir)? {
            let entries = w.others[&dir].clone().unwrap_or_default();
            hit(&scan::Dir { recs: scan::sift(&dir, entries, None), path: dir, listed: 0, mtime: 0 })
        } else {
            None
        };
        let Some((found, Some(link))) = hit else { return Ok(hit.map(|h| (h.0, None))) };
        let next = match link.target {
            Some(t) if t != UNREADABLE => t,
            _ => self.read_link(w, &found.path)?,
        };
        Ok(Some((found, Some(next).filter(|t| !t.is_empty()))))
    }

    /// The target of a link; empty when the file is not a link after all.
    fn read_link(&self, w: &mut Walk, path: &str) -> Result<String> {
        if let Some(t) = w.texts.get(path) {
            return Ok(t.clone());
        }
        let text = match self.ask(w, |f| f.read(Lane::List, path, 0, scan::LINK_SIZE as usize)) {
            Ok(data) => scan::link_target(&data).unwrap_or_default(),
            // counted as leading nowhere and tried again next time
            Err(e) if local(&e) => UNREADABLE.to_string(),
            Err(e) => return Err(e),
        };
        w.texts.insert(path.to_string(), text.clone());
        Ok(text)
    }

    /// Makes sure a folder of the main share was listed at least once.
    fn known(&self, w: &mut Walk, path: &str) -> Result<()> {
        if lock(&self.state).tree.dirs.contains_key(&kinds::key(path)) {
            return Ok(());
        }
        self.soft(self.list(w, path, None))
    }

    /// Lists a folder of another share for this walk only. False when there is no such folder.
    fn other(&self, w: &mut Walk, path: &str) -> Result<bool> {
        if !w.others.contains_key(path) {
            let entries = match self.ask(w, |f| f.list(path)) {
                Ok(e) => Some(e),
                Err(e) if local(&e) => None,
                Err(e) => return Err(e),
            };
            w.others.insert(path.to_string(), entries);
        }
        Ok(w.others.get(path).is_some_and(Option::is_some))
    }

    // ---- what is shown ----

    fn publish(&self) {
        self.rebuild(&mut lock(&self.state));
    }

    /// After a person looked into a folder; the main screen may show it too.
    fn publish_and_save(&self) {
        self.publish();
        self.save(false);
    }

    /// Makes films and sections out of the tree. Without a listing of the share the old ones stay.
    fn rebuild(&self, st: &mut State) {
        let root = kinds::key(&self.root);
        let Some(top) = st.tree.dirs.get(&root) else { return };
        let sections: Vec<String> = top.dirs().map(|r| fs::join(&top.path, &r.name)).collect();
        let chosen = |s: &str| st.choices.cinema.iter().find(|(k, _)| kinds::key(k) == kinds::key(s)).map(|(_, v)| *v);
        // the archive decides whether there are trips, not the switches of the user; what was shown before is no proof
        let trips = |s: &String| self.films_of(st, s, None).iter().any(|f| f.as_ref().map_or_else(|old| kinds::key(&old.p) != kinds::key(s), |_| true));
        // a folder of somebody who does not sort by trips: all its folders are films, or it is one itself
        let plain = st.shown.scanned > 0 && !sections.iter().any(trips);
        let mut found = Vec::new();
        if plain && sections.is_empty() {
            found.push(Ok(self.root.clone()));
        }
        for s in &sections {
            let choice = chosen(s);
            if choice == Some(false) {
                continue;
            }
            let of = if plain && choice.is_none() { Vec::new() } else { self.films_of(st, s, choice) };
            if of.is_empty() && plain {
                found.push(Ok(s.clone()));
            }
            found.extend(of);
        }
        let mut films: Vec<Node> = Vec::new();
        for f in found {
            films.push(match f {
                Ok(path) => node(st, &path),
                Err(old) => *old,
            });
        }
        films.retain(|n| !n.empty());
        name_twins(&mut films);
        for f in &mut films {
            f.mo = names::month(fs::name(&f.p)).or_else(|| f.d.as_deref().and_then(names::month)).unwrap_or(0) as u8;
        }
        films.sort_by_cached_key(|f| (std::cmp::Reverse((f.y.unwrap_or(0), f.mo)), Natural(kinds::key(&f.n))));
        let sections: Vec<Node> = sections.iter().map(|s| node(st, s)).filter(|n| !n.empty()).collect();
        let broken = st.tree.dirs.values().flat_map(|d| &d.recs).filter_map(|r| r.link.as_ref());
        let broken = broken.filter(|l| l.found.is_none() && l.target.as_ref().is_some_and(|t| !t.is_empty())).count();
        if films != st.shown.films || sections != st.shown.sections || broken != st.shown.broken {
            st.shown = Shown { films, sections, broken, scanned: st.shown.scanned };
            st.shown_unsaved = true;
            st.docs = None;
        }
    }

    /// Paths of the films in a section, or what was shown before for folders nothing is known about now. `chosen`: what the
    /// user wants, None when it is up to what is in it.
    fn films_of(&self, st: &State, section: &str, chosen: Option<bool>) -> Vec<std::result::Result<String, Box<Node>>> {
        let key = kinds::key(section);
        let old = |under: &str| {
            let from = format!("{}/", kinds::key(under));
            let films = st.shown.films.iter().filter(move |f| (kinds::key(&f.p) + "/").starts_with(&from));
            films.cloned().map(|f| Err(Box::new(f))).collect::<Vec<_>>()
        };
        if chosen == Some(false) {
            return Vec::new();
        }
        let Some(dir) = st.tree.dirs.get(&key) else { return old(section) };
        let is_cinema = chosen.unwrap_or_else(|| looks_like_trips(dir));
        let mut films = Vec::new();
        for child in dir.dirs() {
            let path = fs::join(&dir.path, &child.name);
            let inside = st.tree.dirs.get(&kinds::key(&path));
            if !is_cinema {
                if inside.is_none() && !kinds::is_library(&child.name) {
                    films.extend(old(&path));
                } else {
                    dated(&st.tree, &path, 1, &mut films);
                }
                continue;
            }
            // "Norway/Norway 2023, Norway 2025" and "2024/2024-03 Norway" are shelves, not trips
            let shelf = names::year(&child.name).is_none() || !names::year_and_words(&child.name);
            if shelf && !kinds::is_library(&child.name) {
                let Some(inside) = inside else {
                    let known = old(&path);
                    films.extend(if known.is_empty() { vec![Ok(path)] } else { known });
                    continue;
                };
                let mut trips: Vec<_> = inside.dirs().filter(|r| names::year_and_words(&r.name)).map(|r| Ok(fs::join(&path, &r.name))).collect();
                if trips.len() < 2 && names::year(&child.name).is_none() {
                    trips.clear();
                    dated(&st.tree, &path, 1, &mut trips);
                }
                if !trips.is_empty() {
                    films.extend(trips);
                    continue;
                }
            }
            films.push(Ok(path));
        }
        films
    }

    fn documents(&self, st: &State) -> Vec<Doc> {
        let films: HashMap<String, Node> = st.shown.films.iter().map(|f| (kinds::key(&f.p), f.clone())).collect();
        let root = kinds::key(&self.root);
        let mut docs: Vec<Doc> = Vec::new();
        let mut add = |key: &str, path: &str| {
            let film = films.get(key);
            let steps: Vec<&str> = path.trim_start_matches('/').split('/').skip(1).collect();
            let Some((name, parents)) = steps.split_last() else { return };
            let parents: Vec<String> = parents.iter().filter(|p| !technical(p)).map(|p| names::title(p)).collect();
            if film.is_some() || !technical(name) {
                // the whole name: the date in front of it is said too
                let name = if kinds::is_library(name) { names::title(name) } else { names::display(name) };
                let extra = film.map(|f| format!("{} {}", f.n, f.d.as_deref().unwrap_or(""))).unwrap_or_default();
                docs.push(Doc::new(key.to_string(), &name, &extra, film.and_then(|f| f.y), &parents, film.is_some()));
            }
        };
        // the folders in a Photos library are called 0, 1, 2 and so on
        let of_photos = |k: &str| k.contains(".photoslibrary/");
        for (k, d) in st.tree.dirs.iter().filter(|(k, _)| **k != root && !of_photos(k)) {
            add(k, &d.path);
        }
        for n in st.shown.films.iter().chain(&st.shown.sections) {
            let k = kinds::key(&n.p);
            if !st.tree.dirs.contains_key(&k) {
                add(&k, &n.p);
            }
        }
        docs
    }

    // ---- the disk ----

    /// Reads the listings once, when they are needed for the first time. Damaged files are thrown away: the refresh
    /// lists those folders again, and `library.json` still shows them.
    fn load(&self, st: &mut State) {
        if std::mem::replace(&mut st.loaded, true) {
            return;
        }
        let Some(files) = self.dir.as_ref().and_then(|d| std::fs::read_dir(d).ok()) else { return };
        let root = kinds::key(&self.root);
        for path in files.flatten().map(|f| f.path()) {
            let name = path.file_name().unwrap_or_default().to_string_lossy().into_owned();
            if !name.ends_with(".json") || name == SHOWN {
                continue;
            }
            let unit = std::fs::read(&path).ok().and_then(|d| serde_json::from_slice::<SavedUnit<scan::Dir>>(&d).ok());
            match unit.filter(|u| u.version == VERSION && (u.unit == root || u.unit.starts_with(&format!("{root}/"))) && name == unit_file(&u.unit)) {
                Some(u) => st.tree.dirs.extend(u.dirs.into_iter().map(|d| (kinds::key(&d.path), d))),
                None => {
                    // a part of the archive is not known any more: the next walk has to see all of it again
                    st.shown.scanned = 0;
                    drop(std::fs::remove_file(&path));
                }
            }
        }
        // what is on the disk may be newer or older than the main screen
        self.rebuild(st);
    }

    /// Writes what changed. Files are replaced whole, so a crash leaves either the old or the new one.
    fn save(&self, shown: bool) {
        let Some(dir) = self.dir.as_deref() else { return };
        let _one = lock(&self.disk);
        if self.closed.load(Ordering::SeqCst) {
            return;
        }
        let units = std::mem::take(&mut lock(&self.state).unsaved);
        for unit in units {
            let file = dir.join(unit_file(&unit));
            let text = {
                let st = lock(&self.state);
                let dirs: Vec<&scan::Dir> = st.tree.of_unit(&unit).map(|(_, d)| d).collect();
                (!dirs.is_empty()).then(|| json(&SavedUnit { version: VERSION, unit: unit.clone(), dirs }))
            };
            match text {
                Some(t) => {
                    if write(&file, &t).is_err() {
                        lock(&self.state).unsaved.insert(unit);
                    }
                }
                None => drop(std::fs::remove_file(file)),
            }
        }
        if shown {
            let text = {
                let mut st = lock(&self.state);
                if !std::mem::take(&mut st.shown_unsaved) {
                    return;
                }
                json(&Saved { version: VERSION, share: self.root.clone(), choices: &st.choices, shown: &st.shown })
            };
            let file = dir.join(SHOWN);
            let _ = std::fs::rename(&file, dir.join(SHOWN_OLD));
            if write(&file, &text).is_err() {
                lock(&self.state).shown_unsaved = true;
            }
        }
    }
}

const SHOWN: &str = "library.json";
const SHOWN_OLD: &str = "library.old";

fn unit_file(unit: &str) -> String {
    format!("{:016x}.json", crate::cache::hash(unit.as_bytes()))
}

fn read_shown(dir: &Path, root: &str) -> Option<Saved<Shown, Choices>> {
    [SHOWN, SHOWN_OLD]
        .iter()
        .find_map(|f| serde_json::from_slice::<Saved<Shown, Choices>>(&std::fs::read(dir.join(f)).ok()?).ok())
        .filter(|s| s.version == VERSION && s.share == root)
}

fn write(file: &Path, text: &str) -> std::io::Result<()> {
    use std::io::Write;
    let temp = file.with_extension("tmp");
    if let Some(dir) = file.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let done = std::fs::File::create(&temp).and_then(|mut f| {
        f.write_all(text.as_bytes())?;
        f.sync_all()
    });
    done.and_then(|_| std::fs::rename(&temp, file)).inspect_err(|_| drop(std::fs::remove_file(&temp)))
}

fn clean(path: &str) -> &str {
    path.trim_end_matches('/')
}

/// Folders made by cameras and programs; nobody asks for them by name.
fn technical(name: &str) -> bool {
    let k = kinds::key(name);
    let camera = k.len() == 8 && k.is_ascii() && k[..3].bytes().all(|b| b.is_ascii_digit()) && !k[3..].bytes().any(|b| b.is_ascii_digit());
    camera || [kinds::ORIGINALS, "video_ts", "dcim", "raw", "camera"].contains(&k.as_str())
}

/// The nearest folder above that a person would recognise.
fn context(path: &str) -> Option<String> {
    let up = fs::parent(path);
    let steps: Vec<&str> = up.split('/').skip(2).collect();
    steps.into_iter().rev().find(|s| !technical(s)).map(names::title)
}

/// A section is shown on the main screen by its name or because most folders in it look like trips.
fn looks_like_trips(section: &scan::Dir) -> bool {
    let name = kinds::key(fs::name(&section.path));
    if ["путешеств", "поездк", "trip", "travel", "отпуск"].iter().any(|w| name.contains(w)) {
        return true;
    }
    let trips = section.dirs().filter(|r| names::looks_like_trip(&r.name)).count();
    trips >= 2 && trips * 2 >= section.dirs().count()
}

/// Folders called `2024-03-15 Title`, up to three levels below a section, wherever it is.
fn dated(tree: &Tree, path: &str, level: usize, out: &mut Vec<std::result::Result<String, Box<Node>>>) {
    if names::date_prefix(fs::name(path)).is_some_and(|p| p.full && p.dashed && names::has_words(p.rest)) {
        out.push(Ok(path.to_string()));
    } else if level < 3 && scan::place(path) == Place::Folder {
        if let Some(d) = tree.dirs.get(&kinds::key(path)) {
            d.dirs().for_each(|r| dated(tree, &fs::join(path, &r.name), level + 1, out));
        }
    }
}

/// A folder with photos and a Final Cut library of the same trip lie side by side under one name.
fn name_twins(films: &mut [Node]) {
    let mut names: HashMap<String, usize> = HashMap::new();
    films.iter().for_each(|f| *names.entry(kinds::key(&f.n)).or_default() += 1);
    for f in films.iter_mut().filter(|f| f.lib && names.get(&kinds::key(&f.n)).is_some_and(|n| *n > 1)) {
        f.n += ", монтаж";
    }
}

/// A folder with its counts and frames; with counts of -1 while it was not looked through.
fn node(st: &mut State, path: &str) -> Node {
    let key = kinds::key(path);
    let known = st.nodes.get(&key);
    if known.is_none_or(|k| k.stale) {
        if st.tree.complete(&key) {
            let album = st.tree.album(&key).items;
            let node = describe(&st.tree, path, &album);
            st.nodes.insert(key.clone(), Known { node, stale: false, cover: None });
        } else if known.is_none() {
            // not kept: the next call may know more
            let mut node = describe(&st.tree, path, &[]);
            (node.ph, node.vi) = (-1, -1);
            let kids: Vec<String> = st.tree.dirs.get(&key).map_or_else(Vec::new, |d| d.dirs().map(|r| fs::join(&key, &kinds::key(&r.name))).collect());
            node.f = kids.iter().filter_map(|k| st.nodes.get(k)?.node.f.first().cloned()).take(FRAMES).collect();
            return node;
        }
    }
    dressed(st, &key)
}

/// A counted folder with the cover the user chose in front.
fn dressed(st: &mut State, key: &str) -> Node {
    let State { nodes, choices, tree, .. } = st;
    let Some(known) = nodes.get_mut(key) else { return Node::default() };
    let mut node = known.node.clone();
    // a folder that is not looked through to the end keeps its old pictures
    if !tree.hidden.is_empty() {
        node.f.retain(|f| !tree.hidden.contains(&f.p));
        node.o.retain(|f| !tree.hidden.contains(&f.p));
    }
    let Some(cover) = choices.cover(key).filter(|c| node.f.first().is_none_or(|f| f.p != **c)) else { return node };
    if known.cover.as_ref().is_none_or(|c| c.0 != *cover) {
        let item = node.f.iter().find(|f| f.p == *cover).cloned();
        known.cover = Some((cover.clone(), item.or_else(|| tree.album(key).items.into_iter().find(|i| i.p == *cover))));
    }
    if let Some((_, Some(item))) = &known.cover {
        node.f.retain(|f| f.p != item.p);
        node.o.retain(|f| f.p != item.p);
        node.f.insert(0, item.clone());
        node.f.truncate(FRAMES);
    }
    node
}

/// A folder with nothing to see anywhere below it is not shown, so it does not count as a folder inside. One that is not
/// listed yet does.
fn worth_opening(tree: &Tree, parent: &str, name: &str) -> bool {
    let key = fs::join(parent, &kinds::key(name));
    let seen = |path: &str| !tree.hidden.contains(path);
    !tree.dirs.contains_key(&key)
        || tree.below(&key).any(|(k, d)| {
            d.recs.iter().any(|r| match &r.link {
                _ if r.dir => !tree.dirs.contains_key(&fs::join(k, &kinds::key(&r.name))),
                // a link is worth something while it is not read, or when it has led to a file; an empty target means
                // that it is not a link but a small picture
                Some(l) => l.found.as_ref().is_some_and(|f| seen(&f.path)) || (l.found.is_none() && l.target.as_ref().is_none_or(|t| t.is_empty())),
                None => kinds::kind(&r.name).is_some() && (tree.hidden.is_empty() || seen(&fs::join(&d.path, &r.name))),
            })
        })
}

/// Files that Final Cut libraries lead to; of links that lead nowhere now, or were not read, only the names are known.
struct Used {
    paths: HashSet<String>,
    names: HashSet<String>,
}

fn used_by_libraries(tree: &Tree) -> Used {
    let mut used = Used { paths: HashSet::new(), names: HashSet::new() };
    for d in tree.dirs.values().filter(|d| scan::in_final_cut(&d.path)) {
        for (r, l) in d.recs.iter().filter_map(|r| Some((r, r.link.as_ref()?))) {
            match (&l.found, l.target.as_deref()) {
                (Some(f), _) => drop(used.paths.insert(kinds::key(&f.path))),
                // not a link after all
                (None, Some("")) => {}
                (None, target) => {
                    used.names.insert(kinds::key(&r.name));
                    used.names.extend(target.map(|t| kinds::key(fs::name(t))));
                }
            }
        }
    }
    used
}

/// False while a folder of some Final Cut library was never read: what it needs is not known then.
fn libraries_known(tree: &Tree) -> bool {
    tree.dirs.iter().all(|(k, d)| {
        (d.listed > 0 || !scan::in_final_cut(&d.path))
            && d.dirs().all(|r| !scan::in_final_cut(&fs::join(&d.path, &r.name)) || tree.dirs.contains_key(&fs::join(k, &kinds::key(&r.name))))
    })
}

/// Names of what is left alone in a folder after the files `gone`: light copies, small pictures and notes of editors that
/// belong to no other file there, whether the app can show that file or not. `IMG_1.xmp` and `IMG_1.CR2.xmp` are both in use.
fn companions(left: &[Entry], gone: &[&str]) -> Vec<String> {
    let stem = |n: &str| kinds::key(kinds::split_ext(n).0);
    let gone: HashSet<String> = gone.iter().flat_map(|n| [stem(n), kinds::key(n)]).collect();
    let side = |e: &Entry| kinds::has_ext(&e.name, &["lrf", "thm", "xmp", "aae"]);
    let files = || left.iter().filter(|e| !e.dir && !kinds::hidden(&e.name));
    let there: HashSet<String> = files().filter(|e| !side(e)).flat_map(|e| [stem(&e.name), kinds::key(&e.name)]).collect();
    files()
        .filter(|e| side(e))
        .filter(|e| gone.contains(&stem(&e.name)) && !there.contains(&stem(&e.name)))
        .map(|e| e.name.clone())
        .collect()
}

/// Other files are hidden now than `before`: whatever was counted above them is counted again.
fn hide(st: &mut State, before: &BTreeSet<String>) {
    let changed: HashSet<&String> = before.symmetric_difference(&st.choices.hidden).collect();
    let mut above: HashSet<String> = changed.iter().map(|p| kinds::key(fs::parent(p))).collect();
    // a library shows files that lie elsewhere
    let leads = |d: &scan::Dir| d.recs.iter().any(|r| r.link.as_ref().and_then(|l| l.found.as_ref()).is_some_and(|f| changed.contains(&f.path)));
    above.extend(st.tree.dirs.iter().filter(|(_, d)| leads(d)).map(|(k, _)| k.clone()));
    for key in &above {
        let mut up = key.as_str();
        while !up.is_empty() {
            if let Some(n) = st.nodes.get_mut(up) {
                n.stale = true;
            }
            up = fs::parent(up);
        }
    }
    st.tree.hidden = st.choices.hidden.iter().cloned().collect();
}

/// Title, date, counts and frames of an album.
fn describe(tree: &Tree, path: &str, items: &[Item]) -> Node {
    let name = fs::name(path);
    let spelled = names::display(name);
    let mut years = names::years(name);
    years.sort_unstable();
    years.dedup();
    let dates: Vec<(i32, u8, u8)> = items.iter().filter_map(|i| names::file_date(fs::name(&i.p))).collect();
    let median = |mut v: Vec<i32>| {
        v.sort_unstable();
        v.get(v.len() / 2).copied()
    };
    let by_files = median(dates.iter().map(|d| d.0).collect());
    let by_name_or_files = years.last().copied().or(by_files);
    // the time of a file is when it was copied as often as when it was made: good for the order, not to be shown
    let year = by_name_or_files.or_else(|| median(items.iter().filter(|i| i.m > 0).map(|i| names::civil(i.m).0).collect()));
    // a folder of many years, such as a section, has neither a month nor a year to show
    let agree = dates.iter().filter(|d| Some(d.0) == by_files).count();
    let one_year = !years.is_empty() || (agree * 5 >= dates.len() * 4 && agree * 4 >= items.len());
    let sure = by_name_or_files.filter(|_| one_year);
    let month = names::month(name).or_else(|| {
        let mut count = [0usize; 13];
        dates.iter().filter(|d| Some(d.0) == sure).for_each(|d| count[d.1 as usize] += 1);
        (1..=12).rev().max_by_key(|m| count[*m]).filter(|m| count[*m] > 0).map(|m| m as u8)
    });
    let subtitle = match (years.as_slice(), sure, month) {
        ([first, .., last], ..) => Some(format!("{first}–{last}")),
        (_, Some(y), Some(m)) => Some(format!("{} {y}", names::MONTHS[m as usize - 1])),
        ([], Some(y), None) => Some(y.to_string()),
        _ => None,
    };
    let folder = scan::place(path) == Place::Folder;
    let key = kinds::key(path);
    let kids = folder && tree.dirs.get(&key).is_some_and(|d| d.dirs().any(|r| !scan::is_dvd_dir(&r.name) && worth_opening(tree, &key, &r.name)));
    let videos = items.iter().filter(|i| i.video()).count();
    let frames = scan::frames(items, FRAMES);
    Node {
        mo: 0,
        p: path.to_string(),
        n: names::title(name),
        d: subtitle.filter(|s| *s != spelled),
        y: year,
        ph: (items.len() - videos) as i32,
        vi: videos as i32,
        lib: kinds::is_bundle(name),
        kids,
        o: scan::more_frames(items, &frames, FRAMES),
        f: frames,
    }
}
