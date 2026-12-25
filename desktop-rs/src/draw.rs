//! The window's picture. No Windows calls, so it can be rendered and checked anywhere.
use tiny_skia::*;

pub const W: f32 = 820.0;
pub const H: f32 = 560.0;

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Act { Pick(usize), Add, Remove(usize), Send, Cancel, Folder }

pub struct View<'a> {
    pub colour: u32,
    pub peers: &'a [(String, bool, u32)], // label, is a computer, colour
    pub selected: Option<usize>,
    pub files: &'a [(String, String)], // name, size
    pub progress: Option<u64>,
    pub status: &'a str,
    pub t: f32,
}

pub struct Canvas { pub px: Pixmap, pub hits: Vec<(Rect, Act)>, font: fontdue::Font, s: f32 }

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
        Canvas { px: Pixmap::new((W * scale) as u32, (H * scale) as u32).expect("size"), hits: Vec::new(), font, s: scale }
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
    /// The phone's blob: body, tuft, feet, lit face.
    fn mascot(&mut self, x: f32, y: f32, u: f32, c: u32, t: f32, happy: bool, loaded: bool) {
        let squash = (t * 2.2).sin() * 0.03;
        let (rx, ry) = (u * (1.0 + squash * 0.5), u * (1.0 - squash * 0.5));
        let y = y - if happy { (t * 7.0).sin().abs() * u * 0.16 } else { 0.0 };
        self.glow(x, y, u * 2.3, c, 0.30);
        // Queued files balance on its head; each card has a tiny drop shadow and a paper mark.
        if loaded { for i in 0..3 {
            let yy = y - u * (1.02 + i as f32 * 0.27);
            self.pill(x - u * 0.64 + i as f32 * 2.0, yy - u * 0.15, u * 1.28, u * 0.30, u * 0.07, rgb(0x000000, 0.22));
            self.pill(x - u * 0.64 + i as f32 * 2.0, yy - u * 0.19, u * 1.28, u * 0.30, u * 0.07, rgb(0xFFD3BF, 0.96));
            self.pill(x - u * 0.48, yy - u * 0.10, u * 0.14, u * 0.07, u * 0.03, rgb(c, 0.8));
            self.pill(x - u * 0.25, yy - u * 0.10, u * 0.66, u * 0.035, u * 0.02, rgb(0x8A4A3A, 0.36));
        }}
        for s in [-1.0, 1.0] {
            self.pill(x + s * rx * 0.42 - u * 0.2, y + ry * 0.45, u * 0.4, u * 0.42, u * 0.2, rgb(c, 1.0));
            self.pill(x + s * rx * 0.98 - u * 0.2, y + ry * 0.05, u * 0.4, u * 0.55, u * 0.2, rgb(c, 1.0));
        }
        let mut b = PathBuilder::new();
        let p = |a: f32, d: f32| (x + a * rx, y + d * ry);
        b.move_to(x, y - 0.7 * ry);
        for v in [[0.58, -0.7, 1.0, -0.28, 1.0, 0.18], [1.0, 0.56, 0.66, 0.7, 0.0, 0.7], [-0.66, 0.7, -1.0, 0.56, -1.0, 0.18], [-1.0, -0.28, -0.58, -0.7, 0.0, -0.7]] {
            let (a, m, d) = (p(v[0], v[1]), p(v[2], v[3]), p(v[4], v[5]));
            b.cubic_to(a.0, a.1, m.0, m.1, d.0, d.1);
        }
        b.close();
        b.move_to(p(-0.27, -0.66).0, p(-0.27, -0.66).1);
        for v in [[-0.36, -0.9, -0.1, -1.2, 0.23, -1.13], [0.1, -1.0, 0.7, -0.95, 0.72, -0.36], [0.45, -0.55, 0.1, -0.68, -0.27, -0.66]] {
            let (a, m, d) = (p(v[0], v[1]), p(v[2], v[3]), p(v[4], v[5]));
            b.cubic_to(a.0, a.1, m.0, m.1, d.0, d.1);
        }
        let mut body = paint(rgb(c, 1.0));
        if let Some(g) = RadialGradient::new(Point::from_xy(x, y - 0.3 * ry), Point::from_xy(x, y - 0.3 * ry), u * 1.4,
            vec![GradientStop::new(0.0, rgb((c >> 1) & 0x7f7f7f, 1.0)), GradientStop::new(1.0, rgb(c, 1.0))], SpreadMode::Pad, Transform::identity()) { body.shader = g }
        self.fill(b.finish(), &body);
        // Short jelly arms grow out of the body and reach up to steady a loaded stack.
        for side in [-1.0f, 1.0f] {
            let mut arm = PathBuilder::new();
            arm.move_to(x + side * rx * 0.78, y + ry * 0.10);
            arm.quad_to(x + side * u * 1.08, y - u * 0.12, x + side * u * 0.74, y - u * 0.62);
            self.stroke(arm.finish(), rgb(c, 0.96), u * 0.19);
        }
        let blink = if t % 3.6 < 0.14 { 0.15 } else { 1.0 };
        for s in [-1.0, 1.0] {
            let h = u * 0.24 * blink;
            self.pill(x + s * u * 0.3 - u * 0.08, y + u * 0.12 - h / 2.0, u * 0.16, h, (u * 0.08).min(h / 2.0), rgb(0xFFF1D6, 1.0));
        }
        let mut smile = PathBuilder::new();
        smile.move_to(x - u * 0.13, y + u * 0.27);
        smile.quad_to(x, y + u * 0.46, x + u * 0.13, y + u * 0.27);
        smile.quad_to(x, y + u * 0.35, x - u * 0.13, y + u * 0.27);
        self.fill(smile.finish(), &paint(rgb(0xFFF1D6, 1.0)));
    }

    fn stroke(&mut self, path: Option<Path>, c: Color, width: f32) {
        if let Some(path) = path {
            self.px.stroke_path(&path, &paint(c), &Stroke {
                width: width * self.s, line_cap: LineCap::Round, line_join: LineJoin::Round,
                ..Stroke::default()
            }, Transform::from_scale(self.s, self.s), None);
        }
    }
    fn disc(&mut self, x: f32, y: f32, r: f32, c: Color) {
        self.fill(PathBuilder::from_circle(x, y, r), &paint(c));
    }
    /// A quiet, living landscape borrowed from the Android Figment stage: rolling hills,
    /// a little house, drifting clouds and trees. It stays behind the controls and mascot.
    fn scenery(&mut self, t: f32, accent: u32) {
        let horizon = H - 88.0;
        for i in 0..5 {
            let x = 285.0 + ((i as f32 * 183.0 + t * (5.0 + i as f32)) % 700.0);
            let y = 76.0 + (i as f32 * 29.0).sin() * 9.0;
            let r = 15.0 + (i as f32 * 7.0);
            let cloud = rgb(0x9CA7C8, 0.035);
            self.disc(x - r, y + 4.0, r * 0.72, cloud);
            self.disc(x, y, r, cloud);
            self.disc(x + r, y + 5.0, r * 0.7, cloud);
            self.pill(x - r * 1.4, y + 3.0, r * 2.8, r * 0.7, r * 0.35, cloud);
        }
        for (base, amp, phase, alpha) in [
            (horizon - 26.0, 18.0, 0.4, 0.055),
            (horizon - 8.0, 25.0, 2.3, 0.085),
            (horizon + 14.0, 13.0, 4.2, 0.10),
        ] {
            let mut p = PathBuilder::new();
            p.move_to(250.0, H);
            p.line_to(250.0, base);
            for x in (250..=W as i32 + 8).step_by(5) {
                let x = x as f32;
                let y = base + (x * 0.012 + phase + t * 0.035).sin() * amp
                    + (x * 0.027 + phase).sin() * amp * 0.24;
                p.line_to(x, y);
            }
            p.line_to(W + 8.0, H); p.close();
            self.fill(p.finish(), &paint(rgb(accent, alpha)));
        }
        // A tiny cottage and two rounded trees at the edge of the stage.
        let hx = 744.0; let hy = horizon + 3.0;
        self.pill(hx - 23.0, hy - 35.0, 46.0, 35.0, 3.0, rgb(0xC5A28D, 0.12));
        let mut roof = PathBuilder::new();
        roof.move_to(hx - 29.0, hy - 34.0); roof.line_to(hx, hy - 59.0);
        roof.line_to(hx + 29.0, hy - 34.0); roof.close();
        self.fill(roof.finish(), &paint(rgb(0xE7B59A, 0.18)));
        self.pill(hx - 5.0, hy - 20.0, 10.0, 20.0, 2.0, rgb(0xE7B59A, 0.15));
        self.pill(hx - 17.0, hy - 26.0, 9.0, 9.0, 2.0, rgb(0xF4D7B7, 0.20));
        for (x, s) in [(676.0, 1.0), (790.0, 0.72)] {
            self.pill(x - 2.0, hy - 35.0 * s, 4.0, 35.0 * s, 2.0, rgb(0xA9B9A0, 0.16));
            self.disc(x, hy - 42.0 * s, 17.0 * s, rgb(0xA9B9A0, 0.12));
            self.disc(x - 10.0 * s, hy - 34.0 * s, 11.0 * s, rgb(0xA9B9A0, 0.12));
            self.disc(x + 10.0 * s, hy - 34.0 * s, 11.0 * s, rgb(0xA9B9A0, 0.12));
        }
        // Slow fireflies / meadow motes.
        for i in 0..18 {
            let x = 280.0 + ((i as f32 * 43.0 + t * (3.0 + (i % 4) as f32)) % 560.0);
            let y = horizon - 8.0 - ((i as f32 * 31.0 + t * 5.0).sin().abs() * 42.0);
            let a = 0.12 + (t * 1.4 + i as f32).sin().abs() * 0.12;
            self.disc(x, y, 1.2 + (i % 3) as f32 * 0.35, rgb(0xF4D9A8, a));
        }
    }

    pub fn draw(&mut self, v: &View) {
        const INK: u32 = 0xE8EAEE;
        self.hits.clear();
        self.px.fill(rgb(0x07080A, 1.0));
        self.scenery(v.t, v.colour);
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
            self.mascot(52.0, y + 31.0, 15.0, *colour, v.t + i as f32, on, false);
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
        self.mascot(cx, 160.0, 62.0, v.colour, v.t, v.progress.is_some(), !v.files.is_empty());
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
