//! Finds folders by what was said: any Russian ending, spoken years, small mistakes of speech recognition.
use crate::names;

/// A folder that can be found.
#[derive(Clone, Debug, Default)]
pub struct Doc {
    /// [crate::kinds::key] of the path
    pub key: String,
    pub film: bool,
    depth: usize,
    /// words in the name
    len: usize,
    year: i32,
    own: Vec<Token>,
    parents: Vec<Token>,
}

#[derive(Clone, Debug, PartialEq)]
enum Token {
    Number(u32),
    Word { word: String, stem: String },
}

impl Doc {
    /// `extra` is said about the folder besides its name (the month and the year of a film).
    pub fn new(key: String, name: &str, extra: &str, year: Option<i32>, parents: &[String], film: bool) -> Doc {
        let mut own = tokens(name);
        let len = own.len();
        let more = tokens(extra).into_iter().chain(names::years(name).into_iter().chain(year).map(|y| Token::Number(y as u32)));
        for t in more {
            if !own.contains(&t) {
                own.push(t);
            }
        }
        let parents: Vec<Token> = parents.iter().flat_map(|p| tokens(p)).collect();
        Doc { depth: key.matches('/').count(), key, film, len, year: year.unwrap_or(0), own, parents }
    }
}

/// Said to the television rather than about a folder. They count when nothing else was said, except the commands.
const COMMANDS: &[&str] = &[
    "покажи", "покажите", "показать", "открой", "откройте", "открыть", "найди", "найдите", "найти", "включи", "включите", "включить",
    "поставь", "запусти", "хочу", "хотим", "посмотреть", "посмотрим", "давай", "давайте", "дай", "мне", "нам", "пожалуйста", "где",
    "как", "мы", "я", "из", "с", "со", "в", "во", "на", "от", "о", "об", "про", "для", "у", "к", "и", "за", "по", "ну", "а", "был", "были",
    "ездили", "летали", "show", "open", "find", "play", "me", "the", "a", "of", "from", "in", "to", "please", "and",
];
const EXTRAS: &[&str] = &[
    "фото", "фотки", "фоток", "фотку", "фотография", "фотографии", "фотографию", "фотографий", "видео", "видосы", "ролик", "ролики",
    "фильм", "фильмы", "кино", "снимки", "альбом", "альбомы", "папка", "папку", "папки", "наш", "наша", "наше", "наши", "нашу", "нашей",
    "нашего", "наших", "поездка", "поездку", "поездки", "отпуск", "отпуска", "отдых", "photo", "photos", "video", "videos", "our", "my",
    "trip", "folder", "год", "года", "году",
];
const ENDINGS: &[&str] = &[
    "иями", "ями", "ами", "ому", "ему", "ого", "его", "ыми", "ими", "иях", "ях", "ах", "ов", "ев", "ей", "ой", "ый", "ий", "ая", "яя", "ое",
    "ее", "ую", "юю", "ом", "ем", "ам", "ям", "ых", "их", "ью", "ы", "и", "а", "я", "о", "е", "у", "ю", "ь", "й",
];

