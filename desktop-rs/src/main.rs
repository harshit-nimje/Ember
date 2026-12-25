#![windows_subsystem = "windows"]
mod draw;
mod mascot;
mod update;
mod net;
mod ui;
mod transfer;
mod win;

use std::ptr::{null, null_mut};
use std::sync::OnceLock;
use std::net::{SocketAddr, TcpStream};
use std::path::PathBuf;
use windows_sys::Win32::UI::Controls::Dialogs::*;
use std::time::Duration;
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::System::Threading::CreateMutexW;
use windows_sys::Win32::UI::Shell::*;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

const TRAY: u32 = WM_APP + 1;
static PEERS: OnceLock<net::Peers> = OnceLock::new();
static ME: OnceLock<transfer::Me> = OnceLock::new();
static WINDOW: OnceLock<usize> = OnceLock::new();
static TASKBAR: OnceLock<u32> = OnceLock::new();

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain([0]).collect()
}

unsafe fn add_icon(w: HWND) {
    let mut d: NOTIFYICONDATAW = std::mem::zeroed();
    d.cbSize = size_of::<NOTIFYICONDATAW>() as u32;
    d.hWnd = w;
    d.uID = 1;
    d.uFlags = NIF_ICON | NIF_MESSAGE | NIF_TIP;
    d.uCallbackMessage = TRAY;
    d.hIcon = LoadIconW(GetModuleHandleW(null()), 1 as *const u16);
    for (to, c) in d.szTip.iter_mut().zip(wide("Ember (Rust test)")) {
        *to = c;
    }
    Shell_NotifyIconW(NIM_ADD, &d);
}

/// A balloon from the tray icon.
fn notify(text: &str) {
    ui::status(text);
    let Some(&w) = WINDOW.get() else { return };
    unsafe {
        let mut d: NOTIFYICONDATAW = std::mem::zeroed();
        d.cbSize = size_of::<NOTIFYICONDATAW>() as u32;
        d.hWnd = w as HWND;
        d.uID = 1;
        d.uFlags = NIF_INFO;
        for (to, c) in d.szInfo.iter_mut().take(255).zip(wide(text)) { *to = c; }
        Shell_NotifyIconW(NIM_MODIFY, &d);
    }
}

fn incoming(s: TcpStream) {
    let Some(me) = ME.get() else { return };
    let ask = |q: &str| unsafe {
        // Unanswered for a minute means no, or one ignored prompt would block every later transfer.
        win::MessageBoxTimeoutW(null_mut(), wide(q).as_ptr(), wide("Ember").as_ptr(), MB_YESNO | MB_ICONQUESTION | MB_TOPMOST | MB_SETFOREGROUND, 0, 60_000) == IDYES
    };
    match transfer::receive(me, s, &ask) {
        Ok(0) => {}
        Ok(n) => notify(&format!("Received {n} file(s) in {}", me.dir.display())),
        Err(_) if transfer::cancelled() => notify("Transfer cancelled"),
        Err(e) => notify(&format!("Receive failed: {e}")),
    }
}

fn run_update() {
    std::thread::spawn(|| {
        if transfer::progress().is_some() { return notify("Finish the transfer first") }
        if update::FOUND.lock().unwrap().is_none() && !update::check() { return notify("Ember is up to date") }
        notify("Downloading update…");
        match update::install() {
            Ok(()) => { win::hotspot_stop(); std::process::exit(0) }
            Err(e) => notify(&format!("Update failed: {e}")),
        }
    });
}

fn pick() -> Vec<PathBuf> {
    let mut buf = vec![0u16; 65536];
    unsafe {
        let mut o: OPENFILENAMEW = std::mem::zeroed();
        o.lStructSize = size_of::<OPENFILENAMEW>() as u32;
        o.lpstrFile = buf.as_mut_ptr();
        o.nMaxFile = buf.len() as u32;
        o.Flags = OFN_EXPLORER | OFN_ALLOWMULTISELECT | OFN_FILEMUSTEXIST | OFN_NOCHANGEDIR;
        if GetOpenFileNameW(&mut o) == 0 { return Vec::new() }
    }
    // One file: its full path. Several: the folder, then each name.
    let parts: Vec<String> = buf.split(|&c| c == 0).take_while(|p| !p.is_empty()).map(String::from_utf16_lossy).collect();
    match parts.split_first() {
        Some((dir, names)) if !names.is_empty() => names.iter().map(|n| PathBuf::from(dir).join(n)).collect(),
        _ => parts.into_iter().map(PathBuf::from).collect(),
    }
}

fn send_files(to: SocketAddr, files: Vec<PathBuf>) {
    std::thread::spawn(move || {
        let Some(me) = ME.get() else { return };
        if files.is_empty() { return }
        notify("Sending…");
        match transfer::send(me, to, &files) {
            Ok(()) => { ui::sent(&files); notify("Sent.") }
            Err(_) if transfer::cancelled() => notify("Transfer cancelled"),
            Err(e) => notify(&format!("Send failed: {e}")),
        }
    });
}

fn send_to(to: SocketAddr) {
    std::thread::spawn(move || send_files(to, pick()));
}

