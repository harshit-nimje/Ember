//! Wire-compatible port of Lan.kt. shortcut: same plaintext protocol, until Android changes with it.
use p256::ecdsa::{signature::{Signer, Verifier}, Signature, SigningKey, VerifyingKey};
use p256::pkcs8::{DecodePrivateKey, DecodePublicKey, EncodePrivateKey, EncodePublicKey};
use rand_core::{OsRng, RngCore};
use std::fs::{self, File, OpenOptions};
use std::io::*;
use std::net::{Shutdown, SocketAddr, TcpStream};
use std::sync::atomic::AtomicU64;
use std::sync::Mutex;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

static CANCELLED: AtomicBool = AtomicBool::new(false);
pub fn cancelled() -> bool { CANCELLED.load(Ordering::SeqCst) }
static BUSY: AtomicBool = AtomicBool::new(false);
static LIVE: Mutex<Option<TcpStream>> = Mutex::new(None);
static DONE: AtomicU64 = AtomicU64::new(0);
static TOTAL: AtomicU64 = AtomicU64::new(0);

/// Percent of the running transfer, if there is one.
pub fn progress() -> Option<u64> {
    LIVE.lock().unwrap().as_ref()?;
    Some((DONE.load(Ordering::Relaxed).saturating_mul(100) / TOTAL.load(Ordering::Relaxed).max(1)).min(100))
}
pub fn cancel() {
    CANCELLED.store(true, Ordering::SeqCst);
    if let Some(s) = LIVE.lock().unwrap().as_ref() { let _ = s.shutdown(Shutdown::Both); }
}
fn live(s: &TcpStream, total: u64) -> Result<()> {
    CANCELLED.store(false, Ordering::SeqCst);
    DONE.store(0, Ordering::Relaxed);
    TOTAL.store(total, Ordering::Relaxed);
    *LIVE.lock().unwrap() = Some(s.try_clone()?);
    Ok(())
}
struct Count<R>(R);
impl<R: Read> Read for Count<R> {
    fn read(&mut self, b: &mut [u8]) -> Result<usize> {
        let n = self.0.read(b)?;
        DONE.fetch_add(n as u64, Ordering::Relaxed);
        Ok(n)
    }
}
struct Busy;
impl Busy {
    fn take() -> Result<Busy> {
        if BUSY.swap(true, Ordering::SeqCst) { Err(bad("busy")) } else { Ok(Busy) }
    }
}
impl Drop for Busy { fn drop(&mut self) { *LIVE.lock().unwrap() = None; BUSY.store(false, Ordering::SeqCst) } }

fn bad<E: ToString>(e: E) -> Error { Error::other(e.to_string()) }
fn arr<const N: usize>(r: &mut impl Read) -> Result<[u8; N]> { let mut b = [0; N]; r.read_exact(&mut b)?; Ok(b) }
fn int(r: &mut impl Read) -> Result<i32> { Ok(i32::from_be_bytes(arr(r)?)) }
fn long(r: &mut impl Read) -> Result<u64> { u64::try_from(i64::from_be_bytes(arr(r)?)).map_err(bad) }
fn blob(r: &mut impl Read) -> Result<Vec<u8>> {
    let n = int(r)?;
    if !(1..=1024).contains(&n) { return Err(bad("bad blob")) }
    let mut b = vec![0; n as usize]; r.read_exact(&mut b)?; Ok(b)
}
fn put_blob(w: &mut impl Write, b: &[u8]) -> Result<()> { w.write_all(&(b.len() as i32).to_be_bytes())?; w.write_all(b) }
// Java's modified UTF-8: each UTF-16 unit on its own, NUL as two bytes.
fn utf(r: &mut impl Read) -> Result<String> {
    let mut b = vec![0; u16::from_be_bytes(arr(r)?) as usize]; r.read_exact(&mut b)?;
    let (mut u, mut i) = (Vec::new(), 0);
    while i < b.len() {
        let c = b[i] as u16;
        let n = if c < 0x80 { 1 } else if c >> 5 == 6 { 2 } else { 3 };
        if i + n > b.len() { return Err(bad("bad text")) }
        let next = |k: usize| (b[i + k] & 0x3f) as u16;
        u.push(match n { 1 => c, 2 => (c & 0x1f) << 6 | next(1), _ => (c & 0x0f) << 12 | next(1) << 6 | next(2) });
        i += n;
    }
    Ok(String::from_utf16_lossy(&u))
}
fn put_utf(w: &mut impl Write, s: &str) -> Result<()> {
    let mut b = Vec::new();
    for c in s.encode_utf16() {
        match c {
            1..=0x7f => b.push(c as u8),
            0 | 0x80..=0x7ff => b.extend([0xc0 | (c >> 6) as u8, 0x80 | (c & 63) as u8]),
            _ => b.extend([0xe0 | (c >> 12) as u8, 0x80 | (c >> 6 & 63) as u8, 0x80 | (c & 63) as u8]),
        }
    }
    let n = u16::try_from(b.len()).map_err(bad)?;
    w.write_all(&n.to_be_bytes())?; w.write_all(&b)
}

