//! What a file is by its name, what stays hidden, and the order people expect names in.
use std::cmp::Ordering;
use unicode_normalization::{is_nfc_quick, IsNormalized, UnicodeNormalization};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    Photo,
    Video,
}

const PHOTO: [&str; 10] = ["jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif", "cr2", "dng"];
const VIDEO: [&str; 15] =
    ["mp4", "mov", "m4v", "avi", "mpg", "mpeg", "vob", "mts", "m2ts", "ts", "mkv", "wmv", "flv", "3gp", "dv"];
/// Folders that programs treat as one file and that hold nothing to look at.
const PACKAGES: [&str; 4] = ["band", "logicx", "app", "localized"];
/// Working copies Final Cut makes for itself, inside a library and next to it.
const GENERATED: [&str; 13] = [
    "transcoded media",
    "render files",
    "analysis files",
    "shared items",
    "motion templates",
    "peaks data",
    "thumbnail media",
    "color adjustment files",
    "high quality media",
    "proxy media",
    "find people files",
    "stabilization",
    "videosegmentationfiles",
];
pub const ORIGINALS: &str = "original media";

/// Names are compared through this: macOS writes `й` as two characters, others as one, and SMB ignores case.
pub fn key(s: &str) -> String {
    if s.is_ascii() {
        s.to_ascii_lowercase()
    } else if is_nfc_quick(s.chars()) == IsNormalized::Yes {
        s.to_lowercase()
    } else {
        s.nfc().collect::<String>().to_lowercase()
    }
}

/// `IMG_1.JPG` -> (`IMG_1`, `JPG`); a name without an extension gives an empty one.
pub fn split_ext(name: &str) -> (&str, &str) {
    match name.rfind('.') {
        Some(i) if i > 0 => (&name[..i], &name[i + 1..]),
        _ => (name, ""),
    }
}

pub fn has_ext(name: &str, list: &[&str]) -> bool {
    let ext = split_ext(name).1;
    list.iter().any(|e| ext.eq_ignore_ascii_case(e))
}

/// None for everything the app does not show as an item of its own, covers made by Windows Media Player among them.
pub fn kind(name: &str) -> Option<Kind> {
    if hidden(name) || starts_with(name, "AlbumArt") || name.eq_ignore_ascii_case("Folder.jpg") {
        None
    } else if has_ext(name, &PHOTO) {
        Some(Kind::Photo)
    } else if has_ext(name, &VIDEO) {
        Some(Kind::Video)
    } else {
        None
    }
}

fn starts_with(name: &str, prefix: &str) -> bool {
    name.get(..prefix.len()).is_some_and(|s| s.eq_ignore_ascii_case(prefix))
}

/// System files and folders of macOS, Windows and Synology. DVD menus are hidden too.
pub fn hidden(name: &str) -> bool {
    name.is_empty()
        || name.starts_with(['.', '#', '@'])
        || ["Thumbs.db", "desktop.ini", "VIDEO_TS.VOB", "$RECYCLE.BIN", "System Volume Information"]
            .iter()
            .any(|n| name.eq_ignore_ascii_case(n))
        || matches!(vob(name), Some((_, 0)))
}

/// Folders that are never entered, wherever they are.
pub fn hidden_dir(name: &str) -> bool {
    let k = key(name);
    hidden(name)
        || has_ext(name, &PACKAGES)
        || k.starts_with("final cut optimized media")
        || k.starts_with("final cut proxy media")
}

/// Folders inside a Final Cut library that hold no originals.
pub fn generated_dir(name: &str) -> bool {
    hidden_dir(name) || name.starts_with("__") || GENERATED.contains(&key(name).as_str())
}

/// A Final Cut (or iMovie) library: a folder that Mac shows as one file.
pub fn is_bundle(name: &str) -> bool {
    has_ext(name, &["fcpbundle", "imovielibrary"])
}

/// The library of the Photos app of a Mac. Only the folder of its originals holds pictures as they were taken; the rest are
/// copies and databases.
pub fn is_photos_library(name: &str) -> bool {
    has_ext(name, &["photoslibrary"])
}

/// What Mac shows as one file and the app as one album.
pub fn is_library(name: &str) -> bool {
    is_bundle(name) || is_photos_library(name)
}

/// Where a Photos library keeps the originals; `Masters` up to macOS 10.14.
pub fn photos_originals(name: &str) -> bool {
    ["originals", "masters"].iter().any(|n| name.eq_ignore_ascii_case(n))
}

/// The second and a half of video that an iPhone takes with a photo: Photos keeps it beside the photo, `<id>_3.mov`.
pub fn is_live(name: &str) -> bool {
    let stem = split_ext(name).0;
    has_ext(name, &["mov"]) && stem.len() == 38 && stem.ends_with("_3") && stem.matches('-').count() == 4
}

