//! Port of the phone's EmberMascot.kt: same shape, light and behaviour.
use tiny_skia::*;

#[derive(Default, Clone, Copy)]
struct Spring { x: f32, v: f32 }
impl Spring {
    fn go(&mut self, to: f32, k: f32, z: f32, dt: f32) {
        self.v += (-k * (self.x - to) - 2.0 * z * k.sqrt() * self.v) * dt;
        self.x += self.v * dt;
    }
}

#[derive(Default)]
pub struct Mascot {
    pub t: f32, idle: f32, squash: Spring, hop: Spring, rx: Spring, ry: Spring, lx: Spring, ly: Spring,
    to: (f32, f32), next: f32, pet: f32, poke: f32, say: &'static str, said: f32, seed: u32,
    pub files: usize, pub happy: bool, pub busy: bool,
}

impl Mascot {
    fn rand(&mut self) -> f32 { self.seed = self.seed.wrapping_mul(1664525).wrapping_add(1013904223); (self.seed >> 8) as f32 / 16777216.0 }
    fn whisper(&mut self, l: &[&'static str]) { let i = (self.rand() * l.len() as f32) as usize; self.say = l[i.min(l.len() - 1)]; self.said = 3.0; }
    pub fn thought(&self) -> Option<(&'static str, f32)> { (self.said > 0.0).then(|| (self.say, (self.said.min(3.0 - self.said) * 4.0).clamp(0.0, 1.0))) }
    fn sleepy(&self) -> bool { self.idle > 20.0 && self.files == 0 && !self.busy }
    pub fn poke(&mut self) {
        (self.idle, self.poke, self.squash.x, self.hop.v) = (0.0, 1.15, 0.32, -220.0);
        self.whisper(&["eep!", "hey! tickles", "squish!", "boop!", "heya!", "careful, i'm jelly"]);
    }
    pub fn pet(&mut self) {
        if self.pet <= 0.0 { self.whisper(&["mm, cozy", "purr...", "warm hands", "nice..."]) }
        (self.idle, self.pet) = (0.0, 1.5);
    }
    pub fn loaded(&mut self, n: usize) {
        if n > self.files {
            (self.idle, self.squash.x) = (0.0, (0.2 + n as f32 * 0.045).min(0.42));
            self.whisper(match n { 1 => &["got it!", "nice and light"], 2 => &["ooh, two!", "steady now"], 3 => &["wobble wobble", "don't sneeze"], _ => &["hngh so heavy", "my little arms!"] });
        } else if n == 0 && self.files > 0 { self.hop.v = -170.0; self.whisper(&["whew! all light"]) }
        self.files = n;
    }
    /// `gaze` is where the pointer is, -1..1 from the mascot.
    pub fn step(&mut self, dt: f32, gaze: Option<(f32, f32)>) {
        self.t += dt; self.idle += dt; self.pet -= dt; self.poke -= dt; self.said -= dt; self.next -= dt;
        if gaze.is_some() && !self.sleepy() { self.idle = self.idle.min(19.0) }
        if self.next <= 0.0 && !self.sleepy() {
            self.next = 2.4 + self.rand() * 2.2;
            let m = if self.files > 2 { 9.0 } else { 22.0 };
            self.to = ((self.rand() * 2.0 - 1.0) * m, (self.rand() * 2.0 - 1.0) * 8.0);
            if self.said <= 0.0 && self.files == 0 && self.rand() < 0.34 { self.whisper(&["hm?", "ooh, warm", "just stretchin'", "boop me", "quiet day...", "i'm listening", "who's nearby?"]) }
        }
        let to = if self.sleepy() { (0.0, 0.0) } else { self.to };
        let look = gaze.unwrap_or(((to.0 - self.rx.x) / 22.0, (to.1 - self.ry.x) / 16.0));
        for _ in 0..4 {
            let h = dt / 4.0;
            self.squash.go(if self.pet > 0.0 { 0.14 } else { 0.0 }, 340.0, 0.42, h);
            self.hop.go(0.0, 300.0, 0.45, h);
            self.rx.go(to.0, 14.0, 1.0, h); self.ry.go(to.1, 14.0, 1.0, h);
            self.lx.go(look.0.clamp(-0.9, 0.9), 220.0, 0.8, h); self.ly.go(look.1.clamp(-0.7, 0.7), 220.0, 0.8, h);
        }
    }
}

fn mix(a: u32, b: u32, k: f32) -> u32 {
    [16, 8, 0].iter().fold(0, |o, s| o | ((((a >> s) & 255) as f32 * (1.0 - k) + ((b >> s) & 255) as f32 * k) as u32) << s)
}
fn paint(c: u32, a: f32) -> Paint<'static> {
    let mut p = Paint::default();
    p.set_color_rgba8((c >> 16) as u8, (c >> 8) as u8, c as u8, (a.clamp(0.0, 1.0) * 255.0) as u8);
    p.anti_alias = true;
    p
}

/// Centre and radii of the body, so curves can be written in the phone's coordinates.
#[derive(Clone, Copy)]
struct Body { x: f32, y: f32, rx: f32, ry: f32 }
impl Body {
    fn at(&self, x: f32, y: f32) -> (f32, f32) { (self.x + x * self.rx, self.y + y * self.ry) }
    fn curves(&self, from: (f32, f32), c: &[[f32; 6]]) -> Option<Path> {
        let mut b = PathBuilder::new();
        let p = self.at(from.0, from.1);
        b.move_to(p.0, p.1);
        for v in c { let (a, m, d) = (self.at(v[0], v[1]), self.at(v[2], v[3]), self.at(v[4], v[5])); b.cubic_to(a.0, a.1, m.0, m.1, d.0, d.1); }
        b.close();
        b.finish()
    }
    /// Tapered limb: a run of circles from root to tip, bent through `bend`.
    fn limb(&self, root: (f32, f32), tip: (f32, f32), bend: (f32, f32), r0: f32, r1: f32) -> Option<Path> {
        let (a, b, c) = (self.at(root.0, root.1), self.at(bend.0, bend.1), self.at(tip.0, tip.1));
        let mut p = PathBuilder::new();
        for i in 0..=14 {
            let s = i as f32 / 14.0;
            let q = |a: f32, b: f32, c: f32| a * (1.0 - s) * (1.0 - s) + b * 2.0 * s * (1.0 - s) + c * s * s;
            p.push_circle(q(a.0, b.0, c.0), q(a.1, b.1, c.1), r1 + (r0 - r1) * (1.0 - s) * (1.0 - s));
        }
        p.finish()
    }
}

/// Glossy union of shapes: halo stroke, radial core, rim of light measured from the outer edge.
fn blob(px: &mut Pixmap, s: f32, parts: &[Path], b: Body, u: f32, c: u32, light: u32) {
    let (w, h) = (px.width(), px.height());
    let ts = Transform::from_scale(s, s);
    let Some(mut m) = Mask::new(w, h) else { return };
    for p in parts {
        px.stroke_path(p, &paint(c, 0.18), &Stroke { width: u * 0.12, line_join: LineJoin::Round, ..Default::default() }, ts, None);
        m.fill_path(p, FillRule::Winding, true, ts);
    }
    let x0 = (((b.x - u * 2.0) * s).max(0.0)) as usize;
    let y0 = (((b.y - u * 2.0) * s).max(0.0)) as usize;
    let bw = ((u * 4.0 * s) as usize).min((w as usize).saturating_sub(x0));
    let bh = ((u * 4.0 * s) as usize).min((h as usize).saturating_sub(y0));
    // two-pass distance to the edge of the union
    let mut d: Vec<f32> = (0..bw * bh).map(|i| if m.data()[(y0 + i / bw) * w as usize + x0 + i % bw] > 127 { 1e4 } else { 0.0 }).collect();
    for rev in [false, true] {
        for n in 0..bw * bh {
            let i = if rev { bw * bh - 1 - n } else { n };
            let (x, y) = (i % bw, i / bw);
            if x == 0 || y == 0 || x + 1 >= bw || y + 1 >= bh { continue }
            let near = if rev { [i + 1, i + bw, i + bw + 1, i + bw - 1] } else { [i - 1, i - bw, i - bw - 1, i - bw + 1] };
            for (k, j) in near.into_iter().enumerate() { d[i] = d[i].min(d[j] + if k < 2 { 1.0 } else { 1.414 }) }
        }
    }
    let deep = mix(c, 0x3A0818, 0.28);
    let mid = mix(deep, c, 0.6);
    let (gx, gy) = b.at(0.0, -0.3);
    for i in 0..bw * bh {
        let (x, y) = (x0 + i % bw, y0 + i / bw);
        let cov = m.data()[y * w as usize + x] as f32 / 255.0;
        if cov == 0.0 { continue }
        let r = ((x as f32 / s - gx).hypot(y as f32 / s - gy) / (u * 1.25)).min(1.0);
        let mut col = if r < 0.45 { mix(deep, mid, r / 0.45) } else { mix(mid, light, (r - 0.45) / 0.55) };
        for (rim, a) in [(0.15, 0.10), (0.085, 0.16), (0.035, 0.35)] { if d[i] / s < u * rim { col = mix(col, light, a) } }
        let o = (y * w as usize + x) * 4;
        for (j, v) in px.data_mut()[o..o + 3].iter_mut().enumerate() { *v = (*v as f32 * (1.0 - cov) + ((col >> (16 - 8 * j)) & 255) as f32 * cov) as u8 }
    }
}

pub fn draw(px: &mut Pixmap, s: f32, x: f32, y: f32, u: f32, c: u32, m: &Mascot) {
    let ts = Transform::from_scale(s, s);
    let t = m.t;
    let (asleep, petted, happy) = (m.sleepy(), m.pet > 0.0, m.happy || m.busy);
    let k = u / 62.0;
    let hop = if happy { (t * 7.0).sin().abs() } else if !asleep && t % 4.0 < 0.7 { (t % 4.0 / 0.35 * std::f32::consts::PI).sin().abs() } else { 0.0 };
    let walking = !asleep && m.rx.v.abs() > 4.0;
    let squash = (m.squash.x + (t * 1.8).sin() * 0.03 + if asleep { 0.1 } else { 0.0 }).clamp(-0.25, 0.4);
    let (rx, ry) = (u * (1.0 + squash * 0.5), u * (1.0 - squash * 0.5));
    let ground = y + m.ry.x * k + u * 0.82;
    let b = Body { x: x + m.rx.x * k, y: ground - ry * 0.82 - hop * u * 0.16 + m.hop.x * k, rx, ry };
    let warm = if (c & 255) > (c >> 16) & 255 { 0xD8F6FF } else { 0xFFD45A };
    let (light, glow) = (mix(c, warm, 0.35), mix(c, warm, 0.85));

    for (cx, cy, r, a, flat) in [(b.x, b.y, u * 2.3, 0.33, 1.0), (b.x, ground, u * 1.3, 0.55, 0.16)] {
        let mut p = paint(c, a);
        if let Some(g) = RadialGradient::new(Point::from_xy(cx, 0.0), Point::from_xy(cx, 0.0), r,
            vec![GradientStop::new(0.0, Color::from_rgba8((c >> 16) as u8, (c >> 8) as u8, c as u8, (a * 255.0) as u8)), GradientStop::new(1.0, Color::TRANSPARENT)],
            SpreadMode::Pad, Transform::identity()) { p.shader = g }
        if let Some(path) = PathBuilder::from_circle(cx, 0.0, r) { px.fill_path(&path, &p, FillRule::Winding, Transform::from_row(s, 0.0, 0.0, s * flat, 0.0, s * cy), None) }
    }

    let mut parts = Vec::new();
    parts.extend(b.curves((0.0, -0.7), &[[0.58, -0.7, 1.0, -0.28, 1.0, 0.18], [1.0, 0.56, 0.66, 0.7, 0.0, 0.7], [-0.66, 0.7, -1.0, 0.56, -1.0, 0.18], [-1.0, -0.28, -0.58, -0.7, 0.0, -0.7]]));
    for side in [-1.0f32, 1.0] {
        let up = if walking { (t * 11.0 + side * 1.57).sin().max(0.0) } else { hop * 0.5 };
        parts.extend(b.limb((side * 0.40, 0.48), (side * 0.43, 0.70 - up * 0.14), (side * 0.41, 0.62), u * 0.23, u * 0.20));
        if m.files == 0 && !petted {
            let reach = if happy { 0.9 } else if m.poke > 0.0 { 0.6 } else { 0.0 };
            let sw = if happy { (t * 12.0).sin() * 0.16 } else { (t * 2.4 + side).sin() * 0.035 };
            parts.extend(b.limb((side * 0.76, 0.18), (side * (0.98 + 0.22 * reach), 0.38 - 0.44 * reach - sw), (side * (0.98 + 0.1 * reach), 0.25 - 0.14 * reach), u * 0.27, u * 0.21));
        }
    }
    blob(px, s, &parts, b, u, c, light);
    if m.files == 0 {
        let sway = (t * 2.8).sin() * 0.03 - m.rx.v * 0.003 + if asleep { 0.14 } else { 0.0 };
        let tuft = b.curves((-0.27, -0.68), &[[-0.36, -0.86, -0.24, -1.04, -0.06, -1.13], [0.07, -1.21, 0.24, -1.22, 0.23, -1.13], [0.22, -1.08, 0.17, -1.07, 0.20, -1.0], [0.25, -0.88, 0.46, -0.90, 0.62, -0.76], [0.75, -0.64, 0.77, -0.48, 0.72, -0.36], [0.45, -0.55, 0.10, -0.68, -0.27, -0.68]]);
        let (px0, py0) = b.at(0.2, -0.66);
        if let Some(p) = tuft.and_then(|p| p.transform(Transform::from_rotate_at(sway * 57.3, px0, py0))) { blob(px, s, &[p], b, u, c, light) }
    }

    let (fx, fy) = (m.lx.x * 0.14, 0.14 + m.ly.x * 0.1 + if asleep { 0.08 } else { 0.0 });
    let pen = Stroke { width: u * 0.065, line_cap: LineCap::Round, line_join: LineJoin::Round, ..Default::default() };
    let line = |px: &mut Pixmap, a: (f32, f32), q: (f32, f32), z: (f32, f32)| {
        let mut p = PathBuilder::new();
        p.move_to(a.0, a.1); p.quad_to(q.0, q.1, z.0, z.1);
        if let Some(p) = p.finish() { px.stroke_path(&p, &paint(glow, 1.0), &pen, ts, None) }
    };
    let oval = |px: &mut Pixmap, x: f32, y: f32, w: f32, h: f32, a: f32| {
        if let Some(p) = Rect::from_xywh(x - w / 2.0, y - h / 2.0, w, h.max(0.5)).and_then(PathBuilder::from_oval) { px.fill_path(&p, &paint(glow, a), FillRule::Winding, ts, None) }
    };
    let blink = t % 3.6 < 0.14;
    let wink = m.files == 0 && t % 13.0 > 12.2;
    for side in [-1.0f32, 1.0] {
        let (ex, ey) = b.at(fx + side * 0.37, fy);
        let e = u * 0.11;
        oval(px, ex, ey, e * 4.0, e * 4.6, 0.12);
        if m.files > 2 { line(px, (ex + side * e, ey - e), (ex - side * e * 1.6, ey), (ex + side * e, ey + e)) }
        else if happy || petted { line(px, (ex - e * 1.2, ey + e * 0.5), (ex, ey - e * 1.4), (ex + e * 1.2, ey + e * 0.5)) }
        else if asleep || (wink && side < 0.0) { line(px, (ex - e, ey), (ex, ey + e), (ex + e, ey)) }
        else { let wide = if m.poke > 0.0 { 1.25 } else { 1.0 }; oval(px, ex, ey, e * 1.6 * wide, e * 2.7 * wide * if blink { 0.1 } else { 1.0 }, 1.0) }
        if petted || m.poke > 0.0 || m.happy { let (cx, cy) = b.at(fx + side * 0.62, fy + 0.12); oval(px, cx, cy, u * 0.3, u * 0.18, 0.4) }
    }
    let (mx, my) = b.at(fx, fy + 0.07);
    let w = u * 0.14;
    line(px, (mx - w, my), (mx - w / 2.0, my + w * 0.8), (mx, my));
    line(px, (mx, my), (mx + w / 2.0, my + w * 0.8), (mx + w, my));

    if asleep {
        for i in 0..2 {
            let p = (t * 0.35 + i as f32 * 0.5) % 1.0;
            let (ox, oy) = b.at(0.8 + p * 0.5, -0.8 - p * 0.7);
            let z = u * (0.07 + p * 0.08);
            line(px, (ox - z, oy - z), (ox, oy - z), (ox + z, oy - z));
            line(px, (ox + z, oy - z), (ox, oy), (ox - z, oy + z));
            line(px, (ox - z, oy + z), (ox, oy + z), (ox + z, oy + z));
        }
    }
    // files stacked on its head, hugged from both sides
    for i in 0..m.files.min(5) {
        let (hx, hy) = b.at(0.0, -0.78);
        let (cw, ch) = (u * 1.1, u * 0.34);
        let cx = hx + (t * 2.5 + i as f32 * 0.35).sin() * i as f32 * u * 0.03;
        if let Some(r) = Rect::from_xywh(cx - cw / 2.0, hy - ch - i as f32 * ch * 0.86, cw, ch) {
            let p = PathBuilder::from_rect(r);
            px.fill_path(&p, &paint(0xFFD3BF, 0.96), FillRule::Winding, ts, None);
            px.stroke_path(&p, &paint(0x8A4A3A, 0.4), &Stroke { width: 1.0, ..Default::default() }, ts, None);
        }
    }
    if m.files > 0 {
        let arms: Vec<_> = [-1.0f32, 1.0].iter().filter_map(|&d| b.limb((d * 0.82, 0.10), (d * 0.80, -0.66), (d * 1.22, -0.30), u * 0.22, u * 0.22)).collect();
        for p in &arms { px.fill_path(p, &paint(light, 1.0), FillRule::Winding, ts, None) }
    }
}