/// The same lan.key file the Java app made, so phones that trust this PC still do.
fn key(home: &Path) -> Result<SigningKey> {
    let f = home.join("lan.key");
    let load = || -> Result<SigningKey> {
        let mut r = File::open(&f)?;
        blob(&mut r)?;
        SigningKey::from_pkcs8_der(&blob(&mut r)?).map_err(bad)
    };
    match load() {
        Ok(k) => return Ok(k),
        // Only missing or damaged files are replaced; permission/locking errors remain visible.
        Err(e) if !matches!(e.kind(), ErrorKind::NotFound | ErrorKind::UnexpectedEof | ErrorKind::Other) => return Err(e),
        Err(_) => {}
    }
    fs::create_dir_all(home)?;
    let k = SigningKey::random(&mut OsRng);
    let tmp = home.join("lan.key.tmp");
    let mut w = File::create(&tmp)?;
    put_blob(&mut w, k.verifying_key().to_public_key_der().map_err(bad)?.as_bytes())?;
    put_blob(&mut w, k.to_pkcs8_der().map_err(bad)?.as_bytes())?;
    w.sync_all()?;
    drop(w);
    // Windows rename does not replace an existing destination.
    if f.exists() { fs::remove_file(&f)?; }
    fs::rename(tmp, &f)?;
    Ok(k)
}

pub struct Me { pub name: String, pub colour: u32, pub home: PathBuf, pub dir: PathBuf }

pub fn send(me: &Me, to: SocketAddr, files: &[PathBuf]) -> Result<()> {
    let _busy = Busy::take()?;
    if !(1..=1000).contains(&files.len()) { return Err(bad("pick 1 to 1000 files")) }
    let items = files.iter().map(|p| {
        let f = File::open(p)?;
        let size = f.metadata()?.len();
        Ok((p.file_name().unwrap_or_default().to_string_lossy().into_owned(), size, f))
    }).collect::<Result<Vec<_>>>()?;
    let mut s = TcpStream::connect_timeout(&to, Duration::from_secs(5))?;
    s.set_read_timeout(Some(Duration::from_secs(90)))?;
    s.set_write_timeout(Some(Duration::from_secs(60)))?;
    let total = items.iter().map(|i| i.1).sum::<u64>();
    live(&s, total)?;
    let nonce: [u8; 16] = arr(&mut s)?;
    let k = key(&me.home)?;
    let proof: Signature = k.sign(&nonce);
    let mut w = BufWriter::with_capacity(1 << 18, s.try_clone()?);
    put_utf(&mut w, &me.name)?;
    w.write_all(&(me.colour as i32).to_be_bytes())?;
    w.write_all(&(items.len() as i32).to_be_bytes())?;
    w.write_all(&(total as i64).to_be_bytes())?;
    put_blob(&mut w, k.verifying_key().to_public_key_der().map_err(bad)?.as_bytes())?;
    put_blob(&mut w, proof.to_der().as_bytes())?;
    w.flush()?;
    let yes = arr::<1>(&mut s)?[0] != 0;
    utf(&mut s)?; int(&mut s)?;
    if !yes { return Err(bad("Declined.")) }
    for (name, size, f) in items {
        put_utf(&mut w, &name)?;
        w.write_all(&(size as i64).to_be_bytes())?;
        if copy(&mut Count(f.take(size)), &mut w)? != size { return Err(bad("file changed")) }
    }
    w.flush()?;
    if arr::<1>(&mut s)?[0] == 0 { return Err(bad("the other side failed")) }
    Ok(())
}

