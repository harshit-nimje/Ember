//! The window. It and its pixels exist only while open, so the tray stays tiny.
use crate::draw::{Act, Canvas, View, H, W};
use std::cell::RefCell;
use std::net::SocketAddr;
use std::path::PathBuf;
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicIsize, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::HiDpi::GetDpiForSystem;
use windows_sys::Win32::UI::Shell::*;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

static FILES: Mutex<Vec<PathBuf>> = Mutex::new(Vec::new());
static STATUS: Mutex<String> = Mutex::new(String::new());
static OPEN: AtomicIsize = AtomicIsize::new(0);

struct State { canvas: Canvas, selected: Option<SocketAddr>, shown: Vec<SocketAddr>, last: Instant, mouse: Option<(f32, f32)>, down: bool, scale: f32 }
thread_local!(static STATE: RefCell<Option<State>> = const { RefCell::new(None) });

pub fn status(s: &str) { *STATUS.lock().unwrap() = s.into() }
pub fn sent(files: &[PathBuf]) { FILES.lock().unwrap().retain(|f| !files.contains(f)) }

fn add(more: Vec<PathBuf>) {
    let mut f = FILES.lock().unwrap();
    for p in more { if p.is_file() && !f.contains(&p) { f.push(p) } }
}
fn size(b: u64) -> String {
    if b >= 1 << 20 { format!("{:.1} MB", b as f64 / 1048576.0) } else { format!("{} KB", b.div_ceil(1024)) }
}

fn render(st: &mut State) {
    let mut peers: Vec<_> = crate::PEERS.get().map(|p| {
        let mut map = p.lock().unwrap();
        map.retain(|_, v| v.seen.elapsed() < Duration::from_secs(7));
        map.values().map(|v| (v.label.clone(), v.pc, v.colour, v.at)).collect()
    }).unwrap_or_default();
    peers.sort();
    st.shown = peers.iter().map(|p| p.3).collect();
    if peers.len() == 1 && st.selected.is_none() { st.selected = Some(peers[0].3) }
    let list: Vec<_> = peers.iter().map(|p| (p.0.clone(), p.1, p.2)).collect();
    let files: Vec<_> = FILES.lock().unwrap().iter().map(|f| (
        f.file_name().unwrap_or_default().to_string_lossy().into_owned(),
        size(f.metadata().map_or(0, |m| m.len())),
    )).collect();
    let dt = st.last.elapsed().as_secs_f32().min(0.05);
    st.last = Instant::now();
    let status = STATUS.lock().unwrap().clone();
    let m = &mut st.canvas.mascot;
    m.loaded(files.len());
    let busy = crate::transfer::progress().is_some();
    if m.busy && !busy && (status.starts_with('S') || status.starts_with('R')) { m.poke() }
    m.busy = busy;
    m.step(dt, st.mouse.map(|p| ((p.0 - 536.0) / 200.0, (p.1 - 160.0) / 160.0)));
    let update = crate::update::FOUND.lock().unwrap().as_ref().map(|f| f.0.clone());
    st.canvas.draw(&View {
        colour: crate::ME.get().map_or(0xFF8A4C, |m| m.colour),
        peers: &list,
        selected: st.shown.iter().position(|a| Some(*a) == st.selected),
        files: &files,
        progress: crate::transfer::progress(),
        status: &status,
        update: update.as_deref(),
    });
}

unsafe fn paint(w: HWND, st: &mut State) {
    let mut ps: PAINTSTRUCT = std::mem::zeroed();
    let dc = BeginPaint(w, &mut ps);
    let (pw, ph) = (st.canvas.px.width() as i32, st.canvas.px.height() as i32);
    let mut info: BITMAPINFO = std::mem::zeroed();
    info.bmiHeader = BITMAPINFOHEADER { biSize: size_of::<BITMAPINFOHEADER>() as u32, biWidth: pw, biHeight: -ph, biPlanes: 1, biBitCount: 32, ..std::mem::zeroed() };
    // Windows wants blue first; swap, blit, and let the next frame redraw from scratch.
    for p in st.canvas.px.data_mut().chunks_exact_mut(4) { p.swap(0, 2) }
    StretchDIBits(dc, 0, 0, pw, ph, 0, 0, pw, ph, st.canvas.px.data().as_ptr().cast(), &info, DIB_RGB_COLORS, SRCCOPY);
    EndPaint(w, &ps);
}

