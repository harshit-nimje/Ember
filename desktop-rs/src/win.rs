//! The Windows extras: offline hotspot, startup entry, Java settings.
use std::io::{BufRead, BufReader};
use std::os::windows::process::CommandExt;
use std::path::Path;
use std::process::{Child, Command, Stdio};
use std::sync::Mutex;

const NO_WINDOW: u32 = 0x0800_0000;
const RUN: &str = r"HKCU\Software\Microsoft\Windows\CurrentVersion\Run";
static HOTSPOT: Mutex<Option<Child>> = Mutex::new(None);

#[link(name = "user32")]
extern "system" {
    pub fn MessageBoxTimeoutW(w: *mut core::ffi::c_void, text: *const u16, title: *const u16, kind: u32, lang: u16, ms: u32) -> i32;
}

fn quiet(program: &str) -> Command {
    let mut c = Command::new(program);
    c.creation_flags(NO_WINDOW);
    c
}

/// java.util.Properties escapes, enough for names and paths.
pub fn unescape(s: &str) -> String {
    let (mut out, mut c) = (String::new(), s.chars());
    while let Some(x) = c.next() {
        if x != '\\' { out.push(x); continue }
        match c.next() {
            Some('u') => {
                let hex: String = c.by_ref().take(4).collect();
                out.extend(u32::from_str_radix(&hex, 16).ok().and_then(char::from_u32));
            }
            Some(y) => out.push(y),
            None => {}
        }
    }
    out
}

pub fn open(dir: &Path) {
    let _ = std::fs::create_dir_all(dir);
    let _ = Command::new("explorer").arg(dir).spawn();
}

pub fn startup_on() -> bool {
    quiet("reg").args(["query", RUN, "/v", "EmberRust"]).output().is_ok_and(|o| o.status.success())
}
pub fn set_startup(on: bool) {
    let mut c = quiet("reg");
    if on {
        let exe = std::env::current_exe().unwrap_or_default();
        c.args(["add", RUN, "/v", "EmberRust", "/f", "/d", &format!("\"{}\" --tray", exe.display())]);
    } else {
        c.args(["delete", RUN, "/v", "EmberRust", "/f"]);
    }
    let _ = c.status();
}

pub fn hotspot_on() -> bool {
    HOTSPOT.lock().unwrap().as_mut().is_some_and(|p| matches!(p.try_wait(), Ok(None)))
}
pub fn hotspot_stop() {
    if let Some(mut p) = HOTSPOT.lock().unwrap().take() { let _ = p.kill(); let _ = p.wait(); }
}
/// Same Wi-Fi Direct access point as the Java app; SSID and password are what the phone looks for.
pub fn hotspot_toggle(say: fn(&str)) {
    if hotspot_on() { hotspot_stop(); return say("Offline mode off") }
    let pc: String = std::env::var("COMPUTERNAME").unwrap_or_else(|_| "PC".into()).replace('\'', "").chars().take(12).collect();
    let script = [
        "[void][Windows.Devices.WiFiDirect.WiFiDirectAdvertisementPublisher,Windows.Devices.WiFiDirect,ContentType=WindowsRuntime]",
        "[void][Windows.Security.Credentials.PasswordCredential,Windows.Security.Credentials,ContentType=WindowsRuntime]",
        "$p = New-Object Windows.Devices.WiFiDirect.WiFiDirectAdvertisementPublisher",
        "$a = $p.Advertisement",
        "$a.IsAutonomousGroupOwnerEnabled = $true",
        "$a.LegacySettings.IsEnabled = $true",
        &format!("$a.LegacySettings.Ssid = 'Ember-{pc}'"),
        "$c = New-Object Windows.Security.Credentials.PasswordCredential",
        "$c.Password = 'ember-offline'",
        "$a.LegacySettings.Passphrase = $c",
        "$p.Start(); Start-Sleep 2; Write-Output $p.Status",
        "[void][Console]::In.ReadLine(); $p.Stop()",
    ].join("; ");
    std::thread::spawn(move || {
        let child = quiet("powershell").args(["-NoProfile", "-Command", &script])
            .stdin(Stdio::piped()).stdout(Stdio::piped()).spawn();
        let ok = child.is_ok_and(|mut p| {
            let out = p.stdout.take();
            *HOTSPOT.lock().unwrap() = Some(p);
            let mut line = String::new();
            out.is_some_and(|o| BufReader::new(o).read_line(&mut line).is_ok()) && line.trim() == "Started"
        });
        if !ok { hotspot_stop() }
        say(if ok { "Offline mode on: tap \"find my PC\" on your phone" } else { "This PC's Wi-Fi can't do offline mode" });
    });
}
