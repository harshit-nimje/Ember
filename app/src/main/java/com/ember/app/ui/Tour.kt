package com.ember.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ember.app.Feel
import com.ember.app.Settings
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** [dir] is the swipe that also finishes the step. A tap always does, except while typing a name. */
private enum class Step(val title: String, val note: String, val dir: Offset = Offset.Zero) {
    HELLO("hi! i'm your ember", "what should others call me?"),
    UP("swipe up to send", "or tap", Offset(0f, -1f)),
    TOUCH("touch phones, and it flies", "tap to go on"),
    DOWN("swipe down to receive", "or tap", Offset(0f, 1f)),
    DONE("you're set", "friends are to the left, settings to the right. tap to start"),
}

/** The welcome walk-through. A pretend stage: nothing here touches a radio, a file or a permission. */
@Composable
internal fun Tour() {
    var step by remember { mutableStateOf(Step.HELLO) }
    var name by remember { mutableStateOf(Settings.name) }
    var drag by remember { mutableStateOf(Offset.Zero) }
    val p = LocalPalette.current
    val dark = LocalDark.current
    val view = LocalView.current
    val ctx = LocalContext.current
    val me = remember { MascotState() }
    val pal = remember { MascotState() }
    Alive { listOf(me, pal) }

    fun next() {
        Feel.press(view)
        if (step == Step.HELLO) Settings.updateName(name)
        if (step == Step.DONE) Settings.finishTour() else step = Step.entries[step.ordinal + 1]
    }

    val loop = rememberInfiniteTransition(label = "tour")
    val beat by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "beat")
    val calm = spring<Float>(dampingRatio = .8f, stiffness = 160f)
    val lift by animateFloatAsState(
        when (step) {
            Step.HELLO -> -.18f
            Step.TOUCH -> -.02f
            Step.DONE -> -.06f
            else -> -.08f
        }, calm, label = "lift",
    )
    val near by animateFloatAsState(if (step == Step.TOUCH) 1f else 0f, calm, label = "near")
    // The file leaves on TOUCH and lands on DONE.
    val fly = remember { Animatable(0f) }
    LaunchedEffect(step) {
        fly.snapTo(0f)
        if (step == Step.TOUCH || step == Step.DONE) fly.animateTo(1f, tween(900, 350, Soft))
    }

    Box(Modifier.fillMaxSize().background(p.paper).pointerInput(Unit) { detectTapGestures { } }) {
        Canvas(Modifier.fillMaxSize().semantics { contentDescription = step.title; onClick("next") { next(); true } }) {
            val u = 52.dp.toPx()
            val at = center + Offset(drag.x * .3f, lift * size.height + drag.y * .3f)
            val breath = sin(beat * 2 * PI.toFloat())
            drawCircle(Brush.radialGradient(listOf(p.accent.copy(alpha = .14f), p.accent.copy(alpha = 0f)), at, u * 2.4f), u * 2.4f, at)
            buddy(p.accent, at, u, me, true, breath, 1f, dark, p.ink, p.accent)
            if (step == Step.HELLO || step == Step.DONE) {
                // One short wave. Every point is measured from the shoulder, so it can't fly off the body.
                val swing = sin(beat * 4 * PI.toFloat()) * u * .1f
                val shoulder = at + Offset(u * .8f, u * .15f)
                hugArm(p.accent, shoulder, shoulder + Offset(u * .42f + swing, -u * .42f), shoulder + Offset(u * .55f, u * .05f), u)
            }
            val friend = at + Offset(0f, -size.height * (.34f - .12f * near))
            if (near > .01f) buddy(p.ember, friend, u * .7f, pal, fly.value > .9f, breath, near.coerceIn(0f, 1f), dark, p.ink, p.accent)
            if ((step == Step.TOUCH || step == Step.DONE) && fly.value < 1f) {
                val from = if (step == Step.DONE) at + Offset(0f, -size.height * .3f) else at + Offset(0f, -u * 1.4f)
                val to = if (step == Step.DONE) at + Offset(0f, -u * 1.1f) else friend
                drawRoundRect(p.ink.copy(alpha = .85f), from + (to - from) * fly.value - Offset(u * .2f, u * .26f),
                    androidx.compose.ui.geometry.Size(u * .4f, u * .52f), androidx.compose.ui.geometry.CornerRadius(u * .08f))
            }
            if (step.dir != Offset.Zero && drag == Offset.Zero) {
                // a single dot that glides the way to swipe
                drawCircle(p.ink.copy(alpha = .35f * (1f - beat)), 9.dp.toPx(), at + step.dir * (u * (1.5f + 1.2f * Soft.transform(beat))))
            }
        }

        Box(
            Modifier.fillMaxSize()
                .pointerInput(step) { if (step != Step.HELLO) detectTapGestures { next() } }
                .pointerInput(step) {
                    if (step.dir != Offset.Zero) detectDragGestures(
                        onDrag = { change, d -> change.consume(); drag += d },
                        onDragCancel = { drag = Offset.Zero },
                        onDragEnd = {
                            // far enough, and mostly the asked way
                            val along = drag.x * step.dir.x + drag.y * step.dir.y
                            val across = abs(drag.x * step.dir.y) + abs(drag.y * step.dir.x)
                            drag = Offset.Zero
                            if (along > 48.dp.toPx() && along > across) next()
                        },
                    )
                },
        )

        AnimatedContent(
            step,
            transitionSpec = { fadeIn(tween(250, 100)) togetherWith fadeOut(tween(100)) },
            modifier = Modifier.align(Alignment.BottomCenter).imePadding().navigationBarsPadding().padding(28.dp),
            label = "words",
        ) { s ->
            Column(
                Modifier.fillMaxWidth().padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                @Composable
                fun word(text: String, size: Int, alpha: Float) = Text(
                    text, color = p.ink.copy(alpha = alpha), textAlign = TextAlign.Center,
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = size.sp,
                )
                word(s.title, 26, .95f)
                word(s.note, 16, .5f)
                if (s == Step.HELLO) {
                    BasicTextField(
                        name, { name = it.replace("\n", "").take(Settings.MAX_NAME) }, singleLine = true,
                        textStyle = TextStyle(p.accent, 28.sp, fontFamily = Type.serif(400, italic = true), textAlign = TextAlign.Center),
                        cursorBrush = SolidColor(p.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { next() }),
                        modifier = Modifier.fillMaxWidth().padding(16.dp).semantics { contentDescription = "name" },
                        decorationBox = { field ->
                            Box(contentAlignment = Alignment.Center) {
                                if (name.isEmpty()) word(Settings.default(ctx), 28, .25f)
                                field()
                            }
                        },
                    )
                    Action("that's me") { next() }
                }
            }
        }

        // How far along, and the way out.
        Row(
            Modifier.fillMaxWidth().systemBarsPadding().padding(horizontal = 28.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(Modifier.size(70.dp, 8.dp)) {
                Step.entries.forEach {
                    drawCircle(p.ink.copy(alpha = if (it == step) .8f else .2f), 3.dp.toPx(), Offset((4 + 14 * it.ordinal).dp.toPx(), size.height / 2))
                }
            }
            Spacer(Modifier.weight(1f))
            if (step != Step.DONE) Action("skip", dim = true) {
                if (step == Step.HELLO) Settings.updateName(name)
                Settings.finishTour()
            }
        }
    }
    BackHandler { if (step.ordinal > 0) step = Step.entries[step.ordinal - 1] }
}
