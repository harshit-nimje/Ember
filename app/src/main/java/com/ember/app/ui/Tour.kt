package com.ember.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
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
import com.ember.app.Friend
import com.ember.app.Settings
import com.ember.app.TapViewModel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** [dir] is the swipe that finishes the step; zero means a tap does. */
private enum class Step(val title: String, val note: String, val dir: Offset = Offset.Zero) {
    HELLO("hi! i'm your ember", "tap me"),
    NAME("what should others call me?", "they see this when you're nearby"),
    UP("swipe me up", "that's send mode", Offset(0f, -1f)),
    PICK("tap the glow", "pick a file. this one is pretend"),
    TOUCH("now touch a friend", "tap to bring the other phone close"),
    DOWN("swipe me down", "that's receive mode", Offset(0f, 1f)),
    CATCH("catch!", "touch a sender and it lands here. tap me"),
    LEFT("swipe me left", "to see who you've met", Offset(-1f, 0f)),
    PEOPLE("your connections", "everyone you trade files with. tap to go on"),
    RIGHT("swipe me right", "for settings", Offset(1f, 0f)),
    TUNE("settings", "your name, look and data. tap to go on"),
    DONE("that's it!", "tap to start"),
}

private val Pals = listOf(Friend("mira", 0xFFFF7A3D.toInt()), Friend("dev", 0xFF4FB99F.toInt()), Friend("sam", 0xFFD16BA5.toInt()))

