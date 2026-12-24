//! Titles, years and months out of folder and file names. Camera clocks lie, people's folder names mostly do not.
use crate::kinds;
use unicode_normalization::UnicodeNormalization;

pub const MONTHS: [&str; 12] = [
    "январь", "февраль", "март", "апрель", "май", "июнь", "июль", "август", "сентябрь", "октябрь", "ноябрь", "декабрь",
];

/// A name as a person should see it: one spelling of `й`, no control characters, and the private characters
/// that macOS writes instead of the ones Windows forbids turned back (`Trip 23\u{f022}25` is `Trip 23/25` in Finder).
pub fn display(name: &str) -> String {
    let s: String = name
        .nfc()
        .filter_map(|c| match c {
            '\u{f020}' => Some('"'),
            '\u{f021}' => Some('*'),
            '\u{f022}' => Some('/'),
            '\u{f023}' => Some('<'),
            '\u{f024}' => Some('>'),
            '\u{f025}' => Some('?'),
            '\u{f026}' => Some('\\'),
            '\u{f027}' => Some('|'),
            '\u{f028}' => Some(' '),
            '\u{f029}' => Some('.'),
            '\u{e000}'..='\u{f8ff}' => None,
            c if c.is_control() => None,
            c => Some(c),
        })
        .collect();
    let s = s.trim();
    if s.is_empty() { name.to_string() } else { s.to_string() }
}

/// The date a folder name starts with.
#[derive(Debug, PartialEq, Eq)]
pub struct Prefix<'a> {
    pub year: i32,
    pub month: u8,
    /// `2024-03` or `2024-03-15`, not `24-03-15`
    pub full: bool,
    /// with dashes, the way folders of trips are meant to be named; `2024.03.15` is anything
    pub dashed: bool,
    /// what follows the date
    pub rest: &'a str,
}

/// Reads `YYYY-MM-DD Title`, `YYYY-MM Title` and the older `YY-MM-DD Title`; `-`, `.` and `_` separate the numbers.
pub fn date_prefix(name: &str) -> Option<Prefix<'_>> {
    let b = name.as_bytes();
    let n = run(b, 0);
    let sep = |i: usize| b.get(i).is_some_and(|c| b"-._".contains(c));
    let two = |i: usize, max: u32| (sep(i) && run(b, i + 1) == 2).then(|| number(&b[i + 1..i + 3])).filter(|v| (1..=max).contains(v));
    let (year, full) = match n {
        4 => (number(&b[..4]) as i32, true),
        2 => (2000 + number(&b[..2]) as i32, false),
        _ => return None,
    };
    if !(1950..2040).contains(&year) {
        return None;
    }
    let month = two(n, 12)?;
    let end = match two(n + 3, 31) {
        Some(_) => n + 6,
        None if full && !(sep(n + 3) && b.get(n + 4).is_some_and(u8::is_ascii_digit)) => n + 3,
        None => return None,
    };
    let rest = name[end..].trim_start_matches(|c: char| c.is_whitespace() || "-–—_.,".contains(c));
    Some(Prefix { year, month: month as u8, full, dashed: name[..end].bytes().all(|c| c == b'-' || c.is_ascii_digit()), rest })
}

fn run(b: &[u8], from: usize) -> usize {
    b.iter().skip(from).take_while(|c| c.is_ascii_digit()).count()
}

fn number(b: &[u8]) -> u32 {
    b.iter().fold(0, |n, c| n.saturating_mul(10).saturating_add((c.wrapping_sub(b'0')) as u32))
}

