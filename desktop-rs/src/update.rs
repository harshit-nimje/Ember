//! One-click update from the latest GitHub release, using the curl.exe that ships with Windows 10+.
use std::{os::windows::process::CommandExt, process::Command, sync::Mutex};
const API: &str = "https://api.github.com/repos/harshit-nimje/Ember/releases/latest";
/// (version, download url)
pub static FOUND: Mutex<Option<(String, String)>> = Mutex::new(None);

fn curl(args: &[&str]) -> Option<Vec<u8>> {
    let o = Command::new("curl.exe").creation_flags(0x0800_0000).args(["-sfL", "--max-time", "120", "-A", "Ember"]).args(args).output().ok()?;
    o.status.success().then_some(o.stdout)
}
fn parts(v: &str) -> Vec<u32> { v.split('.').map(|n| n.parse().unwrap_or(0)).collect() }

/// The newest `Ember-x.y.z.exe` in the release, if it is newer than `mine`.
pub fn pick(json: &str, mine: &str) -> Option<(String, String)> {
    json.split("\"browser_download_url\"").skip(1).filter_map(|s| s.split('"').nth(1)).find_map(|url| {
        let v = url.rsplit('/').next()?.strip_prefix("Ember-")?.strip_suffix(".exe")?;
        (parts(v) > parts(mine)).then(|| (v.to_string(), url.to_string()))
    })
}
pub fn check() -> bool {
    let found = curl(&[API]).and_then(|b| pick(&String::from_utf8_lossy(&b), env!("CARGO_PKG_VERSION")));
    let yes = found.is_some();
    if yes { *FOUND.lock().unwrap() = found }
    yes
}
/// Download beside the running exe, then hand the swap to a detached script.
/// Windows locks the image of a running process, so the rename must happen after exit.
pub fn install() -> Result<(), &'static str> {
    let url = FOUND.lock().unwrap().clone().ok_or("no update")?.1;
    let exe = std::env::current_exe().map_err(|_| "no exe path")?;
    let (new, old, script) = (exe.with_extension("new"), exe.with_extension("old"), exe.with_extension("update.cmd"));
    let new_path = new.to_string_lossy().into_owned();
    curl(&["-o", new_path.as_str(), url.as_str()]).ok_or("download failed")?;
    if !std::fs::read(&new).is_ok_and(|b| b.len() > 100_000 && b.starts_with(b"MZ")) { return Err("bad download") }

    let quote = |p: &std::path::Path| p.to_string_lossy().replace('%', "%%");
    let body = format!(
        "@echo off\r\nsetlocal EnableDelayedExpansion\r\nset \"target={}\"\r\nset \"new={}\"\r\nset \"old={}\"\r\ndel \"%old%\" >nul 2>&1\r\nset /a tries=0\r\n:wait\r\nmove /y \"%target%\" \"%old%\" >nul 2>&1\r\nif exist \"%target%\" (\r\n  set /a tries+=1\r\n  if !tries! geq 30 exit /b 1\r\n  timeout /t 1 /nobreak >nul\r\n  goto wait\r\n)\r\nmove /y \"%new%\" \"%target%\" >nul 2>&1\r\nif errorlevel 1 (move /y \"%old%\" \"%target%\" >nul 2>&1 & exit /b 1)\r\nstart \"\" \"%target%\" --updated\r\ndel \"%old%\" >nul 2>&1\r\ndel \"%~f0\"\r\n",
        quote(&exe), quote(&new), quote(&old)
    );
    std::fs::write(&script, body).map_err(|_| "cannot create updater script")?;
    let script_path = script.to_string_lossy().into_owned();
    Command::new("cmd.exe").creation_flags(0x0800_0000)
        .args(["/C", "start", "", "/min", script_path.as_str()])
        .spawn().map_err(|_| "cannot start updater script")?;
    Ok(())
}
