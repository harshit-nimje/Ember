package com.ember.app.ui

import android.graphics.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import kotlin.math.*
import kotlin.random.Random

/**
 * Ember's projection: a scene painted in greys on a tiny bitmap, one pixel per dot, then shown as a fixed
 * lattice. Position never changes; size and strength carry the art and the depth.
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
        period = k; born = tick; gloomy = false; glad = false
    }

    private fun g(v: Int) { pen.color = Color.rgb(v, v, v); pen.style = Paint.Style.FILL }
    private fun box(l: Float, t: Float, r: Float, b: Float, v: Int, round: Float = 1.5f) {
        g(v); art.drawRoundRect(l, t, r, b, round, round, pen)
    }
    private fun disc(x: Float, y: Float, rad: Float, v: Int) { g(v); art.drawCircle(x, y, rad, pen) }
    private fun line(x: Float, y: Float, x2: Float, y2: Float, v: Int, w: Float = 1f) {
        g(v); pen.strokeWidth = w; art.drawLine(x, y, x2, y2, pen)
    }
    private fun hill(base: Float, amp: Float, phase: Float, v: Int, w: Float, h: Float) {
        path.rewind(); path.moveTo(0f, h)
        var x = 0f
        while (x <= w + 4) { path.lineTo(x, base + sin(x * .07f + phase) * amp + sin(x * .17f + phase * 2) * amp * .35f); x += 4 }
        path.lineTo(w + 4, h); path.close(); g(v); art.drawPath(path, pen)
    }
    private fun cloud(x: Float, y: Float, s: Float, v: Int, grow: Float) {
        for (i in 0 until 7) disc(x + (i - 3) * s * .7f, y - sin(i * .52f) * s * .7f + seed[i] * s * .3f, s * (.5f + seed[i + 9] * .6f) * grow, v)
    }

    /** [w] x [h] is the lattice, [f] the floor row under Ember, [t] seconds. */
    private fun paint(w: Float, h: Float, f: Float, t: Float) {
        val u = w / 64f
        val mid = w / 2
        fun window(x: Float, y: Float) {
            box(x, y, x + 18 * u, y + 22 * u, 140); box(x + u, y + u, x + 17 * u, y + 21 * u, 30, 0f)
            disc(x + 12 * u, y + 6 * u, 3 * u, 255); disc(x + 13.5f * u, y + 5 * u, 2.6f * u, 30)
            for (i in 0 until 14) disc(x + 2 * u + seed[i] * 14 * u, y + 2 * u + seed[i + 20] * 18 * u, .5f, (110 + 100 * sin(t * .8f + i * 3)).toInt())
            line(x + 9 * u, y, x + 9 * u, y + 22 * u, 110); line(x, y + 11 * u, x + 18 * u, y + 11 * u, 110)
        }
        fun floor() {
            for (i in -8..8) line(mid + i * 3 * u, f, mid + i * 11 * u, f + 28 * u, 45, .6f)
            for (i in 0..5) line(0f, f + i * i * u + u, w, f + i * i * u + u, 55, .6f)
        }
        when (scene) {
            Scene.LOUNGE -> {
                floor(); window(4 * u, f - 46 * u)
                box(mid - 23 * u, f - 17 * u, mid + 23 * u, f - 2 * u, 85, 4 * u)
                for (i in -1..1) box(mid + (i * 14 - 6.5f) * u, f - 15 * u, mid + (i * 14 + 6.5f) * u, f - 6 * u, 120, 3 * u)
                box(mid - 22 * u, f - 6 * u, mid + 22 * u, f + u, 170, 2 * u)
                for (s in intArrayOf(-1, 1)) box(mid + s * 23 * u - 3 * u, f - 11 * u, mid + s * 23 * u + 3 * u, f + 2 * u, 215, 3 * u)
                line(55 * u, f - 34 * u, 55 * u, f, 150, u)
                disc(55 * u, f - 34 * u, 11 * u, 40); box(51 * u, f - 39 * u, 59 * u, f - 32 * u, 255, 2 * u)
                box(2 * u, f - 6 * u, 8 * u, f + 3 * u, 180)
                for (i in 0 until 9) line(5 * u, f - 6 * u, 5 * u + (i - 4) * 1.6f * u + sin(t * .5f + i) * u, f - (12 + seed[i] * 9) * u, 150, 1.3f * u)
            }
            Scene.BEDROOM -> {
                floor(); window(40 * u, f - 48 * u)
                box(5 * u, f - 22 * u, 11 * u, f + 2 * u, 190, 2 * u)
                box(10 * u, f - 7 * u, 56 * u, f, 110, 2 * u)
                box(12 * u, f - 13 * u, 24 * u, f - 7 * u, 230, 3 * u)
                box(24 * u, f - 11 * u, 57 * u, f - 3 * u, 160, 4 * u)
                for (i in 0 until 7) line((27 + i * 4.5f) * u, f - 11 * u, (25 + i * 4.5f) * u, f - 3 * u, 100)
                box(10 * u, f, 13 * u, f + 4 * u, 90); box(53 * u, f, 56 * u, f + 4 * u, 90)
            }
            Scene.RAIN -> {
                for (i in 0..2) cloud(((i * 30 + t * (1 + i)) % 94 - 15) * u, f - (48 - i % 2 * 5) * u, 7 * u, 55 + i * 20, 1f)
                hill(f - 6 * u, 3 * u, 1f, 30, w, h); box(0f, f + u, w, h, 22, 0f)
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
                disc(48 * u, f - 45 * u, 9 * u, 35); disc(48 * u, f - 45 * u, 5 * u, 235)
                val grow = .35f + .65f * (.5f - .5f * cos(t * .05f))
                for (i in 0 until 5) cloud(((seed[i + 30] * w + t * (.8f + i * .35f) * u) % (w + 30 * u)) - 15 * u, f - (52 - i * 9) * u, (3 + i) * u, 60 + i * 35, grow)
                hill(f + 2 * u, 3 * u, 2f, 60, w, h); hill(f + 9 * u, 4 * u, 4f, 95, w, h)
            }
            Scene.MEADOW -> {
                disc(14 * u, f - 40 * u, 6 * u, 220)
                for (i in 0 until 3) cloud(((i * 27 + t) % 90 - 12) * u, f - (44 + i * 4) * u, 3.5f * u, 75, 1f)
                hill(f - 14 * u, 5 * u, .5f, 35, w, h); hill(f - 5 * u, 4 * u, 3f, 60, w, h); hill(f + 3 * u, 2 * u, 5f, 45, w, h)
                for (i in 0 until 170) {
                    val d = seed[i]; val x = seed[i + 170] * w; val y = f + 2 * u + d * 24 * u
                    val tip = x + (sin(t * 1.1f - x * .08f) + .4f) * (1 + d * 2) * u
                    val top = y - (2 + d * 5) * u
                    line(x, y, tip, top, (80 + d * 140).toInt(), .7f)
                    if (i % 11 == 0) disc(tip, top, (.5f + d) * u, 255)
                }
                for (i in 0 until 3) {
                    val x = mid + sin(t * .23f + i * 2) * 26 * u; val y = f - (14 + i * 4) * u + sin(t * .9f + i) * 3 * u
                    disc(x, y, u * (.5f + .6f * abs(sin(t * 7 + i))), 255)
                }
            }
            Scene.PADDY -> {
                val sky = f - 16 * u
                disc(mid, sky - 7 * u, 9 * u, 45); disc(mid, sky - 7 * u, 6 * u, 210)
                hill(sky, 2 * u, 2.4f, 70, w, h); box(0f, sky + 2 * u, w, h, 18, 0f)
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

    fun draw(out: Canvas, width: Float, height: Float, anchor: Offset, r: Float, color: Int) {
        choose()
        val cell = width / cols
        val rows = (height / cell).toInt() + 1
        if (bmp?.height != rows) {
            bmp = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888).also { art = Canvas(it) }
            px = IntArray(cols * rows)
            bins = Array(LEVELS) { FloatArray(cols * rows * 2) }
        }
        val map = bmp ?: return
        map.eraseColor(Color.BLACK)
        paint(cols.toFloat(), rows.toFloat(), (anchor.y + r * .95f) / cell, (tick - born) / 1000f)
        map.getPixels(px, 0, cols, 0, 0, cols, rows)

        val left = 480_000L - System.currentTimeMillis() % 480_000L
        val fade = min((tick - born) / 3000f, left / 3000f).coerceIn(0f, 1f)
        val clear = r / cell * 1.5f
        used.fill(0)
        for (y in 0 until rows) {
            val cy = (y + .5f) * cell
            // quiet at the status bar and the caption
            val edge = min(y / (rows * .14f), (rows - y) / (rows * .16f)).coerceIn(0f, 1f)
            for (x in 0 until cols) {
                val cx = (x + .5f) * cell
                val near = (hypot((cx - anchor.x) / cell, (cy - anchor.y) / cell) / clear).coerceIn(.3f, 1f)
                val v = (px[y * cols + x] and 255) / 255f * fade * edge * near
                val l = (v * (LEVELS - 1) + .5f).toInt()
                bins[l][used[l]++] = cx
                bins[l][used[l]++] = cy
            }
        }
        for (l in 0 until LEVELS) {
            val v = l / (LEVELS - 1f)
            dot.color = color
            dot.alpha = (28 + 227 * v).toInt()
            dot.strokeWidth = cell * (.14f + .72f * v)
            out.drawPoints(bins[l], 0, used[l], dot)
        }
    }

    private companion object { const val LEVELS = 10 }
}
