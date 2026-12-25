package com.ember.app.ui

import android.graphics.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import kotlin.math.*
import kotlin.random.Random

/**
 * Ember's projection: a scene painted in greys on a tiny bitmap, one pixel per dot, then shown as a fixed
 * lattice. Position never changes; size, strength and tint carry the art and the depth.
 */
class Figment(private val cols: Int) {
    private enum class Scene { LOUNGE, BEDROOM, RAIN, CLOUDS, MEADOW, PADDY, SNOW }

    var tick by mutableLongStateOf(0L)
    private var gloomy = false
    private var glad = false
    private var scene: Scene? = null
    private var period = 0L
    private var born = 0L
    private var bmp: Bitmap? = null
    private var art = Canvas()
    private var px = IntArray(0)
    private var bins = emptyArray<FloatArray>()
    private val used = IntArray(LEVELS)
    private var shown = FloatArray(0)
    private var last = 0L
    private var delivered = false
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private val seed = Random(7).let { r -> FloatArray(1024) { r.nextFloat() } }

    /** What happened to Ember lately; it colours the next scene, never the current one. */
    fun feel(sad: Boolean, happy: Boolean) {
        if (sad) { gloomy = true; glad = false }
        if (happy) { glad = true; gloomy = false }
    }

    private fun choose() {
        val k = System.currentTimeMillis() / 480_000L
        if (scene != null && k == period) return
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val pool = when {
            gloomy -> listOf(Scene.RAIN)
            glad -> listOf(Scene.MEADOW)
            hour in 5..10 -> listOf(Scene.PADDY, Scene.CLOUDS, Scene.MEADOW)
            hour in 11..16 -> listOf(Scene.MEADOW, Scene.CLOUDS, Scene.PADDY, Scene.LOUNGE)
            hour in 17..20 -> listOf(Scene.LOUNGE, Scene.CLOUDS, Scene.RAIN)
            else -> listOf(Scene.BEDROOM, Scene.LOUNGE, Scene.SNOW, Scene.RAIN)
        }
        scene = pool.filter { it != scene }.ifEmpty { pool }.random(Random(k))
        period = k; born = tick; delivered = glad; gloomy = false; glad = false
    }