pub fn receive(me: &Me, mut s: TcpStream, ask: &dyn Fn(&str) -> bool) -> Result<usize> {
    s.set_read_timeout(Some(Duration::from_secs(60)))?;
    let mut nonce = [0; 16]; OsRng.fill_bytes(&mut nonce);
    s.write_all(&nonce)?;
    let mut r = BufReader::with_capacity(1 << 18, s.try_clone()?);
    let from: String = utf(&mut r)?.chars().filter(|c| !c.is_control() && !matches!(c, '\u{2028}'..='\u{202e}' | '\u{2066}'..='\u{2069}')).take(24).collect();
    int(&mut r)?;
    let count = int(&mut r)?;
    if !(1..=1000).contains(&count) { return Err(bad("bad count")) }
    let total = long(&mut r)?;
    let public = blob(&mut r)?;
    let sig = Signature::from_der(&blob(&mut r)?).map_err(bad)?;
    VerifyingKey::from_public_key_der(&public).map_err(bad)?.verify(&nonce, &sig).map_err(bad)?;
    let mark = base64(&public);
    let list = me.home.join("lan.trusted");
    let known = fs::read_to_string(&list).unwrap_or_default().lines().any(|l| l == mark);
    let busy = Busy::take();
    let yes = busy.is_ok() && (known || ask(&format!("{from} wants to send {count} file(s)")));
    if yes && !known {
        fs::create_dir_all(&me.home)?;
        writeln!(fs::OpenOptions::new().create(true).append(true).open(&list)?, "{mark}")?;
    }
    s.write_all(&[yes as u8])?;
    put_utf(&mut s, &me.name)?;
    s.write_all(&(me.colour as i32).to_be_bytes())?;
    if !yes { return Ok(0) }
    live(&s, total)?;
    fs::create_dir_all(&me.dir)?;
    for _ in 0..count {
        let name = clean(&utf(&mut r)?);
        let size = long(&mut r)?;
        let part = me.dir.join(format!("ember{}.part", OsRng.next_u64()));
        let done = (|| {
            if copy(&mut Count((&mut r).take(size)), &mut File::create(&part)?)? != size { return Err(bad("cut off")) }
            let mut out = me.dir.join(&name);
            let mut n = 1u32;
            loop {
                match OpenOptions::new().write(true).create_new(true).open(&out) {
                    Ok(mut dest) => {
                        let copied = (|| -> Result<()> {
                            let mut src = File::open(&part)?;
                            std::io::copy(&mut src, &mut dest)?;
                            dest.sync_all()?;
                            Ok(())
                        })();
                        drop(dest);
                        if let Err(e) = copied {
                            let _ = fs::remove_file(&out);
                            return Err(e);
                        }
                        fs::remove_file(&part)?;
                        return Ok(());
                    }
                    Err(e) if e.kind() == ErrorKind::AlreadyExists => {
                        out = me.dir.join(format!("{n}-{name}"));
                        n = n.checked_add(1).ok_or_else(|| bad("too many duplicate filenames"))?;
                    }
                    Err(e) => return Err(e),
                }
            }
        })();
        if done.is_err() { let _ = fs::remove_file(&part); }
        done?;
    }
    s.write_all(&[1])?;
    Ok(count as usize)
}

