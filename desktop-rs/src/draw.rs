//! The window's picture. No Windows calls, so it can be rendered and checked anywhere.
use tiny_skia::*;
use crate::mascot::{self, Mascot};

pub const W: f32 = 820.0;
pub const H: f32 = 560.0;

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Act { Pick(usize), Add, Remove(usize), Send, Cancel, Folder, Poke, Update }

pub struct View<'a> {
    pub colour: u32,
    pub peers: &'a [(String, bool, u32)], // label, is a computer, colour
    pub selected: Option<usize>,
    pub files: &'a [(String, String)], // name, size
    pub progress: Option<u64>,
    pub status: &'a str,
    pub update: Option<&'a str>,
}

pub struct Canvas { pub px: Pixmap, pub hits: Vec<(Rect, Act)>, pub mascot: Mascot, font: fontdue::Font, s: f32 }

fn rgb(c: u32, a: f32) -> Color {
    Color::from_rgba8((c >> 16) as u8, (c >> 8) as u8, c as u8, (a * 255.0) as u8)
}
fn paint(c: Color) -> Paint<'static> {
    let mut p = Paint::default();
    p.set_color(c);
    p.anti_alias = true;
    p
}

impl Canvas {
    pub fn new(scale: f32) -> Canvas {
        let font = fontdue::Font::from_bytes(&include_bytes!("../../desktop/serif.ttf")[..], Default::default()).expect("bundled font");
        Canvas { px: Pixmap::new((W * scale) as u32, (H * scale) as u32).expect("size"), hits: Vec::new(), mascot: Mascot::default(), font, s: scale }
    }
    fn fill(&mut self, path: Option<Path>, p: &Paint) {
        if let Some(path) = path { self.px.fill_path(&path, p, FillRule::Winding, Transform::from_scale(self.s, self.s), None) }
    }
    fn pill(&mut self, x: f32, y: f32, w: f32, h: f32, r: f32, c: Color) {
        let mut b = PathBuilder::new();
        b.move_to(x + r, y);
        b.line_to(x + w - r, y); b.quad_to(x + w, y, x + w, y + r);
        b.line_to(x + w, y + h - r); b.quad_to(x + w, y + h, x + w - r, y + h);
        b.line_to(x + r, y + h); b.quad_to(x, y + h, x, y + h - r);
        b.line_to(x, y + r); b.quad_to(x, y, x + r, y);
        b.close();
        self.fill(b.finish(), &paint(c));
    }
    fn glow(&mut self, x: f32, y: f32, r: f32, c: u32, a: f32) {
        let mut p = paint(rgb(c, a));
        if let Some(g) = RadialGradient::new(Point::from_xy(x, y), Point::from_xy(x, y), r,
            vec![GradientStop::new(0.0, rgb(c, a)), GradientStop::new(1.0, rgb(c, 0.0))], SpreadMode::Pad, Transform::identity()) { p.shader = g }
        self.fill(PathBuilder::from_circle(x, y, r), &p);
    }
    /// align: 0 left, 0.5 centre, 1 right. y is the baseline.
    fn text(&mut self, s: &str, x: f32, y: f32, size: f32, c: u32, a: f32, align: f32) {
        let px = size * self.s;
        let width: f32 = s.chars().map(|c| self.font.metrics(c, px).advance_width).sum();
        let mut pen = x * self.s - width * align;
        let (w, h) = (self.px.width() as i32, self.px.height() as i32);
        for ch in s.chars() {
            let (m, map) = self.font.rasterize(ch, px);
            let (left, top) = (pen as i32 + m.xmin, (y * self.s) as i32 - m.height as i32 - m.ymin);
            for (i, &cov) in map.iter().enumerate() {
                let (gx, gy) = (left + (i % m.width) as i32, top + (i / m.width) as i32);
                if cov == 0 || gx < 0 || gy < 0 || gx >= w || gy >= h { continue }
                let k = cov as f32 / 255.0 * a;
                let d = &mut self.px.data_mut()[((gy * w + gx) * 4) as usize..][..3];
                for (j, v) in d.iter_mut().enumerate() {
                    *v = (*v as f32 * (1.0 - k) + ((c >> (16 - 8 * j)) & 255) as f32 * k) as u8;
                }
            }
            pen += m.advance_width;
        }
    }
    fn button(&mut self, label: &str, x: f32, y: f32, w: f32, fill: Color, ink: u32, act: Act) {
        self.pill(x, y, w, 44.0, 22.0, fill);
        self.text(label, x + w / 2.0, y + 28.0, 17.0, ink, 1.0, 0.5);
        if let Some(r) = Rect::from_xywh(x, y, w, 44.0) { self.hits.push((r, act)) }
    }
    pub fn draw(&mut self, v: &View) {
        const INK: u32 = 0xE8EAEE;
        self.hits.clear();
        self.px.fill(rgb(0x07080A, 1.0));
        for gy in 0..(H / 10.0) as usize {
            for gx in 0..(W / 10.0) as usize {
                self.fill(PathBuilder::from_circle(gx as f32 * 10.0 + 5.0, gy as f32 * 10.0 + 5.0, 0.8), &paint(rgb(v.colour, 0.14)));
            }
        }
        self.pill(12.0, 12.0, 240.0, H - 24.0, 20.0, rgb(INK, 0.05));
        self.text("nearby", 32.0, 52.0, 24.0, INK, 1.0, 0.0);
        if v.peers.is_empty() {
            self.text("looking…", 32.0, 92.0, 16.0, INK, 0.5, 0.0);
            self.text("open Ember on your phone", 32.0, 114.0, 14.0, INK, 0.4, 0.0);
        }
        for (i, (label, pc, colour)) in v.peers.iter().take(6).enumerate() {
            let y = 72.0 + i as f32 * 66.0;
            let on = v.selected == Some(i);
            self.pill(22.0, y, 220.0, 58.0, 16.0, rgb(if on { v.colour } else { INK }, if on { 0.22 } else { 0.04 }));
            let mut small = Mascot::default();
            (small.t, small.happy) = (self.mascot.t + i as f32, on);
            mascot::draw(&mut self.px, self.s, 52.0, y + 30.0, 15.0, *colour, &small);
            if *pc { self.pill(40.0, y + 7.0, 24.0, 14.0, 3.0, rgb(0xC8CBD3, 1.0)) } // a laptop on its head
            self.text(&label.chars().take(18).collect::<String>(), 82.0, y + 35.0, 16.0, INK, 1.0, 0.0);
            if let Some(r) = Rect::from_xywh(22.0, y, 220.0, 58.0) { self.hits.push((r, Act::Pick(i))) }
        }
        self.button("received files", 32.0, H - 72.0, 200.0, rgb(INK, 0.08), INK, Act::Folder);

        let cx = 536.0;
        self.glow(cx, 160.0, 280.0, v.colour, 0.10);
        if let Some(p) = v.progress {
            // A ring of dots that fills around the blob.
            for i in 0..60 {
                let a = i as f32 / 60.0 * std::f32::consts::TAU - std::f32::consts::FRAC_PI_2;
                let done = i * 100 < p * 60;
                self.fill(PathBuilder::from_circle(cx + a.cos() * 112.0, 160.0 + a.sin() * 112.0, if done { 4.0 } else { 2.0 }),
                    &paint(rgb(if done { v.colour } else { INK }, if done { 1.0 } else { 0.2 })));
            }
        }
        mascot::draw(&mut self.px, self.s, cx, 160.0, 62.0, v.colour, &self.mascot);
        if let Some((say, a)) = self.mascot.thought() { self.text(say, cx, 40.0, 17.0, INK, a * 0.75, 0.5) }
        if let Some(r) = Rect::from_xywh(cx - 80.0, 90.0, 160.0, 140.0) { self.hits.push((r, Act::Poke)) }
        if let Some(ver) = v.update { self.button(&format!("update to {ver}"), W - 190.0, 20.0, 170.0, rgb(v.colour, 0.9), 0x07080A, Act::Update) }
        if let Some(p) = v.progress {
            self.text(&format!("{p}%"), cx, 340.0, 44.0, INK, 1.0, 0.5);
            self.button("cancel", cx - 80.0, H - 84.0, 160.0, rgb(INK, 0.12), INK, Act::Cancel);
        } else if v.files.is_empty() {
            self.text("drop files here", cx, 320.0, 30.0, INK, 1.0, 0.5);
            self.text("they go to whoever you pick on the left", cx, 348.0, 15.0, INK, 0.5, 0.5);
            self.button("choose files", cx - 100.0, H - 84.0, 200.0, rgb(v.colour, 1.0), 0x07080A, Act::Add);
        } else {
            for (i, (name, size)) in v.files.iter().take(5).enumerate() {
                let y = 270.0 + i as f32 * 36.0;
                self.pill(cx - 210.0, y, 420.0, 30.0, 10.0, rgb(INK, 0.06));
                self.text(&name.chars().take(34).collect::<String>(), cx - 196.0, y + 20.0, 15.0, INK, 1.0, 0.0);
                self.text(size, cx + 170.0, y + 20.0, 13.0, INK, 0.5, 1.0);
                self.text("×", cx + 194.0, y + 21.0, 18.0, INK, 0.7, 0.5);
                if let Some(r) = Rect::from_xywh(cx + 180.0, y, 30.0, 30.0) { self.hits.push((r, Act::Remove(i))) }
            }
            if v.files.len() > 5 { self.text(&format!("and {} more", v.files.len() - 5), cx, 466.0, 14.0, INK, 0.5, 0.5) }
            self.button("add more", cx - 180.0, H - 84.0, 130.0, rgb(INK, 0.1), INK, Act::Add);
            let to = v.selected.and_then(|i| v.peers.get(i));
            let label = to.map_or("pick a device".into(), |p| format!("send to {}", p.0.chars().take(16).collect::<String>()));
            self.button(&label, cx - 36.0, H - 84.0, 220.0, rgb(v.colour, if to.is_some() { 1.0 } else { 0.35 }), 0x07080A, Act::Send);
        }
        self.text(v.status, cx, H - 16.0, 14.0, INK, 0.6, 0.5);
    }
}

