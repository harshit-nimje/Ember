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

/** A short arm like the ones that hug the files: clear at the shoulder, so it grows out of the body. */
internal fun DrawScope.hugArm(c: Color, shoulder: Offset, hand: Offset, bend: Offset, u: Float, alpha: Float = 1f) {
    val light = lerp(c, Color.White, .25f)
    drawPath(
        limb(shoulder, hand, bend, u * .21f, u * .19f),
        Brush.linearGradient(
            listOf(c.copy(alpha = 0f), lerp(c, light, .5f).copy(alpha = alpha), light.copy(alpha = alpha)), shoulder, hand,
        ),
    )
}

/** Where the two hands meet on the wire: the cord starts here, not behind the face. */
internal fun gripAt(at: Offset, toward: Offset, u: Float): Offset {
    val d = toward - at
    val len = d.getDistance()
    return if (len < u) at else at + d / len * (u * .8f)   // just past the body: the arms stay short
}

/** The same short arms as everywhere else, turned towards the wire. */
internal fun DrawScope.holdWire(c: Color, at: Offset, toward: Offset, u: Float, t: Float, alpha: Float = 1f) {
    val d = toward - at
    val len = d.getDistance()
    if (len < u) return
    val dir = d / len
    val side = Offset(-dir.y, dir.x)
    val tug = dir * (kotlin.math.sin(t * 9f) * u * .03f)
    for (s in listOf(-1f, 1f)) {
        hugArm(
            c, at + side * (s * u * .82f) + dir * (u * .05f), gripAt(at, toward, u) + side * (s * u * .18f) + tug,
            at + side * (s * u * 1.05f) + dir * (u * .55f), u, alpha,
        )
    }
}
