//! Wire-compatible port of Lan.kt. The v4 wire format is shared with Android.
use p256::ecdsa::{signature::{Signer, Verifier}, Signature, SigningKey, VerifyingKey};
use p256::pkcs8::{DecodePrivateKey, DecodePublicKey, EncodePrivateKey, EncodePublicKey};
use rand_core::{OsRng, RngCore};
use std::fs::{self, File, OpenOptions};
use std::io::*;
use std::net::{Shutdown, SocketAddr, TcpStream};
use std::sync::atomic::{AtomicU64, AtomicBool, Ordering};
use std::sync::Mutex;
use std::path::{Path, PathBuf};
use std::time::Duration;

const MAX_FILES: usize = 1000;
const MAX_TRANSFER_BYTES: u64 = 100 * 1024 * 1024 * 1024;

static CANCELLED: AtomicBool = AtomicBool::new(false);
pub fn cancelled() -> bool { CANCELLED.load(Ordering::SeqCst) }
static BUSY: AtomicBool = AtomicBool::new(false);
static LIVE: Mutex<Option<TcpStream>> = Mutex::new(None);
static DONE: AtomicU64 = AtomicU64::new(0);
static TOTAL: AtomicU64 = AtomicU64::new(0);

/// Percent of the running transfer, including the incoming approval prompt.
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
        if BUSY.swap(true, Ordering::SeqCst) { Err(bad("another transfer is already active")) } else { Ok(Busy) }
    }
}
impl Drop for Busy { fn drop(&mut self) { *LIVE.lock().unwrap() = None; BUSY.store(false, Ordering::SeqCst) } }

fn bad<E: ToString>(e: E) -> Error { Error::other(e.to_string()) }
fn arr<const N: usize>(r: &mut impl Read) -> Result<[u8; N]> { let mut b = [0; N]; r.read_exact(&mut b)?; Ok(b) }
fn int(r: &mut impl Read) -> Result<i32> { Ok(i32::from_be_bytes(arr(r)?)) }
fn long(r: &mut impl Read) -> Result<u64> { u64::try_from(i64::from_be_bytes(arr(r)?)).map_err(bad) }
fn blob(r: &mut impl Read) -> Result<Vec<u8>> {
    let n = int(r)?;
    if !(1..=1024).contains(&n) { return Err(bad("invalid handshake field")) }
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
        if i + n > b.len() { return Err(bad("invalid text")) }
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
    if let Ok(mut r) = File::open(&f) {
        let _public = blob(&mut r)?;
        return SigningKey::from_pkcs8_der(&blob(&mut r)?).map_err(bad);
    }
    fs::create_dir_all(home)?;
    let k = SigningKey::random(&mut OsRng);
    let mut w = File::create(f)?;
    put_blob(&mut w, k.verifying_key().to_public_key_der().map_err(bad)?.as_bytes())?;
    put_blob(&mut w, k.to_pkcs8_der().map_err(bad)?.as_bytes())?;
    Ok(k)
}

pub struct Me { pub name: String, pub colour: u32, pub home: PathBuf, pub dir: PathBuf }

fn validate_batch(count: usize, total: u64) -> Result<()> {
    if !(1..=MAX_FILES).contains(&count) { return Err(bad("choose between 1 and 1,000 files")) }
    if total > MAX_TRANSFER_BYTES { return Err(bad("batch exceeds the 100 GiB safety limit")) }
    Ok(())
}

pub fn send(me: &Me, to: SocketAddr, files: &[PathBuf]) -> Result<()> {
    let _busy = Busy::take()?;
    let items = files.iter().map(|p| {
        let f = File::open(p)?;
        if !f.metadata()?.is_file() { return Err(bad("only regular files can be sent")) }
        let size = f.metadata()?.len();
        let name = p.file_name().unwrap_or_default().to_string_lossy().into_owned();
        Ok((name, size, f))
    }).collect::<Result<Vec<_>>>()?;
    let total = items.iter().try_fold(0u64, |sum, item| sum.checked_add(item.1).ok_or_else(|| bad("batch size overflow")))?;
    validate_batch(items.len(), total)?;

    let mut s = TcpStream::connect_timeout(&to, Duration::from_secs(8))?;
    s.set_read_timeout(Some(Duration::from_secs(90)))?;
    s.set_write_timeout(Some(Duration::from_secs(90)))?;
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
    let _peer_name = utf(&mut s)?;
    let _peer_colour = int(&mut s)?;
    if !yes { return Err(bad("The other device declined the transfer.")) }
    for (name, size, f) in items {
        if cancelled() { return Err(bad("cancelled")) }
        put_utf(&mut w, &name)?;
        w.write_all(&(size as i64).to_be_bytes())?;
        if copy(&mut Count(f.take(size)), &mut w)? != size { return Err(bad("file changed while sending")) }
    }
    w.flush()?;
    if cancelled() { return Err(bad("cancelled")) }
    if arr::<1>(&mut s)?[0] == 0 { return Err(bad("the other device could not save the batch")) }
    Ok(())
}