fn click(st: &mut State, x: f32, y: f32) {
    let hit = st.canvas.hits.iter().rev().find(|(r, _)| x >= r.left() && x < r.right() && y >= r.top() && y < r.bottom()).map(|h| h.1);
    let busy = crate::transfer::progress().is_some();
    match hit {
        Some(Act::Poke) => st.canvas.mascot.poke(),
        Some(Act::Update) => crate::run_update(),
        Some(Act::Pick(i)) => st.selected = st.shown.get(i).copied(),
        Some(Act::Add) => { std::thread::spawn(|| add(crate::pick())); }
        Some(Act::Remove(i)) => { let mut f = FILES.lock().unwrap(); if i < f.len() { f.remove(i); } }
        Some(Act::Send) if !busy => match st.selected.filter(|a| st.shown.contains(a)) {
            Some(to) => crate::send_files(to, FILES.lock().unwrap().clone()),
            None => status("Pick a device on the left."),
        },
        Some(Act::Cancel) => crate::transfer::cancel(),
        Some(Act::Folder) => { if let Some(m) = crate::ME.get() { crate::win::open(&m.dir) } }
        _ => {}
    }
}

unsafe extern "system" fn proc(w: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_TIMER => { if IsIconic(w) == 0 { InvalidateRect(w, null(), 0); } }
        WM_PAINT => STATE.with_borrow_mut(|s| if let Some(st) = s { render(st); paint(w, st) }),
        WM_ERASEBKGND => return 1,
        WM_LBUTTONUP => STATE.with_borrow_mut(|s| if let Some(st) = s {
            st.down = false;
            click(st, (lp & 0xFFFF) as i16 as f32 / st.scale, (lp >> 16) as i16 as f32 / st.scale);
        }),
        WM_LBUTTONDOWN => STATE.with_borrow_mut(|s| if let Some(st) = s { st.down = true }),
        WM_MOUSEMOVE => STATE.with_borrow_mut(|s| if let Some(st) = s {
            let p = ((lp & 0xFFFF) as i16 as f32 / st.scale, (lp >> 16) as i16 as f32 / st.scale);
            st.mouse = Some(p);
            // rubbing with the button held is petting
            if wp & 1 != 0 && st.down && (p.0 - 536.0).hypot(p.1 - 160.0) < 80.0 { st.canvas.mascot.pet() }
        }),
        WM_DROPFILES => {
            let drop = wp as HDROP;
            let n = DragQueryFileW(drop, u32::MAX, null_mut(), 0);
            add((0..n).map(|i| {
                let mut b = vec![0u16; DragQueryFileW(drop, i, null_mut(), 0) as usize + 1];
                let len = DragQueryFileW(drop, i, b.as_mut_ptr(), b.len() as u32);
                PathBuf::from(String::from_utf16_lossy(&b[..len as usize]))
            }).collect());
            DragFinish(drop);
        }
        WM_DESTROY => { OPEN.store(0, Ordering::SeqCst); STATE.set(None); }
        _ => return DefWindowProcW(w, msg, wp, lp),
    }
    0
}

pub fn open() {
    unsafe {
        let old = OPEN.load(Ordering::SeqCst) as HWND;
        if !old.is_null() { ShowWindow(old, SW_RESTORE); SetForegroundWindow(old); return }
        // shortcut: scaled for the main monitor's DPI only; handle WM_DPICHANGED if a second screen differs.
        let scale = GetDpiForSystem() as f32 / 96.0;
        let class: Vec<u16> = "EmberWin\0".encode_utf16().collect();
        let title: Vec<u16> = "Ember\0".encode_utf16().collect();
        let mut c: WNDCLASSW = std::mem::zeroed();
        c.lpfnWndProc = Some(proc);
        c.hInstance = GetModuleHandleW(null());
        c.lpszClassName = class.as_ptr();
        c.hCursor = LoadCursorW(null_mut(), IDC_ARROW);
        c.hIcon = LoadIconW(c.hInstance, 1 as *const u16);
        RegisterClassW(&c);
        let style = WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX;
        let mut r = RECT { left: 0, top: 0, right: (W * scale) as i32, bottom: (H * scale) as i32 };
        AdjustWindowRect(&mut r, style, 0);
        STATE.set(Some(State { canvas: Canvas::new(scale), selected: None, shown: Vec::new(), last: Instant::now(), mouse: None, down: false, scale }));
        let w = CreateWindowExW(0, class.as_ptr(), title.as_ptr(), style, CW_USEDEFAULT, CW_USEDEFAULT, r.right - r.left, r.bottom - r.top, null_mut(), null_mut(), c.hInstance, null());
        OPEN.store(w as isize, Ordering::SeqCst);
        DragAcceptFiles(w, 1);
        SetTimer(w, 1, 30, None);
        ShowWindow(w, SW_SHOW);
        SetForegroundWindow(w);
    }
}

