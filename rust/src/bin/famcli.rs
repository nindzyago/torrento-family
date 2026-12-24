//! The core of Torrento Family on a command line: to look at a NAS the way the app sees it. Only reads.
use std::io::{BufRead, Write};
use std::path::PathBuf;
use std::process::{Command, ExitCode, Stdio};
use std::sync::Arc;
use std::time::Instant;

use familycore::dirfs::DirFs;
use familycore::fs::{join, Entry, Fs, FsError};
use familycore::library::Library;
use familycore::keyframe;
use familycore::preview;
use familycore::smb::{SmbConfig, SmbFs};
use serde_json::Value;

const HELP: &str = "\
famcli [--dir <folder>] [--share <name>] [--cache <folder>] <command>

  shares                    names of the shares
  ls <path>                 one folder
  tree <path> [depth]       folders below a folder, 2 deep unless told otherwise
  scan                      reads the whole library and prints films and folders
  album <path>              everything below a folder, the way the app orders it
  search <words>            what the voice search finds
  thumb <file> [out.jpg]    the small picture stored inside a photo
  still <video> [out]       one whole picture out of an MP4 or MOV, as a raw H.264 or H.265 stream
  read <file> [MiB]         speed of reading like the player does, 100 MiB unless told otherwise

Paths look like /Media/folder/file. The NAS is taken from FAMILY_NAS=smb://user@host[:port]/share, its password from
FAMILY_NAS_PASSWORD, or it is asked for. With --dir a local folder poses as the NAS. With --cache the library is kept
there, and album and search use it instead of reading everything again.";

type Fail = Box<dyn std::error::Error>;
type Out = std::io::BufWriter<std::io::StdoutLock<'static>>;

fn main() -> ExitCode {
    let mut out = std::io::BufWriter::new(std::io::stdout().lock());
    match run(&mut out).and_then(|_| Ok(out.flush()?)) {
        Ok(()) => ExitCode::SUCCESS,
        // the reader of our output has seen enough: famcli tree | head
        Err(e) if e.downcast_ref::<std::io::Error>().is_some_and(|e| e.kind() == std::io::ErrorKind::BrokenPipe) => {
            ExitCode::SUCCESS
        }
        Err(e) => {
            eprintln!("famcli: {e}");
            ExitCode::FAILURE
        }
    }
}