/// Never trust a remote file name as a path.
fn clean(n: &str) -> String {
    let n = n.rsplit(['/', '\\']).next().unwrap_or("");
    let n: String = n.chars().map(|c| if "<>:\"|?*".contains(c) || c < ' ' { '_' } else { c }).collect();
    let n = n.trim_matches(['.', ' ']);
    if n.is_empty() { return "file".into() }
    // Keep the end, so the extension survives.
    let n: String = n.chars().skip(n.chars().count().saturating_sub(150)).collect();
    // Windows treats these as devices, whatever the extension.
    let stem = n.split('.').next().unwrap_or("").trim_end().to_ascii_uppercase();
    let device = matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL")
        || (stem.len() == 4 && (stem.starts_with("COM") || stem.starts_with("LPT")) && stem.ends_with(|c: char| c.is_ascii_digit()));
    if device { format!("_{n}") } else { n }
}

fn base64(b: &[u8]) -> String {
    const T: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut o = String::new();
    for c in b.chunks(3) {
        let v = c.iter().enumerate().fold(0u32, |v, (i, &x)| v | (x as u32) << (16 - 8 * i));
        for i in 0..4 { o.push(if i <= c.len() { T[(v >> (18 - 6 * i) & 63) as usize] as char } else { '=' }) }
    }
    o
}

#[cfg(test)]
mod wire {
    use super::*;
    use std::net::TcpListener;

    /// Bytes laid out as Lan.kt writes them; `cut` drops that many from the end.
    fn phone(to: SocketAddr, home: PathBuf, body: &[u8], cut: usize) -> bool {
        let mut s = TcpStream::connect(to).unwrap();
        let nonce: [u8; 16] = arr(&mut s).unwrap();
        let k = key(&home).unwrap();
        let sig: Signature = k.sign(&nonce);
        let mut w = Vec::new();
        put_utf(&mut w, "Phone").unwrap();
        w.extend(1i32.to_be_bytes());
        w.extend(1i32.to_be_bytes());
        w.extend((body.len() as i64).to_be_bytes());
        put_blob(&mut w, k.verifying_key().to_public_key_der().unwrap().as_bytes()).unwrap();
        put_blob(&mut w, sig.to_der().as_bytes()).unwrap();
        s.write_all(&w).unwrap();
        let accepted = arr::<1>(&mut s).unwrap()[0] != 0;
        // Lan.kt reads the receiver identity even when the transfer is declined.
        utf(&mut s).unwrap(); int(&mut s).unwrap();
        if !accepted { return false }
        let mut f = Vec::new();
        put_utf(&mut f, "../नोट.txt").unwrap();
        f.extend((body.len() as i64).to_be_bytes());
        f.extend(body);
        s.write_all(&f[..f.len() - cut]).unwrap();
        if cut > 0 { return false }
        arr::<1>(&mut s).unwrap()[0] == 1
    }

    // One test: BUSY is process-wide, so these cannot run in parallel.
    #[test]
    fn android_fixture() {
        let root = std::env::temp_dir().join(format!("ember-test-{}", OsRng.next_u64()));
        let me = Me { name: "PC".into(), colour: 0, home: root.join("pc"), dir: root.join("in") };
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let at = l.local_addr().unwrap();
        let run = |body: &'static [u8], cut, yes: bool| {
            let home = root.join("phone");
            let t = std::thread::spawn(move || phone(at, home, body, cut));
            let got = receive(&me, l.accept().unwrap().0, &|_| yes);
            (got, t.join().unwrap())
        };
        assert!(matches!(run(b"a", 0, false), (Ok(0), false))); // declined, not trusted
        assert!(!me.home.join("lan.trusted").exists());
        assert!(matches!(run(b"one", 0, true), (Ok(1), true)));
        assert!(matches!(run(b"", 0, false), (Ok(1), true))); // trusted, empty file, duplicate name
        assert!(run(b"cut", 1, true).0.is_err());
        assert_eq!(fs::read(me.dir.join("नोट.txt")).unwrap(), b"one");
        assert_eq!(fs::read(me.dir.join("1-नोट.txt")).unwrap(), b"");
        assert_eq!(fs::read_dir(&me.dir).unwrap().count(), 2); // no partial left

        fs::write(me.home.join("lan.key"), b"junk").unwrap();
        let a = key(&me.home).unwrap();
        assert_eq!(a.to_bytes(), key(&me.home).unwrap().to_bytes());
        fs::remove_dir_all(root).unwrap();
    }
}