    private fun g(v: Int) { pen.color = Color.rgb(v, v, v); pen.style = Paint.Style.FILL }
    private fun box(l: Float, t: Float, r: Float, b: Float, v: Int, round: Float = 1.5f) {
        g(v); art.drawRoundRect(l, t, r, b, round, round, pen)
    }
    private fun disc(x: Float, y: Float, rad: Float, v: Int) { g(v); art.drawCircle(x, y, rad, pen) }
    private fun line(x: Float, y: Float, x2: Float, y2: Float, v: Int, w: Float = 1f) {
        g(v); pen.strokeWidth = w; art.drawLine(x, y, x2, y2, pen)
    }
    /** A dim rolling body with a lit crest, so hills read as shapes and not a wall of dots. */
    private fun hill(base: Float, amp: Float, phase: Float, v: Int, w: Float, h: Float) {
        path.rewind()
        var x = -4f
        while (x <= w + 4) {
            val y = base + sin(x * .06f + phase) * amp
            if (x < 0) path.moveTo(x, y) else path.lineTo(x, y)
            x += 2
        }
        g((v * 1.7f).toInt().coerceAtMost(200)); pen.style = Paint.Style.STROKE; pen.strokeWidth = 1.4f
        val crest = Path(path)
        path.lineTo(w + 4, h); path.lineTo(-4f, h); path.close()
        pen.style = Paint.Style.FILL; g(v / 3); art.drawPath(path, pen)
        g((v * 1.7f).toInt().coerceAtMost(200)); pen.style = Paint.Style.STROKE; art.drawPath(crest, pen)
    }
    /** Sleepy happy face, carved out of whatever is under it. */
    private fun face(x: Float, y: Float, s: Float) {
        box(x - 2.8f * s, y, x - 1.2f * s, y + s, 0, s); box(x + 1.2f * s, y, x + 2.8f * s, y + s, 0, s)
        box(x - .8f * s, y + 1.8f * s, x + .8f * s, y + 2.8f * s, 0, s)
    }
    private fun cloud(x: Float, y: Float, s: Float, v: Int, grow: Float) {
        val r = s * grow
        disc(x - r * 1.3f, y, r, v); disc(x, y - r * .7f, r * 1.5f, v); disc(x + r * 1.5f, y - r * .1f, r * 1.1f, v)
        box(x - r * 2.3f, y, x + r * 2.6f, y + r, v, r)
        if (r > 4f) face(x, y - r * .7f, r * .28f)
    }
    private fun tree(x: Float, base: Float, s: Float, v: Int, t: Float) {
        val sway = sin(t * .4f + x) * s * .25f
        line(x, base, x + sway * .5f, base - 4 * s, v / 2, s)
        disc(x + sway, base - 6 * s, 3.2f * s, v); disc(x - 2 * s + sway, base - 4.6f * s, 2 * s, v); disc(x + 2 * s + sway, base - 4.6f * s, 2 * s, v)
    }
    private fun house(x: Float, base: Float, s: Float, t: Float) {
        box(x - 4 * s, base - 5 * s, x + 4 * s, base, 110, s)
        path.rewind(); path.moveTo(x - 5.5f * s, base - 5 * s); path.lineTo(x, base - 10 * s); path.lineTo(x + 5.5f * s, base - 5 * s); path.close()
        g(170); art.drawPath(path, pen)
        box(x - 2.8f * s, base - 3.8f * s, x - .8f * s, base - 1.8f * s, 255); box(x + s, base - 3 * s, x + 2.8f * s, base, 30)
        for (i in 0 until 3) { val a = (t * .12f + i / 3f) % 1f; disc(x + 3 * s + sin(a * 5) * s, base - (9 + a * 9) * s, (.5f + a) * s, ((1 - a) * 90).toInt()) }
    }
    /** A round little animal: a cat with ears, or a sheep with a woolly back. It breathes. */
    private fun critter(x: Float, base: Float, s: Float, t: Float, wool: Boolean) {
        val puff = sin(t * 1.3f) * .2f * s
        box(x - 4 * s, base - 4 * s - puff, x + 4 * s, base, 150, 2.5f * s)
        if (wool) for (i in -2..2) disc(x + i * 1.8f * s, base - 3.8f * s - puff, 1.5f * s, 175)
        disc(x + 3.2f * s, base - 4 * s, 2.8f * s, 225)
        for (e in floatArrayOf(1.4f, 5f)) {
            if (wool) disc(x + e * s, base - 5.4f * s, s, 120)
            else { path.rewind(); path.moveTo(x + (e - 1) * s, base - 5.5f * s); path.lineTo(x + e * s, base - 8.4f * s); path.lineTo(x + (e + 1) * s, base - 5.5f * s); path.close(); g(225); art.drawPath(path, pen) }
        }
        face(x + 3.2f * s, base - 4.4f * s, .65f * s)
        if (!wool) line(x - 3.5f * s, base - 2 * s, x - 6 * s, base - (4 + sin(t * .9f)) * s, 150, 1.4f * s)
    }
    private fun now(): Float {
        val c = java.util.Calendar.getInstance()
        return c.get(java.util.Calendar.HOUR_OF_DAY) + c.get(java.util.Calendar.MINUTE) / 60f
    }
    /** Sun from 6 to 18, crescent otherwise, crossing the sky between [x0] and [x1]. */
    private fun sky(x0: Float, x1: Float, base: Float, lift: Float, rad: Float) {
        val hour = now()
        val day = hour >= 6f && hour < 18f
        val p = ((hour + 6f) % 12f) / 12f
        val x = x0 + (x1 - x0) * p
        val y = base - sin(p * PI.toFloat()) * lift
        disc(x, y, rad * 1.2f, 255)
        if (day) face(x, y - rad * .2f, rad * .24f) else disc(x + rad * .7f, y - rad * .5f, rad, 0)
    }
    private fun clock(x: Float, y: Float, u: Float) {
        disc(x, y, 6 * u, 150); disc(x, y, 5 * u, 20)
        val hour = now()
        fun hand(turn: Float, len: Float) {
            val a = turn * 2 * PI.toFloat()
            line(x, y, x + sin(a) * len, y - cos(a) * len, 255, u)
        }
        hand(hour / 12f, 2.8f * u); hand(hour % 1f, 4.3f * u)
    }