/// All years a name mentions, in its order: `2024`, `15.10.2023`, `23/25` (also `23-25`), `07-08-12 …`.
pub fn years(name: &str) -> Vec<i32> {
    if let Some(p) = date_prefix(name) {
        return vec![p.year];
    }
    let s = display(name);
    let b = s.as_bytes();
    let mut found = Vec::new();
    let mut short: Vec<(usize, usize, i32)> = Vec::new();
    let mut i = 0;
    while i < b.len() {
        let n = run(b, i);
        if n == 4 {
            let y = number(&b[i..i + 4]) as i32;
            if (1950..2040).contains(&y) {
                found.push(y);
            }
        } else if n == 2 {
            short.push((i, i + 2, number(&b[i..i + 2]) as i32));
        }
        i += n.max(1);
    }
    if found.is_empty() {
        // a pair such as 23/25, but neither a date (15/08/23), nor days of a month (10-12 мая), nor a school class (10-11)
        let days = words(&s).iter().any(|w| month_word(w).is_some());
        let pair = short.windows(2).find(|w| {
            let (a, z) = (w[0], w[1]);
            let free = |i: Option<usize>| !i.and_then(|i| b.get(i)).is_some_and(|c| b"/-.:".contains(c) || c.is_ascii_digit());
            !days && z.0 == a.1 + 1 && (b[a.1] == b'/' && a.2 >= 10 || b[a.1] == b'-' && a.2 >= 15) && a.2 < z.2 && z.2 < 40
                && free(a.0.checked_sub(1)) && free(Some(z.1))
        });
        if let Some(w) = pair {
            found = vec![2000 + w[0].2, 2000 + w[1].2];
        }
    }
    found
}

/// The last year of a name: a folder for several trips stands where its newest one does.
pub fn year(name: &str) -> Option<i32> {
    years(name).into_iter().max()
}

/// `Trip 2024`, but not `2024` or `Trip`: this is how folders of trips look.
pub fn year_and_words(name: &str) -> bool {
    year(name).is_some() && has_words(date_prefix(name).map_or(name, |p| p.rest))
}

/// The stricter form that tells a section with trips from an archive: `07-08-12 Party` does not count.
pub fn looks_like_trip(name: &str) -> bool {
    year_and_words(name) && date_prefix(name).is_none_or(|p| p.full)
}

/// Something besides numbers and names of months.
pub fn has_words(name: &str) -> bool {
    words(&stem(name)).iter().any(|w| w.chars().count() > 1 && w.chars().all(char::is_alphabetic) && month_word(w).is_none())
}

/// Lowercase runs of letters or of digits.
pub fn words(s: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let mut last = 0;
    for c in kinds::key(s).chars() {
        let class = if c.is_ascii_digit() { 1 } else if c.is_alphanumeric() { 2 } else { 0 };
        if class != 0 {
            if class != last {
                out.push(String::new());
            }
            if let Some(w) = out.last_mut() {
                w.push(if c == 'ё' { 'е' } else { c });
            }
        }
        last = class;
    }
    out
}

fn stem(name: &str) -> String {
    let s = display(name);
    if kinds::is_library(&s) { kinds::split_ext(&s).0.trim().to_string() } else { s }
}

/// The name for the screen: no `.fcpbundle`, no date in front when words follow it.
pub fn title(name: &str) -> String {
    let s = stem(name);
    match date_prefix(&s) {
        Some(p) if has_words(p.rest) => p.rest.to_string(),
        _ => s,
    }
}

const MONTH_FORMS: [(&str, &[&str]); 23] = [
    ("январ", &["ь", "я", "е", "ю", "ем"]), ("феврал", &["ь", "я", "е", "ю", "ем"]), ("март", &["", "а", "е", "у", "ом"]),
    ("апрел", &["ь", "я", "е", "ю", "ем"]), ("ма", &["й", "я", "е", "ю", "ем"]), ("июн", &["ь", "я", "е", "ю", "ем"]),
    ("июл", &["ь", "я", "е", "ю", "ем"]), ("август", &["", "а", "е", "у", "ом"]), ("сентябр", &["ь", "я", "е", "ю", "ем"]),
    ("октябр", &["ь", "я", "е", "ю", "ем"]), ("ноябр", &["ь", "я", "е", "ю", "ем"]), ("декабр", &["ь", "я", "е", "ю", "ем"]),
    ("jan", &["", "uary"]), ("feb", &["", "ruary"]), ("mar", &["", "ch"]), ("apr", &["", "il"]), ("may", &[""]),
    ("jun", &["", "e"]), ("jul", &["", "y"]), ("aug", &["", "ust"]), ("sep", &["", "t", "tember"]), ("oct", &["", "ober"]),
    ("nov", &["", "ember"]),
];
const MONTH_SHORT: [(&str, u8); 13] = [
    ("янв", 1), ("фев", 2), ("апр", 4), ("июн", 6), ("июл", 7), ("авг", 8), ("сен", 9), ("сент", 9), ("окт", 10), ("ноя", 11),
    ("нояб", 11), ("дек", 12), ("dec", 12),
];