pub fn receive(me: &Me, mut s: TcpStream, ask: &dyn Fn(&str) -> bool) -> Result<usize> {
    s.set_read_timeout(Some(Duration::from_secs(90)))?;
    s.set_write_timeout(Some(Duration::from_secs(90)))?;
    let mut nonce = [0; 16]; OsRng.fill_bytes(&mut nonce);
    s.write_all(&nonce)?;
    let mut r = BufReader::with_capacity(1 << 18, s.try_clone()?);
    let from = utf(&mut r)?;
    let _their_colour = int(&mut r)?;
    let count = int(&mut r)?;
    if !(1..=MAX_FILES as i32).contains(&count) { return Err(bad("invalid file count")) }
    let total = long(&mut r)?;
    validate_batch(count as usize, total)?;
    let public = blob(&mut r)?;
    let sig = Signature::from_der(&blob(&mut r)?).map_err(bad)?;
    VerifyingKey::from_public_key_der(&public).map_err(bad)?.verify(&nonce, &sig).map_err(bad)?;
    let mark = base64(&public);
    let list = me.home.join("lan.trusted");
    let known = fs::read_to_string(&list).unwrap_or_default().lines().any(|l| l == mark);

    // Register the live socket before asking. Cancel now closes the prompt's transfer socket too,
    // rather than leaving a modal approval dialog alive for its full 60-second timeout.
    let _busy = Busy::take();
    let accepted_slot = _busy.is_ok();
    if accepted_slot { live(&s, total)?; }
    let yes = accepted_slot && !cancelled() && (known || ask(&format!("{from} wants to send {count} file(s)")));
    if yes && !known {
        fs::create_dir_all(&me.home)?;
        writeln!(OpenOptions::new().create(true).append(true).open(&list)?, "{mark}")?;
    }
    if cancelled() { return Err(bad("cancelled")) }
    s.write_all(&[yes as u8])?;
    put_utf(&mut s, &me.name)?;
    s.write_all(&(me.colour as i32).to_be_bytes())?;
    if !yes { return Ok(0) }

    fs::create_dir_all(&me.dir)?;
    let mut received = 0u64;
    for _ in 0..count {
        if cancelled() { return Err(bad("cancelled")) }
        let name = clean(&utf(&mut r)?);
        let size = long(&mut r)?;
        received = received.checked_add(size).ok_or_else(|| bad("batch size overflow"))?;
        if received > total || received > MAX_TRANSFER_BYTES { return Err(bad("sender exceeded the announced batch size")) }

        // Create a unique partial file atomically. A collision must never truncate another transfer's data.
        let (part, mut file) = loop {
            let candidate = me.dir.join(format!(".ember-{:016x}.part", OsRng.next_u64()));
            match OpenOptions::new().write(true).create_new(true).open(&candidate) {
                Ok(f) => break (candidate, f),
                Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
                Err(e) => return Err(e),
            }
        };
        let done = (|| {
            if copy(&mut Count((&mut r).take(size)), &mut file)? != size { return Err(bad("connection ended before the file was complete")) }
            file.flush()?;
            file.sync_all()?;
            drop(file);
            let mut out = me.dir.join(&name);
            let mut n = 1u32;
            while out.exists() { out = me.dir.join(format!("{n}-{name}")); n = n.saturating_add(1); }
            fs::rename(&part, out)
        })();
        if done.is_err() { let _ = fs::remove_file(&part); }
        done?;
    }
    if received != total { return Err(bad("received byte count did not match the announced batch")) }
    if cancelled() { return Err(bad("cancelled")) }
    s.write_all(&[1])?;
    Ok(count as usize)
}

/// Never trust a remote file name as a path.
fn clean(n: &str) -> String {
    let n = n.rsplit(['/', '\\']).next().unwrap_or("");
    let n: String = n.chars().map(|c| if "<>:\"|?*".contains(c) || c < ' ' { '_' } else { c }).collect();
    let n = n.trim_matches(['.', ' ']);
    if n.is_empty() { return "file".into() }
    let n: String = n.chars().skip(n.chars().count().saturating_sub(150)).collect();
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
mod tests {
    use super::{clean, validate_batch, MAX_TRANSFER_BYTES};

    #[test]
    fn batch_limits_are_enforced() {
        assert!(validate_batch(1, 0).is_ok());
        assert!(validate_batch(1000, MAX_TRANSFER_BYTES).is_ok());
        assert!(validate_batch(0, 0).is_err());
        assert!(validate_batch(1001, 0).is_err());
        assert!(validate_batch(1, MAX_TRANSFER_BYTES + 1).is_err());
    }

    #[test]
    fn remote_names_cannot_escape_or_target_windows_devices() {
        assert_eq!(clean("../../notes.txt"), "notes.txt");
        assert_eq!(clean("C:\\temp\\photo.jpg"), "photo.jpg");
        assert_eq!(clean("CON.txt"), "_CON.txt");
        assert_eq!(clean("..."), "file");
    }
}