    /** [w] x [h] is the lattice, [f] the floor row under Ember, [t] seconds. */
    private fun paint(w: Float, h: Float, f: Float, t: Float) {
        val u = w / 64f
        val mid = w / 2
        fun window(x: Float, y: Float) {
            box(x, y, x + 18 * u, y + 22 * u, 140); box(x + u, y + u, x + 17 * u, y + 21 * u, 0, 0f)
            val hour = now()
            if (hour < 6f || hour >= 18f) for (i in 0 until 14) disc(x + 2 * u + seed[i] * 14 * u, y + 2 * u + seed[i + 20] * 18 * u, .5f, (110 + 100 * sin(t * .8f + i * 3)).toInt())
            sky(x + 4 * u, x + 14 * u, y + 17 * u, 12 * u, 2.5f * u)
            line(x + 9 * u, y, x + 9 * u, y + 22 * u, 110); line(x, y + 11 * u, x + 18 * u, y + 11 * u, 110)
        }
        fun floor() {
            for (i in -8..8) line(mid + i * 3 * u, f, mid + i * 11 * u, f + 28 * u, 45, .6f)
            for (i in 0..5) line(0f, f + i * i * u + u, w, f + i * i * u + u, 55, .6f)
        }
        when (scene) {
            Scene.LOUNGE -> {
                floor(); window(4 * u, f - 46 * u); clock(32 * u, f - 40 * u, u)
                // one frame on the wall for each phone Ember has met
                for (i in 0 until min(com.ember.app.Friends.all.size, 6)) {
                    val x = (25 + i % 3 * 8) * u; val y = f - (30 - i / 3 * 8) * u
                    box(x, y, x + 6 * u, y + 6 * u, 130); disc(x + 3 * u, y + 3.5f * u, 1.8f * u, 255)
                }
                box(mid - 23 * u, f - 17 * u, mid + 23 * u, f - 2 * u, 85, 4 * u)
                for (i in -1..1) box(mid + (i * 14 - 6.5f) * u, f - 15 * u, mid + (i * 14 + 6.5f) * u, f - 6 * u, 120, 3 * u)
                box(mid - 22 * u, f - 6 * u, mid + 22 * u, f + u, 170, 2 * u)
                for (s in intArrayOf(-1, 1)) box(mid + s * 23 * u - 3 * u, f - 11 * u, mid + s * 23 * u + 3 * u, f + 2 * u, 215, 3 * u)
                critter(mid + 10 * u, f - 6 * u, 1.1f * u, t, false)
                line(55 * u, f - 34 * u, 55 * u, f, 150, u)
                disc(55 * u, f - 34 * u, 11 * u, 40); box(51 * u, f - 39 * u, 59 * u, f - 32 * u, 255, 2 * u)
                box(2 * u, f - 6 * u, 8 * u, f + 3 * u, 180)
                for (i in 0 until 9) line(5 * u, f - 6 * u, 5 * u + (i - 4) * 1.6f * u + sin(t * .5f + i) * u, f - (12 + seed[i] * 9) * u, 150, 1.3f * u)
            }
            Scene.BEDROOM -> {
                floor(); window(40 * u, f - 48 * u); clock(22 * u, f - 38 * u, u)
                box(5 * u, f - 22 * u, 11 * u, f + 2 * u, 190, 2 * u)
                box(10 * u, f - 7 * u, 56 * u, f, 110, 2 * u)
                box(12 * u, f - 13 * u, 24 * u, f - 7 * u, 230, 3 * u)
                box(24 * u, f - 11 * u, 57 * u, f - 3 * u, 160, 4 * u)
                for (i in 0 until 7) line((27 + i * 4.5f) * u, f - 11 * u, (25 + i * 4.5f) * u, f - 3 * u, 100)
                critter(42 * u, f - 10 * u, u, t, false)
                box(10 * u, f, 13 * u, f + 4 * u, 90); box(53 * u, f, 56 * u, f + 4 * u, 90)
            }
            Scene.RAIN -> {
                for (i in 0..2) cloud(((i * 30 + t * (1 + i)) % 94 - 15) * u, f - (48 - i % 2 * 5) * u, 7 * u, 55 + i * 20, 1f)
                hill(f - 6 * u, 3 * u, 1f, 30, w, h); box(0f, f + u, w, h, 22, 0f)
                house(12 * u, f, u, t); critter(50 * u, f + 2 * u, u, t, false)
                for (i in 0 until 130) {
                    val z = .4f + seed[i] * .6f
                    val y = (seed[i + 200] * h + t * 75 * u * z) % h
                    val x = (seed[i + 400] * w + y * .12f) % w
                    if (y < f + z * 14 * u) line(x, y, x + .35f * z, y + 3.5f * u * z, (255 * z).toInt(), .8f)
                }
                pen.style = Paint.Style.STROKE; pen.strokeWidth = .8f
                for (i in 0 until 16) {
                    val a = (t * 1.3f + seed[i + 60]) % 1f
                    val v = ((1 - a) * 200).toInt()
                    val x = seed[i + 80] * w; val y = f + seed[i + 100] * 14 * u
                    pen.color = Color.rgb(v, v, v); art.drawOval(x - a * 5 * u, y - a * 1.2f * u, x + a * 5 * u, y + a * 1.2f * u, pen)
                }
            }
            Scene.CLOUDS -> {
                sky(6 * u, w - 6 * u, f - 20 * u, 32 * u, 5 * u)
                val grow = .35f + .65f * (.5f - .5f * cos(t * .05f))
                for (i in 0 until 5) cloud(((seed[i + 30] * w + t * (.8f + i * .35f) * u) % (w + 30 * u)) - 15 * u, f - (52 - i * 9) * u, (3 + i) * u, 60 + i * 35, grow)
                hill(f + 2 * u, 3 * u, 2f, 70, w, h); house(13 * u, f + 3 * u, u, t); hill(f + 13 * u, 3 * u, 4f, 100, w, h)
                tree(50 * u, f + 13 * u, 1.2f * u, 140, t); tree(58 * u, f + 14 * u, .8f * u, 110, t)
            }
            Scene.MEADOW -> {
                sky(6 * u, w - 6 * u, f - 22 * u, 28 * u, 5 * u)
                // what was just sent is still in the air
                if (delivered) for (i in 0 until 3) {
                    val x = ((t * 6 + i * 23) % 84 - 10) * u; val y = f - (30 + i * 7) * u + sin(t + i) * 2 * u
                    line(x, y, x - 7 * u, y - 3 * u, 255); line(x, y, x - 6 * u, y + 2 * u, 255); line(x - 7 * u, y - 3 * u, x - 6 * u, y + 2 * u, 200)
                }
                for (i in 0 until 3) cloud(((i * 27 + t) % 90 - 12) * u, f - (44 + i * 4) * u, 3.5f * u, 75, 1f)
                hill(f - 14 * u, 5 * u, .5f, 35, w, h); hill(f - 5 * u, 4 * u, 3f, 60, w, h); hill(f + 3 * u, 2 * u, 5f, 45, w, h)
                tree(9 * u, f + u, 1.3f * u, 130, t); critter(48 * u, f + 9 * u, 1.2f * u, t, true)
                for (i in 0 until 70) {
                    val d = seed[i]; val x = seed[i + 170] * w; val y = f + 2 * u + d * 24 * u
                    val tip = x + (sin(t * 1.1f - x * .08f) + .4f) * (1 + d * 2) * u
                    val top = y - (2 + d * 5) * u
                    line(x, y, tip, top, (80 + d * 140).toInt(), .7f)
                    if (i % 5 == 0) { for (p in 0..4) disc(tip + cos(p * 1.26f) * (.8f + d) * u, top + sin(p * 1.26f) * (.8f + d) * u, (.4f + d * .6f) * u, 210); disc(tip, top, .5f * u, 255) }
                }
                for (i in 0 until 3) {
                    val x = mid + sin(t * .23f + i * 2) * 26 * u; val y = f - (14 + i * 4) * u + sin(t * .9f + i) * 3 * u
                    disc(x, y, u * (.5f + .6f * abs(sin(t * 7 + i))), 255)
                }
            }
            Scene.PADDY -> {
                val sky = f - 16 * u
                sky(6 * u, w - 6 * u, sky - 2 * u, 26 * u, 5 * u)
                hill(sky, 2 * u, 2.4f, 70, w, h); box(0f, sky + 2 * u, w, h, 18, 0f)
                house(52 * u, sky + 3 * u, .8f * u, t); tree(10 * u, sky + 3 * u, u, 120, t)
                // furrows run to one vanishing point, seedlings grow toward the viewer
                for (row in 0 until 11) {
                    val d = (row / 11f).pow(1.7f)
                    val y = sky + 3 * u + d * 46 * u
                    line(0f, y + u * d, w, y + u * d, 40, .6f)
                    for (i in -12..12) {
                        val x = mid + i * (2.5f + d * 11) * u
                        if (x < 0 || x > w) continue
                        val sway = sin(t * 1.2f - x * .06f + row) * (.5f + d * 2) * u
                        for (s in -1..1) line(x, y, x + s * (.6f + d * 2) * u + sway, y - (1.2f + d * 5) * u, (90 + d * 165).toInt(), .5f + d * .5f)
                    }
                }
                for (i in 0 until 4) {
                    val x = ((t * 2.2f + i * 5) % 80 - 8) * u; val y = f - (44 - i % 2 * 3) * u
                    val flap = sin(t * 4 + i) * 1.3f * u
                    line(x - 2 * u, y - flap, x, y, 190); line(x, y, x + 2 * u, y - flap, 190)
                }
            }
            Scene.SNOW -> {
                hill(f - 10 * u, 4 * u, 4f, 35, w, h)
                for (i in 0 until 5) {
                    val x = (4 + i * 14 + seed[i] * 5) * u; val base = f - (5 - i % 2 * 3) * u
                    for (j in 0..3) { path.rewind(); path.moveTo(x, base - (19 - j * 3) * u); path.lineTo(x - (3 + j) * u, base - (11 - j * 3) * u); path.lineTo(x + (3 + j) * u, base - (11 - j * 3) * u); path.close(); g(70); art.drawPath(path, pen) }
                }
                // the drift builds for as long as it keeps snowing
                hill(f + 4 * u - min(t * .04f, 4f) * u, 1.5f * u, 1f, 90, w, h)
                val gust = sin(t * .17f) * 8 * u + sin(t * .53f) * 3 * u
                disc(mid + 20 * u, f + u, 5 * u, 190); disc(mid + 20 * u, f - 6 * u, 3.6f * u, 230); face(mid + 20 * u, f - 7 * u, .8f * u)
                for (i in 0 until 220) {
                    val z = .3f + seed[i] * .7f
                    val y = (seed[i + 250] * h + t * 9 * u * z) % h
                    val x = ((seed[i + 500] * w + gust * z + sin(t * z + i) * 2 * u) % w + w) % w
                    if (y < f + z * 6 * u) disc(x, y, (.25f + z * z * .7f) * u, (255 * z).toInt())
                }
            }
            null -> {}
        }
    }