/// Paths of the best folders, best first.
pub fn search<'a>(docs: &'a [Doc], query: &str, limit: usize) -> Vec<&'a str> {
    let all = tokens(query);
    let said = |t: &Token, list: &[&str]| matches!(t, Token::Word { word, .. } if list.contains(&word.as_str()));
    let mut need: Vec<&Token> = Vec::new();
    for (i, t) in all.iter().enumerate() {
        // "год" is an extra word after a number only: "Новый год" is a name
        let year_word = matches!(t, Token::Word { word, .. } if word.starts_with("год") || word == "лет");
        let after_number = i > 0 && matches!(all[i - 1], Token::Number(_));
        if !said(t, COMMANDS) && if year_word { !after_number } else { !said(t, EXTRAS) } {
            need.push(t);
        }
    }
    if need.is_empty() {
        need = all.iter().filter(|t| !said(t, COMMANDS)).collect();
    }
    if need.is_empty() {
        return Vec::new();
    }
    let has_words = need.iter().any(|t| matches!(t, Token::Word { .. }));

    let mut hits: Vec<(usize, f32, &Doc)> = Vec::new();
    for d in docs {
        let (mut sum, mut found, mut own, mut words) = (0.0, 0, false, false);
        let mut scores: Vec<(f32, bool)> = need.iter().map(|t| score(t, d)).collect();
        // "стенд ап" for "StandUp"
        for i in 1..need.len() {
            if let (Token::Word { word: a, .. }, Token::Word { word: b, .. }) = (need[i - 1], need[i]) {
                let joined = score_joined(&format!("{a}{b}"), d);
                for j in [i - 1, i] {
                    if joined.0 > scores[j].0 {
                        scores[j] = joined;
                    }
                }
            }
        }
        for (t, (s, mine)) in need.iter().zip(scores) {
            if s > 0.0 {
                found += 1;
                sum += s;
                own |= mine;
                words |= matches!(t, Token::Word { .. });
            }
        }
        if own && (words || !has_words) && found * 2 >= need.len() {
            // of equal matches: films, then folders nearer to the root, then shorter names
            let bonus = if d.film { 0.12 } else { 0.0 } - 0.02 * d.depth as f32 - 0.01 * d.len.min(10) as f32;
            hits.push((found, sum / need.len() as f32 + bonus, d));
        }
    }
    let Some(most) = hits.iter().map(|h| h.0).max() else { return Vec::new() };
    hits.retain(|h| h.0 == most);
    let best = hits.iter().map(|h| h.1).fold(f32::MIN, f32::max);
    hits.retain(|h| h.1 > best - 0.35);
    // of equal ones the newest first; rounded, because sums of fractions are never quite equal
    let points = |s: f32| (s * 1000.0).round() as i32;
    hits.sort_by(|a, b| points(b.1).cmp(&points(a.1)).then(b.2.year.cmp(&a.2.year)).then_with(|| crate::kinds::natural(&a.2.key, &b.2.key)));
    // a folder already shows what is in it
    let inside = |d: &Doc| hits.iter().any(|h| d.key.len() > h.2.key.len() && d.key.starts_with(&h.2.key) && d.key.as_bytes()[h.2.key.len()] == b'/');
    hits.iter().filter(|h| !inside(h.2)).take(limit).map(|h| h.2.key.as_str()).collect()
}

/// How well a folder answers one word, and whether by its own name.
fn score(t: &Token, d: &Doc) -> (f32, bool) {
    score_by(|o| same(t, o), d)
}

/// The same for two words said as one: the whole has to fit, not its beginning.
fn score_joined(said: &str, d: &Doc) -> (f32, bool) {
    let said = latin(said);
    let near = |o: &Token| matches!(o, Token::Word { word, .. } if said.len() >= 5 && distance(&said, &latin(word), 1) <= 1);
    score_by(|o| if near(o) { 0.9 } else { 0.0 }, d)
}

fn score_by(rate: impl Fn(&Token) -> f32, d: &Doc) -> (f32, bool) {
    let best = |list: &[Token]| list.iter().map(&rate).fold(0.0, f32::max);
    let (own, parent) = (best(&d.own), best(&d.parents) * 0.75);
    if own >= parent { (own, own > 0.0) } else { (parent, false) }
}

fn same(said: &Token, named: &Token) -> f32 {
    match (said, named) {
        (Token::Number(a), Token::Number(b)) => {
            let year = |short: u32, full: u32| short < 100 && (full == 2000 + short || (short >= 50 && full == 1900 + short));
            if a == b || year(*a, *b) { 1.0 } else { 0.0 }
        }
        (Token::Word { word: a, stem: x }, Token::Word { word: b, stem: y }) => {
            if a == b {
                return 1.0;
            }
            if a.is_ascii() == b.is_ascii() {
                return alike(x, y);
            }
            if latin(a) == latin(b) {
                return 0.97;
            }
            let (x, y) = (latin(x), latin(y));
            // sounds that differ between languages: "стендап" and "standup"
            alike(&x, &y).max(if x.len() >= 7 && distance(&x, &y, 2) <= 2 { 0.6 } else { 0.0 }) * 0.98
        }
        _ => 0.0,
    }
}

fn alike(x: &str, y: &str) -> f32 {
    if x == y {
        return 0.95;
    }
    let (n, m) = (x.chars().count(), y.chars().count());
    let (short, long) = (n.min(m), n.max(m));
    if x.starts_with(y) || y.starts_with(x) {
        // "ир" of "Ира" for "Ириша", but not one letter for everything
        return match (short, long - short) {
            (4.., 0..=4) => 0.8,
            (3, 1..=2) => 0.7,
            (2, 1..=2) => 0.6,
            _ => 0.0,
        };
    }
    let slips = match short {
        8.. => 2,
        5.. => 1,
        4 if x.chars().next() == y.chars().next() => 1,
        _ => return 0.0,
    };
    match distance(x, y, slips) {
        1 => 0.7,
        2 if slips == 2 => 0.55,
        _ => 0.0,
    }
}