/// The light copy a DJI camera records next to a video.
pub fn is_proxy(name: &str) -> bool {
    !hidden(name) && has_ext(name, &["lrf"])
}

/// The small picture some cameras store next to a video.
pub fn is_poster(name: &str) -> bool {
    !hidden(name) && has_ext(name, &["thm"])
}

/// `VTS_02_1.VOB` -> title 2, part 1. Part 0 is the menu.
pub fn vob(name: &str) -> Option<(u8, u8)> {
    let b = name.as_bytes();
    if b.len() != 12 || !b[..4].eq_ignore_ascii_case(b"VTS_") || b[6] != b'_' || !b[8..].eq_ignore_ascii_case(b".VOB") {
        return None;
    }
    let digit = |i: usize| b[i].is_ascii_digit().then(|| b[i] - b'0');
    Some((digit(4)? * 10 + digit(5)?, digit(7)?))
}

/// `IMG_2` before `IMG_10`. Expects strings made by [key].
pub fn natural(a: &str, b: &str) -> Ordering {
    let (mut x, mut y) = (a, b);
    loop {
        let (Some(p), Some(q)) = (x.chars().next(), y.chars().next()) else {
            return x.len().cmp(&y.len()).then_with(|| a.cmp(b));
        };
        if p.is_ascii_digit() && q.is_ascii_digit() {
            let (n, m) = (digits(x), digits(y));
            let (i, j) = (x[..n].trim_start_matches('0'), y[..m].trim_start_matches('0'));
            match i.len().cmp(&j.len()).then_with(|| i.cmp(j)) {
                Ordering::Equal => (x, y) = (&x[n..], &y[m..]),
                other => return other,
            }
        } else if p == q {
            (x, y) = (&x[p.len_utf8()..], &y[q.len_utf8()..]);
        } else {
            return p.cmp(&q);
        }
    }
}

fn digits(s: &str) -> usize {
    s.bytes().take_while(u8::is_ascii_digit).count()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn kinds() {
        assert_eq!(kind("a.JPG"), Some(Kind::Photo));
        assert_eq!(kind("a.b.Cr2"), Some(Kind::Photo));
        assert_eq!(kind("PXL_1.TS.mp4"), Some(Kind::Video));
        for n in ["a.tif", "a.psd", "a.lrf", "a.thm", "._a.jpg", ".jpg", "jpg", "Thumbs.db", "a.mp3", "AlbumArt_{1}_Small.jpg", "Folder.jpg", ""] {
            assert_eq!(kind(n), None, "{n}");
        }
        assert_eq!(kind("Альбом.jpg"), Some(Kind::Photo));
    }

    #[test]
    fn dvd() {
        assert_eq!(vob("VTS_01_3.VOB"), Some((1, 3)));
        assert_eq!(vob("vts_12_0.vob"), Some((12, 0)));
        assert_eq!(vob("VTS_0ы_1.VOB"), None);
        assert_eq!(vob("clip.vob"), None);
        assert!(hidden("VTS_01_0.VOB") && hidden("video_ts.vob") && !hidden("VTS_01_1.VOB"));
        assert_eq!(kind("VTS_01_0.VOB"), None);
    }

    #[test]
    fn hides_folders() {
        assert!(hidden_dir("@eaDir") && hidden_dir("#recycle") && hidden_dir("Song.band"));
        assert!(is_library("Photos Library.photoslibrary") && !is_bundle("Photos Library.photoslibrary") && !hidden_dir("a.photoslibrary"));
        assert!(is_live("1B2C3D4E-0000-4111-8222-ABCDEF012345_3.mov") && !is_live("1B2C3D4E-0000-4111-8222-ABCDEF012345.mov") && !is_live("IMG_3.mov"));
        assert!(!hidden_dir("Proxy Media") && generated_dir("Proxy Media") && generated_dir("__Temp"));
        assert!(hidden_dir("Final Cut Proxy Media") && !hidden_dir("Final Cut Original Media"));
        assert!(!generated_dir("Original Media"));
    }

    #[test]
    fn order() {
        let mut v = ["img_10", "img_2", "img_02a", "b", "а", "2", "10", "1"].to_vec();
        v.sort_by(|a, b| natural(a, b));
        assert_eq!(v, ["1", "2", "10", "b", "img_2", "img_02a", "img_10", "а"]);
        assert_eq!(natural("a01", "a1"), "a01".cmp("a1"));
        assert_eq!(natural("a", "a"), Ordering::Equal);
        let long = "9".repeat(60);
        assert_eq!(natural(&long, &format!("1{long}")), Ordering::Less);
    }

    #[test]
    fn composed_and_decomposed_are_the_same() {
        assert_eq!(key("Чай Й.JPG"), key("чаи\u{306} и\u{306}.jpg"));
    }
}