    /** [presence] 0..1: a slow, uneven swell in and out. Scene changes morph instead of blinking. */
    fun draw(out: Canvas, width: Float, height: Float, anchor: Offset, r: Float, color: Int, hot: Int, presence: Float) {
        choose()
        val cell = width / cols
        val rows = (height / cell).toInt() + 1
        if (bmp?.height != rows) {
            bmp = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888).also { art = Canvas(it) }
            px = IntArray(cols * rows)
            bins = Array(LEVELS) { FloatArray(cols * rows * 2) }
            shown = FloatArray(cols * rows)
        }
        val map = bmp ?: return
        map.eraseColor(Color.BLACK)
        paint(cols.toFloat(), rows.toFloat(), (anchor.y + r * .95f) / cell, (tick - born) / 1000f)
        map.getPixels(px, 0, cols, 0, 0, cols, rows)

        val dt = ((tick - last) / 1000f).coerceIn(0f, .05f)
        last = tick
        // slow while a new scene settles in, then quick enough that rain and snow don't smear
        val settled = ((tick - born) / 9000f).coerceIn(0f, 1f).let { it * it * it }
        val clear = r * 1.5f
        fun at(x: Int, y: Int) = px[y.coerceIn(0, rows - 1) * cols + x.coerceIn(0, cols - 1)] and 255
        used.fill(0)
        for (y in 0 until rows) {
            val cy = (y + .5f) * cell
            val edge = min(y / (rows * .14f), (rows - y) / (rows * .16f)).coerceIn(0f, 1f)
            for (x in 0 until cols) {
                val i = y * cols + x
                val gate = seed[(i * 31) % seed.size] * .85f
                val here = ((presence * 1.85f - gate) / .9f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
                val cx = (x + .5f) * cell
                val near = (hypot(cx - anchor.x, cy - anchor.y) / clear).coerceIn(.3f, 1f)
                // outlines get a lift, mid tones get pushed down: crisper shapes, deeper space
                val rim = (abs(at(x + 1, y) - at(x - 1, y)) + abs(at(x, y + 1) - at(x, y - 1))) / 510f
                val raw = at(x, y) / 255f
                val target = ((raw * sqrt(raw) * .85f + raw * .15f + rim * raw * .35f) * near).coerceIn(0f, 1f) * edge
                val ease = dt * (.4f + seed[(i * 17) % seed.size])
                shown[i] += (target - shown[i]) * (ease + (1f - ease) * settled)
                val v = shown[i] * here
                if (here < .05f) continue
                val l = (v * (LEVELS - 1) + .5f).toInt()
                bins[l][used[l]++] = cx
                bins[l][used[l]++] = cy
            }
        }
        for (l in 0 until LEVELS) {
            val v = l / (LEVELS - 1f)
            // far is cool and faint, near is warm and large
            val tint = androidx.core.graphics.ColorUtils.blendARGB(color, hot, v)
            dot.color = tint
            if (v > .7f) {
                // soft halo under the brightest dots
                dot.alpha = (20 * v).toInt()
                dot.strokeWidth = cell * (.6f + 1.2f * v)
                out.drawPoints(bins[l], 0, used[l], dot)
                dot.color = tint
            }
            dot.alpha = (if (l == 0) 30 else (50 + 205 * v).toInt())
            dot.strokeWidth = cell * (.13f + .73f * v)
            out.drawPoints(bins[l], 0, used[l], dot)
        }
    }

    private companion object { const val LEVELS = 14 }
}