unsafe fn menu(w: HWND) {
    let m = CreatePopupMenu();
    AppendMenuW(m, MF_STRING, 6, wide("Open Ember").as_ptr());
    let mut peers: Vec<(String, SocketAddr)> = PEERS.get().map(|p| {
        let mut map = p.lock().unwrap();
        map.retain(|_, v| v.seen.elapsed() < Duration::from_secs(7));
        map.values().map(|v| (v.label.replace('&', "&&"), v.at)).collect()
    }).unwrap_or_default();
    peers.sort();
    if peers.is_empty() {
        AppendMenuW(m, MF_STRING | MF_GRAYED, 0, wide("looking for devices…").as_ptr());
    }
    for (i, (label, _)) in peers.iter().enumerate() {
        AppendMenuW(m, MF_STRING, 100 + i, wide(&format!("Send to {label}…")).as_ptr());
    }
    AppendMenuW(m, MF_SEPARATOR, 0, null());
    if let Some(p) = transfer::progress() {
        AppendMenuW(m, MF_STRING, 2, wide(&format!("Cancel transfer ({p}%)")).as_ptr());
    }
    let check = |on: bool| if on { MF_STRING | MF_CHECKED } else { MF_STRING };
    AppendMenuW(m, MF_STRING, 3, wide("Open received files").as_ptr());
    AppendMenuW(m, check(win::hotspot_on()), 4, wide("Offline mode (no Wi-Fi)").as_ptr());
    let startup = win::startup_on();
    AppendMenuW(m, check(startup), 5, wide("Start with Windows").as_ptr());
    AppendMenuW(m, MF_STRING, 7, wide("Update Ember").as_ptr());
    AppendMenuW(m, MF_STRING, 1, wide("Quit").as_ptr());
    let mut p: POINT = std::mem::zeroed();
    GetCursorPos(&mut p);
    SetForegroundWindow(w);
    match TrackPopupMenu(m, TPM_RETURNCMD | TPM_RIGHTBUTTON, p.x, p.y, 0, w, null()) {
        1 => { win::hotspot_stop(); DestroyWindow(w); }
        2 => transfer::cancel(),
        6 => ui::open(),
        7 => run_update(),
        3 => { if let Some(me) = ME.get() { win::open(&me.dir) } }
        4 => win::hotspot_toggle(notify),
        5 => win::set_startup(!startup),
        n if n >= 100 => { if let Some(p) = peers.get(n as usize - 100) { send_to(p.1) } }
        _ => {}
    }
    DestroyMenu(m);
}

unsafe extern "system" fn proc(w: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        TRAY if lp as u32 == WM_LBUTTONUP => ui::open(),
        TRAY if lp as u32 == WM_RBUTTONUP => menu(w),
        WM_DESTROY => {
            let mut d: NOTIFYICONDATAW = std::mem::zeroed();
            d.cbSize = size_of::<NOTIFYICONDATAW>() as u32;
            d.hWnd = w;
            d.uID = 1;
            Shell_NotifyIconW(NIM_DELETE, &d);
            PostQuitMessage(0);
        }
        // Explorer restarted: the tray is empty again.
        _ if Some(&msg) == TASKBAR.get() => add_icon(w),
        _ => return DefWindowProcW(w, msg, wp, lp),
    }
    0
}

/// Name, colour and folder the Java app already saved.
fn identity(user: &std::path::Path) -> transfer::Me {
    let home = user.join("Ember");
    let settings = std::fs::read_to_string(home.join("settings")).unwrap_or_default();
    let get = |k: &str| settings.lines().find_map(|l| l.strip_prefix(k)?.strip_prefix('=')).map(win::unescape);
    let colour = std::fs::read_to_string(home.join("colour")).ok().and_then(|s| s.trim().parse().ok()).unwrap_or(0xFF8A4C);
    let name = get("name").or_else(|| std::env::var("COMPUTERNAME").ok()).unwrap_or_else(|| "PC".into());
    let dir = get("saveTo").map(PathBuf::from).unwrap_or_else(|| user.join("Downloads").join("Ember"));
    transfer::Me { name: name.replace('|', " ").chars().take(24).collect(), colour, home, dir }
}

fn main() {
    unsafe {
        // the old copy needs a moment to exit after an update
        if std::env::args().any(|a| a == "--updated") { std::thread::sleep(Duration::from_secs(2)) }
        CreateMutexW(null(), 0, wide("EmberRustTray").as_ptr());
        if GetLastError() == ERROR_ALREADY_EXISTS {
            return;
        }
        let user = PathBuf::from(std::env::var_os("USERPROFILE").unwrap_or_default());
        let me = identity(&user);
        let (name, colour) = (me.name.clone(), me.colour);
        let _ = ME.set(me);
        match net::start(name, colour, incoming) {
            Ok(p) => { let _ = PEERS.set(p); }
            Err(e) => {
                MessageBoxW(null_mut(), wide(&format!("Network failed: {e}")).as_ptr(), wide("Ember").as_ptr(), MB_ICONERROR);
                return;
            }
        }
        let class = wide("EmberTray");
        let mut c: WNDCLASSW = std::mem::zeroed();
        c.lpfnWndProc = Some(proc);
        c.hInstance = GetModuleHandleW(null());
        c.lpszClassName = class.as_ptr();
        RegisterClassW(&c);
        let _ = TASKBAR.set(RegisterWindowMessageW(wide("TaskbarCreated").as_ptr()));
        let w = CreateWindowExW(0, class.as_ptr(), null(), 0, 0, 0, 0, 0, null_mut(), null_mut(), c.hInstance, null());
        let _ = WINDOW.set(w as usize);
        add_icon(w);
        std::thread::spawn(|| if update::check() { notify("A new Ember is ready. Open Ember and click update.") });
        // Started by Windows at login: stay in the tray.
        if !std::env::args().any(|a| a == "--tray") { ui::open() }
        let mut m: MSG = std::mem::zeroed();
        while GetMessageW(&mut m, null_mut(), 0, 0) > 0 {
            DispatchMessageW(&m);
        }
    }
}