/** The welcome walk-through. A pretend stage: nothing here touches a radio, a file or a permission. */
@Composable
internal fun Tour(vm: TapViewModel) {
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
        if (step == Step.NAME) Settings.updateName(name)
        if (step == Step.DONE) Settings.finishTour() else step = Step.entries[step.ordinal + 1]
    }

    val loop = rememberInfiniteTransition(label = "tour")
    val beat by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "beat")
    val bouncy = spring<Float>(dampingRatio = .6f, stiffness = 120f)
    val lift by animateFloatAsState(
        when (step) {
            Step.NAME -> -.2f
            Step.PICK, Step.TOUCH, Step.DOWN -> -.14f
            Step.CATCH, Step.LEFT -> .1f
            else -> 0f
        }, bouncy, label = "lift",
    )
    val near by animateFloatAsState(if (step == Step.TOUCH) 1f else 0f, bouncy, label = "near")
    // One throw per step: the file leaves on TOUCH and arrives on CATCH.
    val fly = remember { Animatable(0f) }
    LaunchedEffect(step) {
        fly.snapTo(0f)
        if (step == Step.TOUCH || step == Step.CATCH) fly.animateTo(1f, tween(1100, 500, Soft))
    }

    val page = step == Step.PEOPLE || step == Step.TUNE
    Box(Modifier.fillMaxSize().background(p.paper).pointerInput(Unit) { detectTapGestures { } }) {
        Canvas(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    // The stage leans toward the finger, and breathes when nobody is touching it.
                    rotationX = (-drag.y / 30f).coerceIn(-14f, 14f) + sin(beat * 2 * PI.toFloat()) * 2f
                    rotationY = (drag.x / 30f).coerceIn(-14f, 14f)
                    cameraDistance = 12f * density
                }
                .semantics { contentDescription = step.title; onClick("next") { next(); true } },
        ) {
            val u = 52.dp.toPx()
            val at = center + Offset(drag.x * .5f, lift * size.height + drag.y * .5f)
            val breath = sin(beat * 2 * PI.toFloat())
            // glow, with a ring that pulses outward as the highlight
            drawCircle(p.accent.copy(alpha = .10f), u * 2.1f, at)
            drawCircle(p.accent.copy(alpha = (1f - beat) * .5f), u * (1.3f + beat), at, style = Stroke(2.dp.toPx()))
            // contact shadow
            drawOval(p.ink.copy(alpha = .08f), at + Offset(-u * .8f, u * 1.25f), androidx.compose.ui.geometry.Size(u * 1.6f, u * .28f))
            buddy(p.accent, at, u, me, step != Step.NAME, breath, 1f, dark, p.ink, p.accent)
            if (step == Step.HELLO || step == Step.DONE) {
                val swing = sin(beat * 6 * PI.toFloat()) * u * .25f
                val shoulder = at + Offset(u * .8f, 0f)
                hugArm(p.accent, shoulder, shoulder + Offset(u * .7f + swing, -u * .8f), Offset(u * .25f, 0f), u)
            }
            val friend = at + Offset(0f, -size.height * (.5f - .26f * near))
            if (near > .01f) buddy(p.ember, friend, u * .7f, pal, fly.value > .9f, breath, near.coerceAtMost(1f), dark, p.ink, p.accent)
            if (step == Step.PICK || step == Step.TOUCH || step == Step.CATCH) {
                val from = if (step == Step.CATCH) at + Offset(0f, -size.height * .45f) else at + Offset(0f, -u * 1.5f)
                val to = when (step) { Step.TOUCH -> friend; Step.CATCH -> at + Offset(0f, -u * 1.4f); else -> from }
                if (step != Step.PICK) {
                    val c = from + (to - from) * fly.value
                    drawRoundRect(p.ink.copy(alpha = .85f), c - Offset(u * .25f, u * .32f),
                        androidx.compose.ui.geometry.Size(u * .5f, u * .64f), androidx.compose.ui.geometry.CornerRadius(u * .08f))
                }
            }
            if (step.dir != Offset.Zero && drag == Offset.Zero) {
                // ghost finger: slides the way you should, leaving a tail
                repeat(6) { i ->
                    val t = (beat - i * .05f).coerceIn(0f, 1f)
                    val f = at + step.dir * (u * (.4f + 2.2f * Soft.transform(t)))
                    drawCircle(p.ink.copy(alpha = (.4f - i * .06f) * (1f - beat)), (14 - i).dp.toPx(), f)
                }
            }
        }

        // The real pages, shown behind a pane that eats every touch.
        val people by animateFloatAsState(if (step == Step.PEOPLE) 1f else 0f, tween(500, easing = Soft), label = "people")
        val tune by animateFloatAsState(if (step == Step.TUNE) 1f else 0f, tween(500, easing = Soft), label = "tune")
        SettingsSheet(open = tune, onClose = { if (step == Step.TUNE) next() }, vm = vm)
        ConnectionsPage(open = people, onClose = { if (step == Step.PEOPLE) next() }, all = Pals)

        Box(
            Modifier.fillMaxSize().pointerInput(step) {
                if (step.dir != Offset.Zero) detectDragGestures(
                    onDrag = { change, d -> change.consume(); drag += d },
                    onDragCancel = { drag = Offset.Zero },
                    onDragEnd = {
                        // far enough, and mostly the asked way
                        val along = drag.x * step.dir.x + drag.y * step.dir.y
                        val across = abs(drag.x * step.dir.y) + abs(drag.y * step.dir.x)
                        drag = Offset.Zero
                        if (along > 72.dp.toPx() && along > across) next()
                    },
                ) else if (step != Step.NAME) detectTapGestures { next() }
            },
        )

        AnimatedContent(
            step,
            transitionSpec = { (fadeIn(tween(400)) + slideInVertically(tween(500, easing = Soft)) { it / 3 }) togetherWith fadeOut(tween(150)) },
            modifier = Modifier.align(Alignment.BottomCenter).imePadding().navigationBarsPadding().padding(28.dp),
            label = "words",
        ) { s ->
            Column(
                Modifier.fillMaxWidth().background(if (page) p.dense else p.paper.copy(alpha = 0f)).padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                @Composable
                fun word(text: String, size: Int, alpha: Float) = Text(
                    text, color = p.ink.copy(alpha = alpha), textAlign = TextAlign.Center,
                    fontFamily = Type.serif(300, italic = true), fontStyle = FontStyle.Italic, fontSize = size.sp,
                )
                word(s.title, 26, .95f)
                word(s.note, 16, .5f)
                if (s == Step.NAME) {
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

        if (step != Step.DONE && step != Step.NAME) {
            Box(Modifier.align(Alignment.TopEnd).systemBarsPadding().padding(20.dp)) {
                Action("skip", dim = true) { Settings.finishTour() }
            }
        }
    }
    BackHandler { if (step.ordinal > 0) step = Step.entries[step.ordinal - 1] }
}