/// `августа` -> 8, `Aug` -> 8. Expects lowercase.
pub fn month_word(w: &str) -> Option<u8> {
    if w == "december" {
        return Some(12);
    }
    let long = MONTH_FORMS.iter().position(|(s, ends)| w.strip_prefix(s).is_some_and(|e| ends.contains(&e)));
    long.map(|i| (i % 12 + 1) as u8).or_else(|| MONTH_SHORT.iter().find(|(s, _)| *s == w).map(|(_, m)| *m))
}

/// The month a folder name tells: a date in front, `15.10.2023`, or a word.
pub fn month(name: &str) -> Option<u8> {
    if let Some(p) = date_prefix(name) {
        return Some(p.month);
    }
    let s = stem(name);
    let w = words(&s);
    if let Some(m) = w.iter().find_map(|w| month_word(w)) {
        return Some(m);
    }
    s.split(|c: char| !c.is_ascii_digit() && c != '.').find_map(|t| {
        let p: Vec<&str> = t.split('.').filter(|p| !p.is_empty()).collect();
        match p[..] {
            [d, m, y] if d.len() <= 2 && y.len() == 4 => m.parse().ok().filter(|m| (1..=12).contains(m)),
            _ => None,
        }
    })
}

/// The date phones and drones put into file names: `IMG_20240315_…`, `DJI_20240315120000_…`, `2024-03-15 08.01.23`.
pub fn file_date(name: &str) -> Option<(i32, u8, u8)> {
    let b = name.as_bytes();
    let mut i = 0;
    while i < b.len() {
        let n = run(b, i);
        if n == 0 {
            i += 1;
            continue;
        }
        let ymd = if matches!(n, 8 | 12 | 14 | 17) {
            valid(number(&b[i..i + 4]), number(&b[i + 4..i + 6]), number(&b[i + 6..i + 8]))
        } else if n == 4 && b.get(i + 4).is_some_and(|c| b"-._".contains(c)) && run(b, i + 5) == 2 && b.get(i + 7) == b.get(i + 4) && run(b, i + 8) == 2 {
            valid(number(&b[i..i + 4]), number(&b[i + 5..i + 7]), number(&b[i + 8..i + 10]))
        } else {
            None
        };
        if ymd.is_some() {
            return ymd;
        }
        i += n;
    }
    None
}

fn valid(y: u32, m: u32, d: u32) -> Option<(i32, u8, u8)> {
    ((1990..2040).contains(&y) && (1..=12).contains(&m) && (1..=31).contains(&d)).then_some((y as i32, m as u8, d as u8))
}