fn run(out: &mut Out) -> Result<(), Fail> {
    let (mut dir, mut share, mut cache) = (None, None, None);
    let mut words = Vec::new();
    let mut args = std::env::args().skip(1);
    while let Some(arg) = args.next() {
        let option = match arg.as_str() {
            "--dir" => &mut dir,
            "--share" => &mut share,
            "--cache" => &mut cache,
            "-h" | "--help" => {
                writeln!(out, "{HELP}")?;
                return Ok(());
            }
            _ => {
                words.push(arg);
                continue;
            }
        };
        *option = Some(args.next().ok_or(format!("{arg} needs a value"))?);
    }
    let words: Vec<&str> = words.iter().map(String::as_str).collect();
    let Some((&command, rest)) = words.split_first() else { return Err(HELP.into()) };
    let path = |i: usize| rest.get(i).copied().ok_or(format!("{command} needs a path, see --help"));
    // everything about the command line that can be wrong is found before anybody has to type a password
    let number = |i: usize, default: u64| match rest.get(i) {
        Some(s) => s.parse::<u64>().map_err(|_| format!("{s:?} is not a number")),
        None => Ok(default),
    };
    match command {
        "ls" | "album" | "thumb" | "still" => drop(path(0)?),
        "tree" | "read" => drop((path(0)?, number(1, 1)?)),
        "search" if rest.is_empty() => return Err("search for what?".into()),
        "shares" | "scan" | "search" => {}
        _ => return Err(format!("no command {command:?}, see --help").into()),
    }

    let (fs, main_share): (Arc<dyn Fs>, String) = match dir {
        Some(dir) => {
            let share = share.unwrap_or("Media".into());
            (Arc::new(DirFs::new(dir, &share)), share)
        }
        None => {
            let nas = std::env::var("FAMILY_NAS").map_err(|_| "set FAMILY_NAS or give --dir, see --help")?;
            let (mut config, in_url) = address(&nas)?;
            config.password = password(&config)?;
            (Arc::new(SmbFs::new(config)?), share.unwrap_or(in_url))
        }
    };
    let started = Instant::now();
    match command {
        "shares" => {
            for name in fs.check()? {
                writeln!(out, "{name}")?;
            }
        }
        "ls" => {
            for e in sorted(fs.list(path(0)?)?) {
                let size = if e.dir { "-".into() } else { e.size.to_string() };
                writeln!(out, "{size:>12}  {}  {}{}", date(e.mtime), e.name, if e.dir { "/" } else { "" })?;
            }
        }
        "tree" => tree(out, &*fs, path(0)?, number(1, 2)?, 0)?,
        "scan" => {
            let library = library(fs, &main_share, cache, true)?;
            print_library(out, &serde_json::from_str(&library.snapshot_json())?)?;
        }
        "album" => {
            let library = library(fs, &main_share, cache, false)?;
            let json = library.album_json(path(0)?, true)?.ok_or(FsError::NotFound)?;
            print_album(out, &serde_json::from_str(&json)?)?;
        }
        "search" => {
            let keep = cache.is_some();
            let library = library(fs, &main_share, cache, !keep)?;
            let found: Value = serde_json::from_str(&library.search_json(&rest.join(" ")))?;
            let hits = list(&found, "hits");
            for hit in hits {
                writeln!(out, "{}", line(hit))?;
            }
            if hits.is_empty() {
                writeln!(out, "nothing found{}", if keep { "; has scan been run with this --cache?" } else { "" })?;
            }
        }
        "thumb" => {
            let file = path(0)?;
            let size = fs.stat(file)?.size;
            let started = Instant::now();
            match preview::embedded(&*fs, file, size)? {
                None => writeln!(out, "no picture inside")?,
                Some(p) => {
                    let ms = started.elapsed().as_millis();
                    let (o, w, h, n) = (p.orientation, p.width, p.height, p.jpeg.len());
                    writeln!(out, "{n} bytes in {ms} ms, orientation {o}, full picture {w}x{h}")?;
                    if let Some(to) = rest.get(1) {
                        std::fs::write(to, &p.jpeg)?;
                    }
                }
            }
        }
        "still" => match keyframe::keyframe(&*fs, path(0)?)? {
            None => writeln!(out, "no picture for a plain decoder")?,
            Some(k) => {
                let (codec, w, h, turns, n) = (k.codec, k.width, k.height, k.turns, k.data.len());
                writeln!(out, "{codec:?} {w}x{h} shown {:?} turns {turns}, {n} bytes in {} ms", k.shown, started.elapsed().as_millis())?;
                if let Some(to) = rest.get(1) {
                    std::fs::write(to, [k.config, k.data].concat())?;
                }
            }
        },
        "read" => speed(out, &*fs, path(0)?, number(1, 100)?)?,
        _ => unreachable!("checked above"),
    }
    out.flush()?;
    eprintln!("{:.2} s", started.elapsed().as_secs_f64());
    Ok(())
}

/// `smb://user@host:445/share`; the password is not taken from here, it would end up in the history of the shell.
fn address(url: &str) -> Result<(SmbConfig, String), String> {
    let wrong = || "FAMILY_NAS has to look like smb://user@host/share".to_string();
    let rest = url.strip_prefix("smb://").ok_or_else(wrong)?;
    let (server, share) = rest.split_once('/').ok_or_else(wrong)?;
    let (user, host) = server.rsplit_once('@').unwrap_or(("", server));
    if user.contains(':') {
        return Err("put the password into FAMILY_NAS_PASSWORD, not into the address".into());
    }
    let (host, port) = match host.rsplit_once(':') {
        Some((h, p)) if !p.contains(']') => (h, p.parse().map_err(|_| wrong())?),
        _ => (host, 445),
    };
    let share = share.trim_matches('/');
    if host.is_empty() || share.is_empty() {
        return Err(wrong());
    }
    let config = SmbConfig { host: host.into(), port, user: user.into(), password: String::new() };
    Ok((config, share.into()))
}