/// Damerau-Levenshtein distance (swapped neighbours are one mistake); anything over `max` is `max + 1`.
fn distance(a: &str, b: &str, max: usize) -> usize {
    let (a, b): (Vec<char>, Vec<char>) = (a.chars().take(64).collect(), b.chars().take(64).collect());
    if a.len().abs_diff(b.len()) > max {
        return max + 1;
    }
    let mut before: Vec<usize> = Vec::new();
    let mut last: Vec<usize> = (0..=b.len()).collect();
    for i in 1..=a.len() {
        let mut row = vec![i; b.len() + 1];
        for j in 1..=b.len() {
            row[j] = (last[j] + 1).min(row[j - 1] + 1).min(last[j - 1] + usize::from(a[i - 1] != b[j - 1]));
            if i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1] {
                row[j] = row[j].min(before[j - 2] + 1);
            }
        }
        before = std::mem::replace(&mut last, row);
    }
    last[b.len()].min(max + 1)
}

fn latin(s: &str) -> String {
    let mut out = String::new();
    for c in s.chars() {
        out.push_str(match c {
            'а' => "a", 'б' => "b", 'в' => "v", 'г' => "g", 'д' => "d", 'е' | 'э' => "e", 'ж' => "zh", 'з' => "z", 'и' | 'й' | 'ы' | 'y' => "i",
            'к' | 'c' | 'q' => "k", 'л' => "l", 'м' => "m", 'н' => "n", 'о' => "o", 'п' => "p", 'р' => "r", 'с' => "s", 'т' => "t", 'у' | 'w' => "u",
            'ф' => "f", 'х' => "h", 'ц' => "ts", 'ч' => "ch", 'ш' | 'щ' => "sh", 'ю' => "iu", 'я' => "ia", 'x' => "ks", 'ь' | 'ъ' => "",
            c => {
                out.push(c);
                continue;
            }
        });
    }
    out
}

fn word(word: String) -> Token {
    let n = word.chars().count();
    let stem = ENDINGS
        .iter()
        .find_map(|e| {
            let rest = word.strip_suffix(e)?;
            let left = n - e.chars().count();
            (left >= 3 || (left == 2 && n == 3)).then(|| rest.to_string())
        })
        .unwrap_or_else(|| word.clone());
    Token::Word { word, stem }
}

fn tokens(text: &str) -> Vec<Token> {
    let words = names::words(&names::display(text));
    let mut out = Vec::new();
    let mut i = 0;
    while i < words.len() {
        let w = words[i].as_str();
        let next = words.get(i + 1).map_or("", String::as_str);
        if let Some((n, used)) = number(&words[i..]) {
            out.push(Token::Number(n));
            i += used;
            // "2023-й", "23го"
            if matches!(words.get(i).map(String::as_str), Some("й" | "го" | "ый" | "ой" | "ий" | "м" | "ом" | "г" | "th")) && w.starts_with(|c: char| c.is_ascii_digit()) {
                i += 1;
            }
            continue;
        }
        let (full, used): (&[&str], usize) = match (w, next) {
            ("д", "р") => (&["день", "рождения"], 2),
            ("др" | "днюха" | "днюху", _) => (&["день", "рождения"], 1),
            ("н", "г") => (&["новый", "год"], 2),
            ("нг", _) => (&["новый", "год"], 1),
            ("дня" | "дню" | "днем" | "дне", _) => (&["день"], 1),
            ("петербург" | "петербурга" | "петербурге" | "петербургу" | "спб", _) => (&["питер"], 1),
            ("санкт", _) => (&[], 1),
            ("standup", _) => (&["стендап"], 1),
            ("stand", "up") => (&["стендап"], 2),
            _ => (&[], 0),
        };
        if used == 0 {
            out.push(word(w.to_string()));
        } else {
            out.extend(full.iter().map(|w| word(w.to_string())));
        }
        i += used.max(1);
    }
    out
}

