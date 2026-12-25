package com.ember.app.ui

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.*
import kotlin.random.Random

/** What Ember is imagining: a room or weather made of loose points, a beat behind and never quite steady. */
class Figment {
    private enum class Mood { VOID, SNOW, COUCH, BED }
    private class P3(val x: Float, val y: Float, val z: Float)
    private class Flake(var x: Float, var y: Float, var vx: Float, var vy: Float, val z: Float)

    /** Ticks at about 16 fps on purpose: the stutter is the look. */
    var tick by mutableLongStateOf(0L)
    private var skip by mutableIntStateOf(0)

    private var key = Long.MIN_VALUE
    private var mood = Mood.VOID
    private var rng = Random(0)
    private var cloud = emptyList<P3>()
    private var born = 0L
    private var last = 0L
    private var lag = Offset.Unspecified
    private val flakes = ArrayList<Flake>()
    private val heap = FloatArray(48)

    fun next() { skip++ }

    /** Small, never-repeating fidget, in Ember radii. */
    fun wander(r: Float): Offset {
        val s = tick / 1000f
        val x = sin(s * .23f) * .22f + sin(s * .61f + 2f) * .09f
        val hop = max(0f, sin(s * .137f) - .93f) * 3f * abs(sin(s * 7f))
        return Offset(x * r, -hop * r)
    }

    /** One mood per 8 minutes of wall clock, so it survives a restart. Long press moves on early. */
    private fun choose() {
        val k = System.currentTimeMillis() / 480_000L + skip
        if (k == key) return
        key = k
        rng = Random(k * 7919)
        mood = if (skip > 0) Mood.entries[(k % 4).toInt()] else Mood.entries[rng.nextInt(4)]
        born = tick
        flakes.clear(); heap.fill(0f)
        cloud = ArrayList<P3>().apply {
            // x right, y up from the floor, z away; all in Ember radii
            fun box(cx: Float, y0: Float, cz: Float, w: Float, h: Float, d: Float, n: Int) = repeat(n) {
                var u = rng.nextFloat(); var v = rng.nextFloat(); var q = rng.nextFloat()
                // two axes snapped gives an edge, one gives a face
                val snap = rng.nextInt(3)
                val edge = rng.nextFloat() < .65f
                if (snap == 0 || (edge && snap == 2)) u = u.roundToInt().toFloat()
                if (snap == 1 || (edge && snap == 0)) v = v.roundToInt().toFloat()
                if (snap == 2 || (edge && snap == 1)) q = q.roundToInt().toFloat()
                add(P3(cx + (u - .5f) * w, y0 + v * h, cz + (q - .5f) * d))
            }
            val j = rng.nextFloat() * .4f - .2f
            if (mood == Mood.COUCH) {
                box(j, .1f, .6f, 4f, .5f, 1.2f, 500)
                box(j, .6f, 1.1f, 4f, 1.1f, .3f, 400)
                box(j - 2.1f, .1f, .6f, .35f, 1f, 1.2f, 200)
                box(j + 2.1f, .1f, .6f, .35f, 1f, 1.2f, 200)
            }
            if (mood == Mood.BED) {
                box(j, .1f, .7f, 4.2f, .45f, 1.8f, 550)
                box(j - 2.2f, .1f, .7f, .2f, 1.7f, 1.8f, 300)
                box(j - 1.5f, .55f, .7f, .9f, .3f, 1.2f, 180)
                box(j + 2.7f, 0f, .9f, .06f, 2.2f, .06f, 80)
                box(j + 2.7f, 2.2f, .9f, .7f, .5f, .5f, 220)
            }
        }
    }