fn password(config: &SmbConfig) -> Result<String, Fail> {
    if let Ok(password) = std::env::var("FAMILY_NAS_PASSWORD") {
        return Ok(password);
    }
    if config.user.is_empty() {
        return Ok(String::new());
    }
    let echo = |on: &str| {
        let status = Command::new("stty").arg(on).stdin(Stdio::inherit()).stderr(Stdio::null()).status();
        status.is_ok_and(|s| s.success())
    };
    eprint!("Password of {} on {}: ", config.user, config.host);
    if !echo("-echo") {
        return Err("no terminal to ask for the password, set FAMILY_NAS_PASSWORD".into());
    }
    let mut line = String::new();
    let read = std::io::stdin().lock().read_line(&mut line);
    echo("echo");
    eprintln!();
    read?;
    Ok(line.trim_end_matches(['\r', '\n']).to_string())
}

/// The library, read from the NAS now when `fresh` is set or nothing is kept.
fn library(fs: Arc<dyn Fs>, share: &str, cache: Option<String>, fresh: bool) -> Result<Library, Fail> {
    let library = Library::new(fs, share, cache.map(PathBuf::from));
    if fresh {
        library.refresh(&|done, total| eprint!("\r{done} of {total} albums "))?;
        eprintln!();
    }
    Ok(library)
}

/// `2024-03-15`, in universal time.
fn date(unix: i64) -> String {
    // days to a date in the proleptic Gregorian calendar, with years that begin in March
    let z = unix.div_euclid(86400) + 719_468;
    let era = z.div_euclid(146_097);
    let day = z.rem_euclid(146_097);
    let year = (day - day / 1460 + day / 36524 - day / 146_096) / 365;
    let rest = day - (365 * year + year / 4 - year / 100);
    let month = (5 * rest + 2) / 153;
    let (d, m) = (rest - (153 * month + 2) / 5 + 1, if month < 10 { month + 3 } else { month - 9 });
    format!("{:04}-{m:02}-{d:02}", era * 400 + year + i64::from(m <= 2))
}

fn sorted(mut entries: Vec<Entry>) -> Vec<Entry> {
    entries.sort_by(|a, b| (!a.dir, &a.name).cmp(&(!b.dir, &b.name)));
    entries
}

fn tree(out: &mut Out, fs: &dyn Fs, path: &str, depth: u64, level: usize) -> Result<(), Fail> {
    let entries = sorted(fs.list(path)?);
    for e in entries.iter().filter(|e| e.dir) {
        writeln!(out, "{}{}/", "  ".repeat(level), e.name)?;
        if depth > 1 {
            if let Err(e) = tree(out, fs, &join(path, &e.name), depth - 1, level + 1) {
                if e.is::<std::io::Error>() {
                    return Err(e);
                }
                writeln!(out, "{}! {e}", "  ".repeat(level + 1))?;
            }
        }
    }
    let (count, size) = entries.iter().filter(|e| !e.dir).fold((0, 0), |(n, s), e| (n + 1, s + e.size));
    if count > 0 {
        writeln!(out, "{}{count} files, {:.1} MB", "  ".repeat(level), size as f64 / 1e6)?;
    }
    Ok(())
}

fn list<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    v[key].as_array().map_or(&[], Vec::as_slice)
}

