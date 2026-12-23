package com.ember.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp

/** Drives the clock and blinking of a crowd of mascots; each runs on its own offset. */
@Composable
internal fun Alive(states: () -> Collection<MascotState>) {
    val now by rememberUpdatedState(states)
    LaunchedEffect(Unit) {
        while (true) withFrameNanos { n ->
            now().forEachIndexed { i, s ->
                val t = (n / 1_000_000L % 3_600_000L) / 1000f + i * 1.37f
                s.ambientTime = t
                val b = (t + i * .9f) % (3.1f + i % 3)
                val target = if (b < .14f) 1f else 0f
                s.blinkNow = target
            }
        }
    }
}

/** A small armless mascot in someone's colour, its body centred on [at] and [u] half as wide. */
internal fun DrawScope.buddy(
    c: Color, at: Offset, u: Float, state: MascotState, happy: Boolean, breath: Float, alpha: Float,
    dark: Boolean, ink: Color, accent: Color,
) = drawEmberMascot(
    c, at, u / .56f, alpha, breath, state, if (happy) MascotMood.HAPPY else MascotMood.IDLE,
    emptyList(), dark, ink, accent, arms = false,
)

/** One arm ending in a tiny mitten that curls round whatever is at [grip]. */
internal fun DrawScope.arm(c: Color, shoulder: Offset, grip: Offset, bend: Offset, u: Float, thin: Float, alpha: Float) {
    val body = lerp(c, Color.White, .2f).copy(alpha = alpha)
    drawPath(limb(shoulder, grip, bend, u * .2f, u * (.15f - .06f * thin)), body)
    drawCircle(body, u * .17f, grip)
    drawCircle(lerp(c, Color.Black, .25f).copy(alpha = alpha), u * .17f, grip, style = Stroke(u * .04f))
}

/** Where the two hands meet on the wire: the cord starts here, not behind the face. */
internal fun gripAt(at: Offset, toward: Offset, u: Float): Offset {
    val d = toward - at
    val len = d.getDistance()
    return if (len < u) at else at + d / len * (u * 1.15f)
}

/** Two stubby arms growing out of the body, like the ones that hug the files, holding the wire. */
internal fun DrawScope.holdWire(c: Color, at: Offset, toward: Offset, u: Float, t: Float, alpha: Float = 1f) {
    val d = toward - at
    val len = d.getDistance()
    if (len < u) return
    val dir = d / len
    val side = Offset(-dir.y, dir.x)
    val light = lerp(c, Color.White, .25f)
    val tug = dir * (kotlin.math.sin(t * 9f) * u * .04f)
    for (s in listOf(-1f, 1f)) {
        val shoulder = at + side * (s * u * .75f) + dir * (u * .15f)
        val hand = gripAt(at, toward, u) + side * (s * u * .16f) + tug
        val bend = at + side * (s * u * 1.05f) + dir * (u * .8f)
        // Clear at the shoulder so the arm melts into the body.
        drawPath(
            limb(shoulder, hand, bend, u * .24f, u * .2f),
            Brush.linearGradient(
                0f to c.copy(alpha = 0f), .45f to c.copy(alpha = alpha), 1f to light.copy(alpha = alpha),
                start = shoulder, end = hand,
            ),
        )
    }
}