    private fun step(w: Float, floor: Float, anchor: Offset) {
        if (tick == last) return
        val dt = ((tick - last) / 1000f).coerceIn(0f, .1f)
        last = tick
        lag = if (lag == Offset.Unspecified) anchor else lag + (anchor - lag) * .18f
        if (mood != Mood.SNOW) return
        if (flakes.size < 260) repeat(3) {
            flakes.add(Flake(rng.nextFloat() * w, -rng.nextFloat() * 40f, 0f, 0f, .35f + rng.nextFloat() * .65f))
        }
        val s = tick / 1000f
        val wind = sin(s * .19f) * w * .07f + sin(s * .73f) * w * .025f
        for (f in flakes) {
            // drag toward wind and terminal speed, scaled by depth, plus a little turbulence
            f.vx += ((wind + sin(f.y * .012f + s + f.z * 9f) * w * .05f) * f.z - f.vx) * dt * 1.5f
            f.vy += (w * .22f * f.z - f.vy) * dt * 2f
            f.x = (f.x + f.vx * dt + w) % w
            f.y += f.vy * dt
            val c = (f.x / w * heap.size).toInt().coerceIn(0, heap.lastIndex)
            if (f.y >= floor - heap[c]) {
                if (f.z > .6f) heap[c] = min(heap[c] + w * .004f, w * .09f)
                f.y = -10f; f.x = rng.nextFloat() * w; f.vy = 0f
            }
        }
        // snow slides off steep piles
        for (i in 0 until heap.lastIndex) {
            val d = (heap[i] - heap[i + 1]) * .2f
            heap[i] -= d; heap[i + 1] += d
        }
    }

    fun draw(scope: DrawScope, anchor: Offset, r: Float, paper: Color, ink: Color, glow: Color) = with(scope) {
        choose()
        val floor = anchor.y + r * .95f
        step(size.width, floor, anchor)
        if (mood == Mood.VOID) return@with
        val dark = paper.luminance() < .5f
        val blend = if (dark) BlendMode.Plus else BlendMode.SrcOver
        val col = lerp(ink, glow, if (dark) .55f else .35f)
        val fade = ((tick - born) / 6000f).coerceIn(0f, 1f)
        val noise = Random(tick / 62)
        val glitch = noise.nextFloat() < .04f
        val band = noise.nextFloat() * size.height

        fun dots(pts: List<Offset>, a: Float, px: Float) {
            // faint offset ghost, then the dots
            drawPoints(pts.map { it + Offset(px * .9f, 0f) }, PointMode.Points, glow, px, StrokeCap.Round, alpha = a * .35f, blendMode = blend)
            drawPoints(pts, PointMode.Points, col, px, StrokeCap.Round, alpha = a, blendMode = blend)
        }
        fun warp(o: Offset): Offset {
            val tear = if (glitch && abs(o.y - band) < r * .25f) r * .18f else 0f
            return Offset(o.x + tear + noise.nextFloat() * 2f - 1f, o.y + noise.nextFloat() * 2f - 1f)
        }

        if (mood == Mood.SNOW) {
            dots(flakes.filter { it.z < .65f }.map { warp(Offset(it.x, it.y)) }, .3f * fade, r * .025f)
            dots(flakes.filter { it.z >= .65f }.map { warp(Offset(it.x, it.y)) }, .6f * fade, r * .045f)
            val cw = size.width / heap.size
            dots(heap.indices.flatMap { i -> List((heap[i] / (r * .04f)).toInt()) { n -> warp(Offset((i + (n % 3) / 3f) * cw, floor - n * r * .04f)) } }, .35f, r * .03f)
        } else {
            val yaw = sin(tick / 9000f) * .16f
            val shown = (cloud.size * fade).toInt()
            dots(cloud.subList(0, shown).map { p ->
                val x = p.x * cos(yaw) - p.z * sin(yaw)
                val k = 5f / (5f + p.x * sin(yaw) + p.z * cos(yaw))
                warp(Offset(lag.x + x * r * k, lag.y + (.95f - p.y) * r * k - p.z * r * .2f))
            }, .42f, r * .022f)
            if (mood == Mood.BED) drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = .18f * fade), Color.Transparent), lag + Offset(r * 2.6f, -r * 1.4f), r * 1.6f), r * 1.6f, lag + Offset(r * 2.6f, -r * 1.4f), blendMode = blend)
        }
    }
}