/// Year and month of a unix time.
pub fn civil(time: i64) -> (i32, u8) {
    // days to civil date, Howard Hinnant's algorithm
    let z = time.div_euclid(86_400).clamp(-1_000_000, 100_000_000) + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    ((yoe + era * 400 + i64::from(m <= 2)) as i32, m as u8)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_years() {
        for (n, y) in [
            ("Озеро 2024", Some(2024)),
            ("Горы 23\u{f022}25", Some(2025)),
            ("Горы 2023-2025", Some(2025)),
            ("Поход.fcpbundle", None),
            ("2024-03-15 Озеро", Some(2024)),
            ("2024-03 Озеро", Some(2024)),
            ("07-08-12 - праздник", Some(2007)),
            ("Осень 16.11.2011г", Some(2011)),
            ("Матч 3-2", None),
            ("Счёт 21-15", None),
            ("Озеро 23-25 мая", None),
            ("Школа 10-11 класс", None),
            ("Горы 23-25", Some(2025)),
            ("Дом 15/08/23", None),
            ("Expo2020", Some(2020)),
            ("IMG 20240315", None),
            ("1080", None),
            ("", None),
        ] {
            assert_eq!(year(n), y, "{n}");
        }
        assert_eq!(years("Горы 23/25"), [2023, 2025]);
    }

    #[test]
    fn reads_prefixes() {
        assert_eq!(date_prefix("2024-03-15 Озеро"), Some(Prefix { year: 2024, month: 3, full: true, dashed: true, rest: "Озеро" }));
        assert_eq!(date_prefix("2024-03 Озеро").map(|p| p.rest), Some("Озеро"));
        assert_eq!(date_prefix("2007.07.17 ДР").map(|p| (p.month, p.dashed)), Some((7, false)));
        assert_eq!(date_prefix("07-07-30 День").map(|p| (p.year, p.full)), Some((2007, false)));
        for n in ["2024-13-15 a", "2024-03-150", "2024 Озеро", "24-03 Озеро", "Озеро 2024-03-15", "2024-0ы", "2024-"] {
            assert_eq!(date_prefix(n), None, "{n}");
        }
    }

    #[test]
    fn reads_months() {
        for (n, m) in [
            ("Озеро май 2022", Some(5)),
            ("Озеро августа 2022", Some(8)),
            ("Lake Aug 2022", Some(8)),
            ("Lake december", Some(12)),
            ("Мартин 2013", None),
            ("Маша", None),
            ("Осень 16.11.2011г", Some(11)),
            ("8.06.2023", Some(6)),
            ("2024-03 Озеро", Some(3)),
            ("Озеро 2022", None),
        ] {
            assert_eq!(month(n), m, "{n}");
        }
        for (i, m) in MONTHS.iter().enumerate() {
            assert_eq!(month_word(m), Some(i as u8 + 1));
        }
    }

    #[test]
    fn titles() {
        assert_eq!(title("Озеро 2024.fcpbundle"), "Озеро 2024");
        assert_eq!(title("Photos Library.photoslibrary"), "Photos Library");
        assert_eq!(title("Озеро (весь) .fcpbundle"), "Озеро (весь)");
        assert_eq!(title("2024-03-15 Озеро"), "Озеро");
        assert_eq!(title("07-08-12 - праздник"), "праздник");
        assert_eq!(title("2009-07 (июл)"), "2009-07 (июл)");
        assert_eq!(title("2011-12-28"), "2011-12-28");
        assert_eq!(title("Горы 23\u{f022}25"), "Горы 23/25");
        assert_eq!(title("\u{92}Озеро\u{f028}"), "Озеро");
        assert_eq!(title("чаи\u{306}"), "чай");
        assert!(year_and_words("Озеро 2024.fcpbundle") && !year_and_words("2024") && !year_and_words("Май 2024") && !year_and_words("Озеро"));
        assert!(!year_and_words("2024.fcpbundle"));
        assert!(year_and_words("07-08-12 праздник") && !looks_like_trip("07-08-12 праздник") && looks_like_trip("2024-03 Озеро"));
    }

    #[test]
    fn file_dates() {
        for (n, d) in [
            ("IMG_20240315_101010.jpg", Some((2024, 3, 15))),
            ("DJI_20240315120000_0001_D.MP4", Some((2024, 3, 15))),
            ("PXL_20231004_190018007.TS.mp4", Some((2023, 10, 4))),
            ("2023-10-17 08.01.23.mp4", Some((2023, 10, 17))),
            ("Снимок экрана 2025-06-13 в 19.10.png", Some((2025, 6, 13))),
            ("DJI_0001.MP4", None),
            ("1696800000000.jpg", None),
            ("20241315.jpg", None),
            ("IMG_99999999.jpg", None),
            ("2023-10", None),
        ] {
            assert_eq!(file_date(n), d, "{n}");
        }
    }

    #[test]
    fn unix_time() {
        assert_eq!(civil(0), (1970, 1));
        assert_eq!(civil(1_710_460_800), (2024, 3));
        assert_eq!(civil(1_709_164_800), (2024, 2));
        assert_eq!(civil(-1), (1969, 12));
        let _ = (civil(i64::MAX), civil(i64::MIN));
    }
}