/// A film or a folder of the library as one line.
fn line(node: &Value) -> String {
    let number = |key: &str| match node[key].as_i64() {
        Some(n) if n >= 0 => n.to_string(),
        _ => "?".into(),
    };
    let year = node["y"].as_i64().map_or("    ".into(), |y| y.to_string());
    let text = |key: &str| node[key].as_str().unwrap_or("");
    let mut line = format!("{year} {:>6} photos {:>6} videos  {}", number("ph"), number("vi"), text("n"));
    if !text("d").is_empty() {
        line += &format!(" ({})", text("d"));
    }
    line + "  " + text("p")
}

fn print_library(out: &mut Out, library: &Value) -> Result<(), Fail> {
    for (title, key) in [("Films", "films"), ("Folders", "sections")] {
        let nodes = list(library, key);
        writeln!(out, "{title}: {}", nodes.len())?;
        for node in nodes {
            writeln!(out, "  {}", line(node))?;
        }
    }
    writeln!(out, "Links that lead nowhere: {}", library["broken"])?;
    Ok(())
}

fn print_album(out: &mut Out, album: &Value) -> Result<(), Fail> {
    writeln!(out, "{}", line(&album["node"]))?;
    for item in list(album, "items") {
        let text = |key: &str| item[key].as_str().unwrap_or("");
        write!(out, "{} {:>12}  {}", text("k"), item["s"].as_u64().unwrap_or(0), text("p"))?;
        for (key, what) in [("x", "light copy"), ("t", "poster")] {
            if !text(key).is_empty() {
                write!(out, "  [{what}]")?;
            }
        }
        match list(item, "v").len() {
            0 => writeln!(out)?,
            n => writeln!(out, "  [{n} parts]")?,
        }
    }
    Ok(())
}

/// Reads like a player: in small pieces from the start, then a jump into the middle.
fn speed(out: &mut Out, fs: &dyn Fs, path: &str, mib: u64) -> Result<(), Fail> {
    let started = Instant::now();
    let file = fs.open(path)?;
    let opened = started.elapsed();
    let mut buf = vec![0u8; 64 * 1024];
    let mut first = None;
    let mut done = 0u64;
    let limit = mib.saturating_mul(1 << 20);
    let reading = Instant::now();
    while done < limit {
        let n = file.read_at(done, &mut buf)?;
        if n == 0 {
            break;
        }
        first.get_or_insert_with(|| reading.elapsed());
        done += n as u64;
    }
    let time = reading.elapsed();
    let jump = Instant::now();
    file.read_at(file.size() / 2, &mut buf)?;
    writeln!(
        out,
        "{:.1} MB of {:.1} MB in {:.2} s = {:.1} MB/s; open {} ms, first bytes {} ms, a jump {} ms",
        done as f64 / 1e6,
        file.size() as f64 / 1e6,
        time.as_secs_f64(),
        done as f64 / 1e6 / time.as_secs_f64().max(1e-9),
        opened.as_millis(),
        first.unwrap_or_default().as_millis(),
        jump.elapsed().as_millis(),
    )?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dates() {
        assert_eq!(date(0), "1970-01-01");
        assert_eq!(date(951_782_400), "2000-02-29");
        assert_eq!(date(1_735_689_599), "2024-12-31");
        assert_eq!(date(-1), "1969-12-31");
    }

    #[test]
    fn addresses() {
        let ok = |url: &str| address(url).map(|(c, share)| (c.user, c.host, c.port, share)).unwrap();
        assert_eq!(ok("smb://ann@nas.local/Media"), ("ann".into(), "nas.local".into(), 445, "Media".into()));
        assert_eq!(ok("smb://10.0.0.5:1445/Media/"), ("".into(), "10.0.0.5".into(), 1445, "Media".into()));
        assert_eq!(ok("smb://ann@[fe80::1]/Media"), ("ann".into(), "[fe80::1]".into(), 445, "Media".into()));
        assert!(address("smb://ann:secret@nas/Media").is_err());
        assert!(address("smb://nas").is_err());
        assert!(address("nas/Media").is_err());
    }
}