/// A number at the start of `words`, in digits or spoken ("две тысячи двадцать третьего"), and how many words it took.
fn number(words: &[String]) -> Option<(u32, usize)> {
    let first = words.first()?;
    if first.starts_with(|c: char| c.is_ascii_digit()) {
        let n = first.parse().unwrap_or(u32::MAX);
        // "20 23" for 2023
        let next = words.get(1).filter(|w| n == 20 && w.len() == 2).and_then(|w| w.parse::<u32>().ok());
        return Some(next.map_or((n, 1), |m| (2000 + m, 2)));
    }
    let (mut total, mut part, mut used) = (0, None::<u32>, 0);
    for w in words {
        if w.starts_with("тысяч") {
            if total > 0 {
                break;
            }
            total = part.take().unwrap_or(1) * 1000;
            used += 1;
            continue;
        }
        let Some((n, last)) = spoken(w) else { break };
        part = match part {
            None => Some(n),
            Some(p) if p >= 20 && p % 10 == 0 && n < 10 && n > 0 => Some(p + n),
            Some(_) => break,
        };
        used += 1;
        if last {
            break;
        }
    }
    (used > 0).then(|| (total + part.unwrap_or(0), used))
}

/// The value of a spoken number and whether it ends there ("третий").
fn spoken(w: &str) -> Option<(u32, bool)> {
    const EXACT: &[(&str, u32)] = &[
        ("ноль", 0), ("один", 1), ("одна", 1), ("два", 2), ("две", 2), ("три", 3), ("четыре", 4), ("пять", 5), ("шесть", 6), ("семь", 7),
        ("восемь", 8), ("девять", 9), ("десять", 10), ("двадцать", 20), ("двадцати", 20), ("тридцать", 30),
    ];
    const ORDINAL: &[(&str, u32)] = &[
        ("перв", 1), ("втор", 2), ("трет", 3), ("четверт", 4), ("пят", 5), ("шест", 6), ("седьм", 7), ("восьм", 8), ("девят", 9),
        ("десят", 10), ("двадцат", 20), ("тридцат", 30),
    ];
    const TEENS: &[&str] = &["один", "две", "три", "четыр", "пят", "шест", "сем", "восем", "девят"];
    const LAST: &[&str] = &["ый", "ой", "ий", "ого", "его", "ьего", "ом", "ем", "ьем", "ому", "ему", "ьему", "ая", "ья", "ую", "ью", "ое", "ье"];
    if let Some((_, n)) = EXACT.iter().find(|(e, _)| *e == w) {
        return Some((*n, false));
    }
    if let Some((i, end)) = TEENS.iter().enumerate().find_map(|(i, t)| Some((i, w.strip_prefix(t)?.strip_prefix("надцат")?))) {
        return (end == "ь" || end == "и" || LAST.contains(&end)).then_some((11 + i as u32, end != "ь"));
    }
    ORDINAL.iter().find_map(|(s, n)| LAST.contains(&w.strip_prefix(s)?).then_some((*n, true)))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn docs() -> Vec<Doc> {
        let trip = |name: &str, extra: &str, year| Doc::new(format!("/m/поездки/{}", crate::kinds::key(name)), name, extra, year, &["Поездки".into()], true);
        let other = |path: &str| {
            let mut p: Vec<String> = path.split('/').skip(2).map(String::from).collect();
            let name = p.pop().unwrap_or_default();
            Doc::new(crate::kinds::key(path), &name, "", None, &p, false)
        };
        vec![
            trip("Исландия 2026", "апрель 2026", Some(2026)),
            trip("Исландия 2023", "октябрь 2023", Some(2023)),
            trip("Мадагаскар 23/25", "2023–2025", Some(2025)),
            trip("Перу 2022", "", Some(2022)),
            trip("Шотландия август 2022", "август 2022", Some(2022)),
            trip("Сочи", "", Some(2014)),
            trip("Новая Зеландия. Острова", "2019", Some(2019)),
            other("/m/Поездки"),
            other("/m/Поездки/Перу 2022/Перу 2022.fcpbundle"),
            other("/m/Поездки/Перу 2022/Перу 2022.fcpbundle/Лима"),
            other("/m/Праздники/Д.р. Маруси 5 лет"),
            other("/m/Праздники/ДР Маруси 10 лет 2015"),
            other("/m/Праздники/Новый год 2014"),
            other("/m/Праздники/Н.г. в школе 28.12.2010г"),
            other("/m/Праздники/07-08-12 - крещение Пети"),
            other("/m/Праздники/Лето 2014 и дача"),
            other("/m/Наша семья/Фото/2008"),
            other("/m/Наша семья/Видео/2008"),
            other("/m/StandUp"),
            other("/m/HandMade"),
            other("/m/HandMade/2023"),
        ]
    }

    fn first(q: &str) -> String {
        search(&docs(), q, 20).first().map_or(String::new(), |p| p.trim_start_matches("/m/").to_string())
    }

    #[test]
    fn finds_what_was_said() {
        let cases = [
            ("исландия", "поездки/исландия 2026"),
            ("покажи Исландию 2026", "поездки/исландия 2026"),
            ("исландия двадцать третий", "поездки/исландия 2023"),
            ("Исландия две тысячи двадцать шестого года", "поездки/исландия 2026"),
            ("фото из исландии 23", "поездки/исландия 2023"),
            ("исландия 2023-й год", "поездки/исландия 2023"),
            ("исландия апрель", "поездки/исландия 2026"),
            ("в исландии в октябре", "поездки/исландия 2023"),
            ("мадагаскар двадцать третьего", "поездки/мадагаскар 23/25"),
            ("мадагаскаром 25", "поездки/мадагаскар 23/25"),
            ("включи видео с мадагаскара", "поездки/мадагаскар 23/25"),
            ("перу", "поездки/перу 2022"),
            ("поездка в перу", "поездки/перу 2022"),
            ("лима", "поездки/перу 2022/перу 2022.fcpbundle/лима"),
            ("шотландию", "поездки/шотландия август 2022"),
            ("шотланцию", "поездки/шотландия август 2022"),
            ("август двадцать второго", "поездки/шотландия август 2022"),
            ("новую зеландию", "поездки/новая зеландия. острова"),
            ("острова", "поездки/новая зеландия. острова"),
            ("сочи", "поездки/сочи"),
            ("из сочей", "поездки/сочи"),
            ("наши поездки", "поездки"),
            ("день рождения маруси пять лет", "праздники/д.р. маруси 5 лет"),
            ("день рождения маруси десять лет", "праздники/др маруси 10 лет 2015"),
            ("др маруси 2015", "праздники/др маруси 10 лет 2015"),
            ("новый год две тысячи четырнадцатый", "праздники/новый год 2014"),
            ("на новый год в школу", "праздники/н.г. в школе 28.12.2010г"),
            ("крещение", "праздники/07-08-12 - крещение пети"),
            ("крещение 2007", "праздники/07-08-12 - крещение пети"),
            ("лето четырнадцатого года", "праздники/лето 2014 и дача"),
            ("на даче", "праздники/лето 2014 и дача"),
            ("семья 2008", "наша семья/видео/2008"),
            ("хендмейд", ""),
            ("хандмаде двадцать третий", "handmade/2023"),
            ("hand made", "handmade"),
            ("hand made 23", "handmade/2023"),
            ("стенд ап", "standup"),
            ("стендапы", "standup"),
            ("исландия июль", "поездки/исландия 2026"),
            ("iceland", ""),
            ("покажи", ""),
            ("", ""),
        ];
        let wrong: Vec<_> = cases.iter().filter(|(q, a)| first(q) != *a).map(|(q, a)| (q, a, first(q))).collect();
        assert!(wrong.is_empty(), "{} of {}: {wrong:#?}", wrong.len(), cases.len());
    }

    #[test]
    fn one_hit_opens_at_once() {
        assert_eq!(search(&docs(), "перу", 20).len(), 1);
        assert_eq!(search(&docs(), "исландия", 20).len(), 2);
        assert_eq!(search(&docs(), "перу 2019", 20), ["/m/поездки/перу 2022"]);
        assert!(search(&docs(), "париж 2022", 20).is_empty());
        assert_eq!(search(&docs(), "двадцать второй год", 20).len(), 2);
    }

    #[test]
    fn numbers() {
        let n = |s: &str| tokens(s);
        assert_eq!(n("две тысячи двадцать третьего"), [Token::Number(2023)]);
        assert_eq!(n("тысяча"), [Token::Number(1000)]);
        assert_eq!(n("двадцать двадцать"), [Token::Number(20), Token::Number(20)]);
        assert_eq!(n("пятнадцатый"), [Token::Number(15)]);
        assert_eq!(n("20 23"), [Token::Number(2023)]);
        assert_eq!(n("99999999999999999999"), [Token::Number(u32::MAX)]);
        assert_eq!(n("тысяч тысяч тысяч").len(), 3);
        assert!(matches!(n("третьяковка")[..], [Token::Word { .. }]));
    }

    #[test]
    fn mistakes() {
        assert_eq!(distance("abcd", "abdc", 2), 1);
        assert_eq!(distance("abcd", "xyzw", 2), 3);
        assert_eq!(distance("", "", 1), 0);
        assert_eq!(latin("экспо"), latin("expo"));
    }
}
