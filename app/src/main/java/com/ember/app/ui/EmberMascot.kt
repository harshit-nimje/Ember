package com.ember.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.ember.app.Outgoing
import com.ember.app.Phase
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * The emotional posture of the Ember mascot. Derived from the app's current [Phase], queued file weight,
 * and brief human touch reactions (poke, pet, idle sleep).
 */
internal enum class MascotMood {
    IDLE,
    CURIOUS,
    HAPPY,
    STARTLED,
    PETTED,
    SLEEPY,
    RECEIVING,
    CARRYING,      // 1 file
    BALANCING,     // 2 files
    STRUGGLING,    // 3 files
    OVERLOADED,    // 4+ files
    LINKING,
    SAD,
}

private object MascotLines {
    val idle = listOf(
        "hm?",
        "ooh, warm",
        "just stretchin'",
        "boop me",
        "quiet day...",
        "i'm listening",
        "who's nearby?",
        "wiggle wiggle",
    )
    val poke = listOf(
        "eep!",
        "hey! tickles",
        "squish!",
        "boop!",
        "heya!",
        "careful, i'm jelly",
        "oh!",
    )
    val pet = listOf(
        "mm, cozy",
        "purr...",
        "warm hands",
        "nice...",
    )
    val receive = listOf(
        "arms open!",
        "ready to catch",
        "waiting politely",
        "toss it here",
    )
    val carry1 = listOf(
        "got it!",
        "nice and light",
        "ready to toss",
    )
    val carry2 = listOf(
        "ooh, two!",
        "steady now",
        "balancing...",
    )
    val carry3 = listOf(
        "getting tall!",
        "wobble wobble",
        "don't sneeze",
    )
    val carryHeavy = listOf(
        "hngh so heavy",
        "my little arms!",
        "tap a phone pls",
        "losing balance...",
    )
    val done = listOf(
        "nailed it!",
        "safe & sound!",
        "whew, made it",
    )
    val sad = listOf(
        "aww, dropped it",
        "oops...",
        "still here",
    )
}

/**
 * Holds all live physical and emotional state for the Ember mascot so it feels genuinely alive:
 * autonomous bounded roaming, blinking, gaze tracking, jelly squash-and-stretch, touch reactions,
 * head-stacked file drop physics, and whispered thoughts.
 */
@Stable
internal class MascotState {
    // Autonomous bounded roam within home zone (in dp, scaled at draw time)
    val roamX = Animatable(0f)
    val roamY = Animatable(0f)

    // Gaze direction (-1..1)
    val lookX = Animatable(0f)
    val lookY = Animatable(0f)

    // Jelly deformation: >0 = squashed wide & flat, <0 = stretched tall & thin
    val squash = Animatable(0f)
    val hopY = Animatable(0f)      // dp offset (negative = up)
    val tilt = Animatable(0f)      // degrees
    val jiggle = Animatable(0f)    // decaying harmonic wobble phase energy
    val blush = Animatable(0f)     // 0..1 extra cheek warmth
    val blink = Animatable(0f)     // 0 = eyes open, 1 = closed

    // Sway angle for the stack of files perched on top of the head
    val stackSway = Animatable(0f)

    // Subtle continuous clock values
    var walkPhase by mutableFloatStateOf(0f)
    var ambientTime by mutableFloatStateOf(0f)
    var walking by mutableStateOf(false)

    // Sweat drop cycle for struggling states (0..1)
    var sweatProgress by mutableFloatStateOf(0f)

    // Temporary touch override
    var reaction by mutableStateOf<MascotMood?>(null)
    var reactionSeq by mutableIntStateOf(0)

    // Quiet floating thought right above/beside the mascot
    var thought by mutableStateOf<String?>(null)
    var thoughtSeq by mutableIntStateOf(0)
    val thoughtAlpha = Animatable(0f)

    // Sleepiness tracking
    var lastInteractionMs by mutableStateOf(System.currentTimeMillis())

    // Tracked stack cards with their individual drop-in animations
    val cardDrops = mutableStateMapOf<String, Animatable<Float, *>>()
    var lastFileCount by mutableIntStateOf(0)

    fun poke(isSendWithFiles: Boolean) {
        lastInteractionMs = System.currentTimeMillis()
        reaction = if (isSendWithFiles) MascotMood.STARTLED else listOf(MascotMood.STARTLED, MascotMood.HAPPY).random()
        reactionSeq++
        whisper(if (isSendWithFiles) "careful! the stack!" else MascotLines.poke.random())
    }

    fun pet() {
        lastInteractionMs = System.currentTimeMillis()
        reaction = MascotMood.PETTED
        reactionSeq++
        whisper(MascotLines.pet.random())
    }

    fun wake() {
        lastInteractionMs = System.currentTimeMillis()
        if (reaction == MascotMood.SLEEPY) {
            reaction = MascotMood.CURIOUS
            reactionSeq++
        }
    }

    fun whisper(text: String) {
        thought = text
        thoughtSeq++
    }

    fun moodFor(phase: Phase, fileCount: Int, hasSad: Boolean): MascotMood {
        if (hasSad || phase is Phase.Lost) return MascotMood.SAD
        reaction?.let { return it }
        return when (phase) {
            is Phase.Done -> MascotMood.HAPPY
            is Phase.Linking -> MascotMood.LINKING
            is Phase.Receive -> MascotMood.RECEIVING
            is Phase.Send -> when {
                fileCount >= 4 -> MascotMood.OVERLOADED
                fileCount == 3 -> MascotMood.STRUGGLING
                fileCount == 2 -> MascotMood.BALANCING
                fileCount == 1 -> MascotMood.CARRYING
                else -> MascotMood.CURIOUS
            }
            is Phase.Neutral -> {
                val idleMs = System.currentTimeMillis() - lastInteractionMs
                if (idleMs > 20_000L) MascotMood.SLEEPY else MascotMood.IDLE
            }
            else -> MascotMood.IDLE
        }
    }
}

@Composable
internal fun rememberMascotState(
    phase: Phase,
    files: List<Outgoing>,
    sad: Boolean,
    dragVelocityY: Float,
    dragging: Boolean,
): MascotState {
    val state = remember { MascotState() }
    val mood = state.moodFor(phase, files.size, sad)

    // ---- continuous subtle clock (walk cycle, breathing wobble, sweat drop) ----
    LaunchedEffect(Unit) {
        var last = System.nanoTime()
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                last = now
                state.ambientTime += dt
                if (state.walking) {
                    state.walkPhase += dt * 11f
                }
                if (state.sweatProgress > 0f || dt > 0f) {
                    state.sweatProgress = (state.sweatProgress + dt * 0.7f) % 1f
                }
            }
        }
    }

    // ---- natural randomized blinking ----
    LaunchedEffect(mood) {
        if (mood == MascotMood.SLEEPY || mood == MascotMood.PETTED || mood == MascotMood.HAPPY) {
            state.blink.animateTo(0f, tween(160))
            return@LaunchedEffect
        }
        while (true) {
            delay(Random.nextLong(2100L, 4800L))
            state.blink.animateTo(1f, tween(70, easing = FastOutSlowInEasing))
            delay(55L)
            state.blink.animateTo(0f, tween(110, easing = Soft))
            if (Random.nextFloat() < 0.22f) {
                delay(120L)
                state.blink.animateTo(1f, tween(65))
                delay(45L)
                state.blink.animateTo(0f, tween(100))
            }
        }
    }

    // ---- autonomous roaming inside its fixed home zone ----
    LaunchedEffect(phase::class, files.size, dragging, sad) {
        if (dragging || sad || phase is Phase.Moving || phase is Phase.NeedAccess) {
            state.walking = false
            launch { state.roamX.animateTo(0f, spring(stiffness = 220f, dampingRatio = 0.72f)) }
            launch { state.roamY.animateTo(0f, spring(stiffness = 220f, dampingRatio = 0.72f)) }
            return@LaunchedEffect
        }
        // Keep the center area respected: tighter roam when carrying a precarious stack.
        val maxX = when {
            phase is Phase.Send && files.size >= 3 -> 9f
            phase is Phase.Send && files.isNotEmpty() -> 14f
            phase is Phase.Receive -> 16f
            else -> 22f
        }
        val maxY = if (phase is Phase.Send && files.isNotEmpty()) 4f else 8f

        while (true) {
            val pause = when {
                phase is Phase.Neutral -> Random.nextLong(2400L, 4600L)
                phase is Phase.Send && files.size >= 3 -> Random.nextLong(1400L, 2600L)
                else -> Random.nextLong(2000L, 3800L)
            }
            delay(pause)
            if (state.reaction == MascotMood.SLEEPY) {
                launch { state.roamX.animateTo(0f, tween(900, easing = Soft)) }
                launch { state.lookX.animateTo(0f, tween(700, easing = Soft)) }
                launch { state.lookY.animateTo(0.25f, tween(700, easing = Soft)) }
                continue
            }

            val tx = (Random.nextFloat() * 2f - 1f) * maxX
            val ty = (Random.nextFloat() * 2f - 1f) * maxY
            val dx = tx - state.roamX.value

            // Look curiously toward where it wants to go first
            val gazeX = (dx / maxX).coerceIn(-0.9f, 0.9f)
            val gazeY = (ty / maxY * 0.5f).coerceIn(-0.5f, 0.5f)
            launch { state.lookX.animateTo(gazeX, tween(220, easing = Soft)) }
            launch { state.lookY.animateTo(gazeY, tween(220, easing = Soft)) }
            delay(180L)

            state.walking = true
            val tiltTarget = gazeX * (if (files.size >= 2) 4.5f else 6f)
            launch { state.tilt.animateTo(tiltTarget, tween(340, easing = Soft)) }
            launch {
                state.roamY.animateTo(ty, tween(950, easing = FastOutSlowInEasing))
            }
            state.roamX.animateTo(tx, tween(950, easing = FastOutSlowInEasing))
            state.walking = false
            launch { state.tilt.animateTo(0f, spring(stiffness = 180f, dampingRatio = 0.6f)) }

            // Occasional cute idle micro-thought in neutral
            if (phase is Phase.Neutral && state.thoughtAlpha.value < 0.05f && Random.nextFloat() < 0.34f) {
                state.whisper(MascotLines.idle.random())
            }
        }
    }

    // ---- touch reaction animations ----
    LaunchedEffect(state.reactionSeq) {
        if (state.reactionSeq == 0) return@LaunchedEffect
        val r = state.reaction ?: return@LaunchedEffect
        when (r) {
            MascotMood.STARTLED -> {
                launch {
                    state.blush.animateTo(0.85f, tween(120))
                    delay(900)
                    state.blush.animateTo(0f, tween(600))
                }
                launch {
                    state.squash.snapTo(0.32f)
                    state.squash.animateTo(0f, spring(dampingRatio = 0.38f, stiffness = 420f))
                }
                launch {
                    state.hopY.animateTo(-14f, tween(120, easing = Soft))
                    state.hopY.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 340f))
                }
                launch {
                    state.jiggle.snapTo(1f)
                    state.jiggle.animateTo(0f, tween(900, easing = Soft))
                }
                launch {
                    state.stackSway.animateTo(if (Random.nextBoolean()) 1.1f else -1.1f, tween(130))
                    state.stackSway.animateTo(0f, spring(dampingRatio = 0.32f, stiffness = 120f))
                }
                delay(1150)
                state.reaction = null
            }
            MascotMood.HAPPY -> {
                launch {
                    state.blush.animateTo(0.9f, tween(150))
                    delay(1000)
                    state.blush.animateTo(0f, tween(500))
                }
                launch {
                    state.hopY.animateTo(-18f, tween(180, easing = Soft))
                    state.hopY.animateTo(0f, spring(dampingRatio = 0.42f, stiffness = 300f))
                }
                launch {
                    state.squash.snapTo(-0.18f)
                    state.squash.animateTo(0.22f, tween(180))
                    state.squash.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 320f))
                }
                delay(1250)
                state.reaction = null
            }
            MascotMood.PETTED -> {
                launch {
                    state.blush.animateTo(1f, tween(200))
                    delay(1300)
                    state.blush.animateTo(0f, tween(700))
                }
                launch {
                    state.squash.animateTo(0.14f, tween(260, easing = Soft))
                    delay(900)
                    state.squash.animateTo(0f, spring(dampingRatio = 0.5f, stiffness = 240f))
                }
                launch {
                    state.tilt.animateTo(7f, tween(300, easing = Soft))
                    state.tilt.animateTo(-5f, tween(420, easing = FastOutSlowInEasing))
                    state.tilt.animateTo(0f, spring(dampingRatio = 0.5f, stiffness = 220f))
                }
                delay(1500)
                state.reaction = null
            }
            else -> {
                delay(900)
                state.reaction = null
            }
        }
    }

    // ---- whispered thought fade lifecycle ----
    LaunchedEffect(state.thoughtSeq) {
        if (state.thoughtSeq == 0 || state.thought == null) return@LaunchedEffect
        state.thoughtAlpha.animateTo(1f, tween(260, easing = Soft))
        delay(2300L)
        state.thoughtAlpha.animateTo(0f, tween(520, easing = Soft))
        state.thought = null
    }

    // ---- phase changes trigger reactions & thoughts ----
    LaunchedEffect(phase::class) {
        state.lastInteractionMs = System.currentTimeMillis()
        when (phase) {
            is Phase.Done -> {
                state.reaction = MascotMood.HAPPY
                state.reactionSeq++
                state.whisper(MascotLines.done.random())
            }
            is Phase.Lost -> {
                state.whisper(MascotLines.sad.random())
            }
            is Phase.Receive -> {
                state.whisper(MascotLines.receive.random())
                launch {
                    state.hopY.animateTo(6f, tween(140, easing = Soft))
                    state.hopY.animateTo(0f, spring(dampingRatio = 0.5f, stiffness = 320f))
                }
            }
            is Phase.Send -> {
                launch {
                    state.hopY.animateTo(-8f, tween(140, easing = Soft))
                    state.hopY.animateTo(0f, spring(dampingRatio = 0.5f, stiffness = 320f))
                }
            }
            else -> {}
        }
    }

    // ---- stacked file drop-in / removal physics ----
    LaunchedEffect(files.map { it.uri.toString() }) {
        val currentKeys = files.map { it.uri.toString() }.toSet()
        // Remove stale entries
        state.cardDrops.keys.toList().forEach { k ->
            if (k !in currentKeys) state.cardDrops.remove(k)
        }
        var added = false
        files.forEachIndexed { idx, f ->
            val key = f.uri.toString()
            if (key !in state.cardDrops) {
                val anim = Animatable(0f)
                state.cardDrops[key] = anim
                added = true
                launch {
                    delay(idx * 45L)
                    anim.animateTo(
                        1f,
                        spring(dampingRatio = 0.52f, stiffness = 290f),
                    )
                }
            }
        }
        val prevCount = state.lastFileCount
        state.lastFileCount = files.size
        if (added && files.isNotEmpty()) {
            state.lastInteractionMs = System.currentTimeMillis()
            // Squish down when the new file lands on its head!
            delay(130L)
            launch {
                val impact = (0.20f + files.size * 0.045f).coerceAtMost(0.42f)
                state.squash.snapTo(impact)
                state.squash.animateTo(0f, spring(dampingRatio = 0.42f, stiffness = 340f))
            }
            launch {
                val swayKick = (if (files.size % 2 == 0) 1f else -1f) * (0.45f + files.size * 0.14f)
                state.stackSway.animateTo(swayKick, tween(140, easing = Soft))
                state.stackSway.animateTo(0f, spring(dampingRatio = 0.28f, stiffness = 110f))
            }
            // Cute carrying comment scaled by stack height
            val line = when {
                files.size >= 4 -> MascotLines.carryHeavy.random()
                files.size == 3 -> MascotLines.carry3.random()
                files.size == 2 -> MascotLines.carry2.random()
                else -> MascotLines.carry1.random()
            }
            state.whisper(line)
        } else if (files.size < prevCount && phase is Phase.Send) {
            // Relieved little hop when weight is lifted off its head!
            launch {
                state.hopY.animateTo(-10f, tween(120, easing = Soft))
                state.hopY.animateTo(0f, spring(dampingRatio = 0.48f, stiffness = 340f))
            }
            if (files.isEmpty()) {
                state.whisper("whew! all light")
            }
        }
    }

    // ---- vertical drag stretch & gaze response ----
    LaunchedEffect(dragging, dragVelocityY) {
        if (dragging) {
            state.lastInteractionMs = System.currentTimeMillis()
            val dir = (dragVelocityY / 60f).coerceIn(-1f, 1f)
            state.lookY.animateTo(dir * 0.7f, tween(90))
            state.squash.animateTo((-abs(dir) * 0.18f), tween(90))
            state.stackSway.animateTo(dir * 0.35f, tween(120))
        } else {
            launch { state.lookY.animateTo(0f, spring(stiffness = 220f, dampingRatio = 0.7f)) }
            launch { state.squash.animateTo(0f, spring(stiffness = 260f, dampingRatio = 0.5f)) }
            launch { state.stackSway.animateTo(0f, spring(stiffness = 120f, dampingRatio = 0.35f)) }
        }
    }

    return state
}

/**
 * Draws the living Ember mascot: soft luminous jelly body with subtle organic wobble,
 * tiny stubby arms & legs, expressive animated face (eyes, blinking, blush, mouth, sweat drop),
 * and the stacked animated files balanced on top of its head in Send mode.
 */
internal fun DrawScope.drawEmberMascot(
    c: Color,
    anchor: Offset,
    r: Float,
    alpha: Float,
    breath: Float,
    state: MascotState,
    mood: MascotMood,
    files: List<Outgoing>,
    darkTheme: Boolean,
    inkColor: Color,
    accentColor: Color,
) {
    if (r <= 2f || alpha <= 0.01f) return

    val t = state.ambientTime
    val roamPx = Offset(state.roamX.value.dp.toPx(), state.roamY.value.dp.toPx())
    val hopPx = state.hopY.value.dp.toPx()

    // Heavy stack causes a gentle continuous trembling/sway
    val weightLevel = when (mood) {
        MascotMood.OVERLOADED -> 1.0f
        MascotMood.STRUGGLING -> 0.58f
        MascotMood.BALANCING -> 0.25f
        else -> 0f
    }
    val trembleX = if (weightLevel > 0f) sin(t * 24f) * (1.2f.dp.toPx() * weightLevel) else 0f
    val weightSquash = when (mood) {
        MascotMood.OVERLOADED -> 0.16f
        MascotMood.STRUGGLING -> 0.09f
        MascotMood.BALANCING -> 0.04f
        MascotMood.SAD -> 0.10f
        else -> 0f
    }
    val jiggleOsc = sin(t * 20f) * state.jiggle.value * 0.10f
    val breathSquash = (breath - 0.5f) * 0.055f
    val totalSquash = (state.squash.value + weightSquash + jiggleOsc + breathSquash).coerceIn(-0.28f, 0.42f)

    // Small walking bob when roaming
    val walkBob = if (state.walking) -abs(sin(state.walkPhase)) * 3.5f.dp.toPx() else 0f
    val center = anchor + roamPx + Offset(trembleX, hopPx + walkBob)

    // Core jelly dimensions (kept harmonious with Ember's classic orb proportions)
    val baseRadius = r * 0.46f
    val rx = baseRadius * (1f + totalSquash * 0.55f)
    val ry = baseRadius * (1f - totalSquash * 0.48f)

    // 1. Soft atmospheric outer glow (preserves Ember's signature halo on black/white paper)
    drawCircle(
        Brush.radialGradient(
            listOf(
                c.copy(alpha = alpha * (0.40f + 0.16f * breath)),
                c.copy(alpha = alpha * 0.11f),
                Color.Transparent,
            ),
            center = center,
            radius = r * 1.85f,
        ),
        radius = r * 1.85f,
        center = center,
    )

    // 2. Delicate breathing hairline ring (signature Still/Ember motif)
    drawCircle(
        c.copy(alpha = alpha * (0.24f - 0.12f * breath)),
        radius = baseRadius * (1.42f + 0.18f * breath),
        center = center,
        style = Stroke(width = 1.dp.toPx()),
    )

    val stackTilt = state.tilt.value +
        (if (weightLevel > 0f) sin(t * 2.6f) * 4.2f * weightLevel else 0f) +
        state.stackSway.value * 6f

    // 3. Tiny ground shadow beneath its feet so it feels grounded in its space
    val shadowY = anchor.y + roamPx.y + baseRadius * 1.18f
    val liftFactor = ((-hopPx - walkBob) / (28.dp.toPx())).coerceIn(0f, 0.5f)
    drawOval(
        color = (if (darkTheme) Color.Black else inkColor).copy(alpha = alpha * (0.20f - liftFactor * 0.14f)),
        topLeft = Offset(center.x - rx * (0.72f - liftFactor * 0.3f), shadowY - 3.dp.toPx()),
        size = Size(rx * (1.44f - liftFactor * 0.6f), 6.dp.toPx()),
    )

    rotate(degrees = stackTilt * 0.55f, pivot = center) {
        val limbColor = lerp(c, Color.Black, if (darkTheme) 0.14f else 0.18f).copy(alpha = alpha * 0.94f)
        val armColor = lerp(c, Color.White, 0.08f).copy(alpha = alpha * 0.95f)

        // 4. Tiny stubby legs (alternating waddle when roaming, bent when overloaded)
        val legSpread = rx * 0.38f
        val legW = (rx * 0.24f).coerceAtLeast(3.dp.toPx())
        val legH = (ry * (if (mood == MascotMood.OVERLOADED) 0.24f else 0.31f)).coerceAtLeast(3.dp.toPx())
        val leftStride = if (state.walking) sin(state.walkPhase) * 3.5f.dp.toPx() else 0f
        val rightStride = if (state.walking) -sin(state.walkPhase) * 3.5f.dp.toPx() else 0f
        val leftLegCenter = Offset(center.x - legSpread, center.y + ry * 0.86f + leftStride * 0.5f)
        val rightLegCenter = Offset(center.x + legSpread, center.y + ry * 0.86f + rightStride * 0.5f)

        drawRoundRect(
            color = limbColor,
            topLeft = Offset(leftLegCenter.x - legW / 2f, leftLegCenter.y - legH * 0.35f),
            size = Size(legW, legH),
            cornerRadius = CornerRadius(legW / 2f, legW / 2f),
        )
        drawRoundRect(
            color = limbColor,
            topLeft = Offset(rightLegCenter.x - legW / 2f, rightLegCenter.y - legH * 0.35f),
            size = Size(legW, legH),
            cornerRadius = CornerRadius(legW / 2f, legW / 2f),
        )

        // 5. Tiny arms (reach UP to hold stacked files in Send mode, open in Receive, droop when Sad)
        val armSway = sin(t * 2.8f) * 3.dp.toPx()
        val armW = (rx * 0.22f).coerceAtLeast(3.dp.toPx())
        val armH = (ry * 0.36f).coerceAtLeast(4.dp.toPx())
        val hasFiles = files.isNotEmpty()

        val (leftArmAngle, rightArmAngle, leftArmOffset, rightArmOffset) = when {
            hasFiles -> {
                // Holding up the stack! Arms reach high above the shoulders and tremble if heavy.
                val armShake = if (weightLevel > 0f) sin(t * 30f) * 3.5f * weightLevel else 0f
                Quad(
                    -142f + armShake,
                    142f - armShake,
                    Offset(-rx * 0.86f, -ry * 0.34f),
                    Offset(rx * 0.86f, -ry * 0.34f),
                )
            }
            mood == MascotMood.HAPPY || mood == MascotMood.LINKING -> {
                val wave = sin(t * 14f) * 14f
                Quad(-135f + wave, 135f - wave, Offset(-rx * 0.90f, -ry * 0.24f), Offset(rx * 0.90f, -ry * 0.24f))
            }
            mood == MascotMood.RECEIVING -> {
                Quad(-102f, 102f, Offset(-rx * 0.94f, -ry * 0.04f), Offset(rx * 0.94f, -ry * 0.04f))
            }
            mood == MascotMood.SAD -> {
                Quad(-22f, 22f, Offset(-rx * 0.88f, ry * 0.24f), Offset(rx * 0.88f, ry * 0.24f))
            }
            else -> {
                val swayDeg = sin(t * 2.4f) * 10f
                Quad(
                    -42f + swayDeg,
                    42f - swayDeg,
                    Offset(-rx * 0.88f, ry * 0.08f + armSway * 0.2f),
                    Offset(rx * 0.88f, ry * 0.08f - armSway * 0.2f),
                )
            }
        }

        rotate(degrees = leftArmAngle, pivot = center + leftArmOffset) {
            drawRoundRect(
                color = armColor,
                topLeft = center + leftArmOffset - Offset(armW / 2f, armH * 0.2f),
                size = Size(armW, armH),
                cornerRadius = CornerRadius(armW / 2f, armW / 2f),
            )
        }
        rotate(degrees = rightArmAngle, pivot = center + rightArmOffset) {
            drawRoundRect(
                color = armColor,
                topLeft = center + rightArmOffset - Offset(armW / 2f, armH * 0.2f),
                size = Size(armW, armH),
                cornerRadius = CornerRadius(armW / 2f, armW / 2f),
            )
        }

        // 6. Soft organic jelly/ember body (cubic Bezier blob with subtle alive wobble)
        val bodyPath = buildJellyPath(
            center = center,
            rx = rx,
            ry = ry,
            time = t,
            wobbleAmp = 0.025f + state.jiggle.value * 0.06f + weightLevel * 0.018f,
        )

        val bodyBrush = Brush.radialGradient(
            colorStops = arrayOf(
                0.0f to lerp(c, Color.White, 0.62f).copy(alpha = alpha),
                0.45f to c.copy(alpha = alpha * 0.96f),
                0.88f to lerp(c, Color.Black, 0.16f).copy(alpha = alpha * 0.94f),
                1.0f to lerp(c, Color.Black, 0.28f).copy(alpha = alpha * 0.85f),
            ),
            center = center + Offset(-rx * 0.28f, -ry * 0.34f),
            radius = maxOf(rx, ry) * 1.48f,
        )
        drawPath(bodyPath, brush = bodyBrush)

        // Subtle rim glow highlight on top-left to give it glossy jelly tangibility
        drawPath(
            bodyPath,
            color = Color.White.copy(alpha = alpha * 0.22f),
            style = Stroke(width = 1.2f.dp.toPx()),
        )
        drawOval(
            color = Color.White.copy(alpha = alpha * 0.34f),
            topLeft = center + Offset(-rx * 0.56f, -ry * 0.68f),
            size = Size(rx * 0.38f, ry * 0.19f),
        )
        drawCircle(
            color = Color.White.copy(alpha = alpha * 0.28f),
            radius = rx * 0.07f,
            center = center + Offset(-rx * 0.22f, -ry * 0.72f),
        )

        // 7. Expressive animated face
        val gazeShift = Offset(state.lookX.value * rx * 0.18f, state.lookY.value * ry * 0.13f)
        val faceCenter = center + gazeShift + Offset(0f, ry * (if (mood == MascotMood.SAD) 0.12f else 0.02f))
        val eyeColor = lerp(inkColor, Color(0xFF1A1412), if (darkTheme) 0.15f else 0.85f).copy(alpha = alpha * 0.88f)
        val cheekColor = Color(0xFFFF6E7A).copy(alpha = alpha * (0.28f + 0.36f * state.blush.value + if (mood == MascotMood.OVERLOADED) 0.22f else 0f))

        val eyeSpacing = rx * 0.34f
        val eyeBaseR = (rx * 0.095f).coerceAtLeast(2.2f.dp.toPx())
        val leftEye = faceCenter + Offset(-eyeSpacing, -ry * 0.06f)
        val rightEye = faceCenter + Offset(eyeSpacing, -ry * 0.06f)

        // Blush cheeks
        drawOval(
            color = cheekColor,
            topLeft = leftEye + Offset(-eyeBaseR * 2.1f, eyeBaseR * 1.15f),
            size = Size(eyeBaseR * 2.2f, eyeBaseR * 1.2f),
        )
        drawOval(
            color = cheekColor,
            topLeft = rightEye + Offset(-eyeBaseR * 0.1f, eyeBaseR * 1.15f),
            size = Size(eyeBaseR * 2.2f, eyeBaseR * 1.2f),
        )

        val strokeW = (rx * 0.062f).coerceAtLeast(1.6f.dp.toPx())
        val blinkClosed = state.blink.value > 0.65f

        when {
            mood == MascotMood.HAPPY || mood == MascotMood.PETTED -> {
                // Cozy joyful arcs ^ ^
                drawArcEye(leftEye, eyeBaseR * 1.35f, strokeW, eyeColor, up = mood == MascotMood.HAPPY)
                drawArcEye(rightEye, eyeBaseR * 1.35f, strokeW, eyeColor, up = mood == MascotMood.HAPPY)
            }
            mood == MascotMood.OVERLOADED -> {
                // Cute straining > < eyes!
                drawChevronEye(leftEye, eyeBaseR * 1.35f, strokeW, eyeColor, pointRight = true)
                drawChevronEye(rightEye, eyeBaseR * 1.35f, strokeW, eyeColor, pointRight = false)
            }
            mood == MascotMood.STARTLED -> {
                // Surprised wide eyes with tiny sparkle
                drawCircle(eyeColor, eyeBaseR * 1.35f, leftEye)
                drawCircle(eyeColor, eyeBaseR * 1.35f, rightEye)
                drawCircle(Color.White.copy(alpha = alpha * 0.85f), eyeBaseR * 0.45f, leftEye + Offset(-eyeBaseR * 0.35f, -eyeBaseR * 0.35f))
                drawCircle(Color.White.copy(alpha = alpha * 0.85f), eyeBaseR * 0.45f, rightEye + Offset(-eyeBaseR * 0.35f, -eyeBaseR * 0.35f))
            }
            mood == MascotMood.SLEEPY || blinkClosed -> {
                // Soft closed sleepy lines
                drawLine(eyeColor, leftEye + Offset(-eyeBaseR * 1.15f, 0f), leftEye + Offset(eyeBaseR * 1.15f, 0f), strokeW, StrokeCap.Round)
                drawLine(eyeColor, rightEye + Offset(-eyeBaseR * 1.15f, 0f), rightEye + Offset(eyeBaseR * 1.15f, 0f), strokeW, StrokeCap.Round)
            }
            else -> {
                // Classic friendly dot eyes with a bright tiny highlight
                val eyeScaleY = if (mood == MascotMood.STRUGGLING) 0.88f else 1.12f
                drawOval(
                    eyeColor,
                    topLeft = leftEye - Offset(eyeBaseR * 0.92f, eyeBaseR * eyeScaleY),
                    size = Size(eyeBaseR * 1.84f, eyeBaseR * 2f * eyeScaleY),
                )
                drawOval(
                    eyeColor,
                    topLeft = rightEye - Offset(eyeBaseR * 0.92f, eyeBaseR * eyeScaleY),
                    size = Size(eyeBaseR * 1.84f, eyeBaseR * 2f * eyeScaleY),
                )
                // Tiny life catchlight dots
                drawCircle(Color.White.copy(alpha = alpha * 0.82f), eyeBaseR * 0.34f, leftEye + Offset(-eyeBaseR * 0.28f, -eyeBaseR * 0.38f))
                drawCircle(Color.White.copy(alpha = alpha * 0.82f), eyeBaseR * 0.34f, rightEye + Offset(-eyeBaseR * 0.28f, -eyeBaseR * 0.38f))

                // Little determined brows when struggling with 3 files
                if (mood == MascotMood.STRUGGLING) {
                    drawLine(
                        eyeColor,
                        leftEye + Offset(-eyeBaseR * 1.2f, -eyeBaseR * 2.1f),
                        leftEye + Offset(eyeBaseR * 0.9f, -eyeBaseR * 1.4f),
                        strokeW * 0.85f,
                        StrokeCap.Round,
                    )
                    drawLine(
                        eyeColor,
                        rightEye + Offset(eyeBaseR * 1.2f, -eyeBaseR * 2.1f),
                        rightEye + Offset(-eyeBaseR * 0.9f, -eyeBaseR * 1.4f),
                        strokeW * 0.85f,
                        StrokeCap.Round,
                    )
                }
            }
        }

        // Mouth
        val mouthCenter = faceCenter + Offset(0f, ry * 0.22f)
        val mouthW = rx * 0.16f
        when (mood) {
            MascotMood.HAPPY -> {
                val p = Path().apply {
                    moveTo(mouthCenter.x - mouthW, mouthCenter.y - strokeW * 0.4f)
                    quadraticTo(mouthCenter.x, mouthCenter.y + mouthW * 1.1f, mouthCenter.x + mouthW, mouthCenter.y - strokeW * 0.4f)
                }
                drawPath(p, eyeColor, style = Stroke(strokeW * 0.92f, cap = StrokeCap.Round))
            }
            MascotMood.STARTLED -> {
                drawOval(
                    eyeColor,
                    topLeft = mouthCenter - Offset(mouthW * 0.42f, mouthW * 0.48f),
                    size = Size(mouthW * 0.84f, mouthW * 0.96f),
                )
            }
            MascotMood.STRUGGLING, MascotMood.OVERLOADED -> {
                // Tiny wavy effort mouth ~
                val waveH = mouthW * (if (mood == MascotMood.OVERLOADED) 0.52f else 0.32f)
                val p = Path().apply {
                    moveTo(mouthCenter.x - mouthW * 0.95f, mouthCenter.y)
                    cubicTo(
                        mouthCenter.x - mouthW * 0.35f, mouthCenter.y - waveH,
                        mouthCenter.x + mouthW * 0.35f, mouthCenter.y + waveH,
                        mouthCenter.x + mouthW * 0.95f, mouthCenter.y,
                    )
                }
                drawPath(p, eyeColor, style = Stroke(strokeW * 0.9f, cap = StrokeCap.Round))
            }
            MascotMood.SAD -> {
                val p = Path().apply {
                    moveTo(mouthCenter.x - mouthW * 0.8f, mouthCenter.y + mouthW * 0.35f)
                    quadraticTo(mouthCenter.x, mouthCenter.y - mouthW * 0.45f, mouthCenter.x + mouthW * 0.8f, mouthCenter.y + mouthW * 0.35f)
                }
                drawPath(p, eyeColor, style = Stroke(strokeW * 0.9f, cap = StrokeCap.Round))
            }
            MascotMood.SLEEPY -> {
                drawCircle(eyeColor.copy(alpha = eyeColor.alpha * 0.7f), strokeW * 0.8f, mouthCenter)
            }
            else -> {
                // Gentle friendly smile
                val smileDrop = if (mood == MascotMood.PETTED || mood == MascotMood.RECEIVING || mood == MascotMood.CARRYING) 0.72f else 0.48f
                val p = Path().apply {
                    moveTo(mouthCenter.x - mouthW * 0.75f, mouthCenter.y)
                    quadraticTo(mouthCenter.x, mouthCenter.y + mouthW * smileDrop, mouthCenter.x + mouthW * 0.75f, mouthCenter.y)
                }
                drawPath(p, eyeColor, style = Stroke(strokeW * 0.88f, cap = StrokeCap.Round))
            }
        }

        // 8. Animated sweat drop when carrying 3+ files!
        if (mood == MascotMood.STRUGGLING || mood == MascotMood.OVERLOADED) {
            val sp = state.sweatProgress
            val dropX = center.x + rx * 0.78f
            val dropY = center.y - ry * 0.56f + sp * (ry * 0.58f)
            val dropA = (1f - sp).coerceIn(0f, 1f) * alpha * 0.82f
            val dropR = (rx * (if (mood == MascotMood.OVERLOADED) 0.14f else 0.10f))
            val dropPath = Path().apply {
                moveTo(dropX, dropY - dropR * 1.4f)
                quadraticTo(dropX + dropR * 1.1f, dropY + dropR * 0.3f, dropX, dropY + dropR * 0.9f)
                quadraticTo(dropX - dropR * 1.1f, dropY + dropR * 0.3f, dropX, dropY - dropR * 1.4f)
                close()
            }
            drawPath(dropPath, Color(0xFF8CD5FF).copy(alpha = dropA))
        }
    }

    // 9. Animated stacked files balanced right on top of Ember's head!
    if (files.isNotEmpty()) {
        drawStackedFiles(
            headTop = center + Offset(0f, -ry * 0.92f),
            bodyRx = rx,
            files = files,
            state = state,
            alpha = alpha,
            weightLevel = weightLevel,
            darkTheme = darkTheme,
            inkColor = inkColor,
            accentColor = accentColor,
            baseTilt = stackTilt,
        )
    }
}

private fun DrawScope.drawStackedFiles(
    headTop: Offset,
    bodyRx: Float,
    files: List<Outgoing>,
    state: MascotState,
    alpha: Float,
    weightLevel: Float,
    darkTheme: Boolean,
    inkColor: Color,
    accentColor: Color,
    baseTilt: Float,
) {
    val visible = files.take(5)
    val cardW = (bodyRx * 1.56f).coerceIn(38.dp.toPx(), 66.dp.toPx())
    val cardH = (cardW * 0.36f).coerceIn(14.dp.toPx(), 23.dp.toPx())
    val gap = cardH * 0.84f
    val t = state.ambientTime

    val cardFill = if (darkTheme) Color(0xFF1E2128) else Color(0xFFFFFFFF)
    val cardStroke = if (darkTheme) Color.White.copy(alpha = 0.22f * alpha) else Color.Black.copy(alpha = 0.14f * alpha)
    val shadowColor = Color.Black.copy(alpha = (if (darkTheme) 0.35f else 0.12f) * alpha)

    visible.forEachIndexed { idx, file ->
        val drop = (state.cardDrops[file.uri.toString()]?.value ?: 1f).coerceIn(0f, 1.15f)
        val dropOffsetY = -(1f - drop.coerceAtMost(1f)) * 56.dp.toPx()

        // Deterministic slight offset/angle per file URI so existing cards never jump when adding another
        val h = file.uri.hashCode()
        val detAngle = ((h % 13) - 6) * 0.85f
        val detShiftX = (((h / 13) % 7) - 3) * 0.9f.dp.toPx()

        // Higher cards lag and sway more dramatically like a real tower!
        val stackFactor = (idx + 1).toFloat().pow(1.28f)
        val swayOffset = (sin(t * 2.5f + idx * 0.35f) * 2.0f.dp.toPx() * weightLevel +
            state.stackSway.value * 5.dp.toPx()) * stackFactor * 0.45f
        val swayAngle = baseTilt * (0.4f + idx * 0.25f) + detAngle +
            state.stackSway.value * (idx + 1) * 2.8f

        val cardCenter = Offset(
            x = headTop.x + detShiftX + swayOffset,
            y = headTop.y - cardH * 0.55f - idx * gap + dropOffsetY,
        )
        val cardAlpha = (alpha * (drop * 1.4f).coerceIn(0f, 1f))
        val corner = CornerRadius(5.dp.toPx(), 5.dp.toPx())
        val scaleW = 1f - (idx * 0.025f).coerceAtMost(0.10f)
        val w = cardW * scaleW
        val hPx = cardH

        rotate(degrees = swayAngle, pivot = cardCenter) {
            val tl = Offset(cardCenter.x - w / 2f, cardCenter.y - hPx / 2f)

            // Soft contact shadow
            drawRoundRect(
                color = shadowColor.copy(alpha = shadowColor.alpha * cardAlpha),
                topLeft = tl + Offset(0f, 2.dp.toPx()),
                size = Size(w, hPx),
                cornerRadius = corner,
            )

            // Minimalist paper card body
            drawRoundRect(
                color = lerp(cardFill, accentColor, if (idx == 0) 0.14f else 0.08f).copy(alpha = cardAlpha * 0.96f),
                topLeft = tl,
                size = Size(w, hPx),
                cornerRadius = corner,
            )
            drawRoundRect(
                color = cardStroke.copy(alpha = cardStroke.alpha * cardAlpha),
                topLeft = tl,
                size = Size(w, hPx),
                cornerRadius = corner,
                style = Stroke(width = 1.dp.toPx()),
            )

            // Tiny file-type accent pip & minimalist lines
            val mime = file.meta.mime
            val glyphX = tl.x + hPx * 0.52f
            val glyphY = cardCenter.y
            val pipR = hPx * 0.22f
            when {
                mime.startsWith("image/") -> {
                    drawCircle(accentColor.copy(alpha = cardAlpha * 0.9f), pipR * 0.65f, Offset(glyphX, glyphY - pipR * 0.2f))
                    drawLine(
                        inkColor.copy(alpha = cardAlpha * 0.4f),
                        Offset(glyphX - pipR, glyphY + pipR * 0.65f),
                        Offset(glyphX + pipR, glyphY + pipR * 0.65f),
                        1.4f.dp.toPx(),
                        StrokeCap.Round,
                    )
                }
                mime.startsWith("video/") -> {
                    val tri = Path().apply {
                        moveTo(glyphX - pipR * 0.55f, glyphY - pipR * 0.7f)
                        lineTo(glyphX + pipR * 0.85f, glyphY)
                        lineTo(glyphX - pipR * 0.55f, glyphY + pipR * 0.7f)
                        close()
                    }
                    drawPath(tri, accentColor.copy(alpha = cardAlpha * 0.92f))
                }
                mime.startsWith("audio/") -> {
                    val barW = 1.5f.dp.toPx()
                    drawLine(accentColor.copy(alpha = cardAlpha * 0.85f), Offset(glyphX - 3.dp.toPx(), glyphY - 2.dp.toPx()), Offset(glyphX - 3.dp.toPx(), glyphY + 2.dp.toPx()), barW, StrokeCap.Round)
                    drawLine(accentColor.copy(alpha = cardAlpha * 0.95f), Offset(glyphX, glyphY - 4.dp.toPx()), Offset(glyphX, glyphY + 4.dp.toPx()), barW, StrokeCap.Round)
                    drawLine(accentColor.copy(alpha = cardAlpha * 0.75f), Offset(glyphX + 3.dp.toPx(), glyphY - 2.5f.dp.toPx()), Offset(glyphX + 3.dp.toPx(), glyphY + 2.5f.dp.toPx()), barW, StrokeCap.Round)
                }
                else -> {
                    drawCircle(accentColor.copy(alpha = cardAlpha * 0.82f), pipR * 0.62f, Offset(glyphX, glyphY))
                }
            }

            // Tiny decorative text-line strokes on the right side of the card
            val lineStart = tl.x + hPx * 1.05f
            val lineEnd = tl.x + w - hPx * 0.42f
            if (lineEnd > lineStart + 6.dp.toPx()) {
                drawLine(
                    inkColor.copy(alpha = cardAlpha * 0.42f),
                    Offset(lineStart, cardCenter.y - hPx * 0.14f),
                    Offset(lineEnd, cardCenter.y - hPx * 0.14f),
                    1.4f.dp.toPx(),
                    StrokeCap.Round,
                )
                drawLine(
                    inkColor.copy(alpha = cardAlpha * 0.22f),
                    Offset(lineStart, cardCenter.y + hPx * 0.18f),
                    Offset(lineStart + (lineEnd - lineStart) * 0.6f, cardCenter.y + hPx * 0.18f),
                    1.4f.dp.toPx(),
                    StrokeCap.Round,
                )
            }
        }
    }
}

private fun buildJellyPath(
    center: Offset,
    rx: Float,
    ry: Float,
    time: Float,
    wobbleAmp: Float,
): Path {
    val path = Path()
    val count = 12
    val pts = Array(count) { i ->
        val angle = (i.toFloat() / count) * (2f * PI.toFloat())
        val wob = 1f +
            sin(angle * 3f + time * 2.6f) * wobbleAmp +
            cos(angle * 2f - time * 1.9f) * (wobbleAmp * 0.6f)
        Offset(
            center.x + cos(angle) * rx * wob,
            center.y + sin(angle) * ry * wob,
        )
    }
    val startMid = Offset((pts[count - 1].x + pts[0].x) * 0.5f, (pts[count - 1].y + pts[0].y) * 0.5f)
    path.moveTo(startMid.x, startMid.y)
    for (i in 0 until count) {
        val next = pts[(i + 1) % count]
        val mid = Offset((pts[i].x + next.x) * 0.5f, (pts[i].y + next.y) * 0.5f)
        path.quadraticTo(pts[i].x, pts[i].y, mid.x, mid.y)
    }
    path.close()
    return path
}

private fun DrawScope.drawArcEye(center: Offset, r: Float, stroke: Float, color: Color, up: Boolean) {
    val p = Path().apply {
        if (up) {
            moveTo(center.x - r, center.y + r * 0.25f)
            quadraticTo(center.x, center.y - r * 1.15f, center.x + r, center.y + r * 0.25f)
        } else {
            moveTo(center.x - r, center.y - r * 0.25f)
            quadraticTo(center.x, center.y + r * 0.9f, center.x + r, center.y - r * 0.25f)
        }
    }
    drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.drawChevronEye(center: Offset, r: Float, stroke: Float, color: Color, pointRight: Boolean) {
    val dir = if (pointRight) 1f else -1f
    val p = Path().apply {
        moveTo(center.x - r * 0.6f * dir, center.y - r * 0.65f)
        lineTo(center.x + r * 0.6f * dir, center.y)
        lineTo(center.x - r * 0.6f * dir, center.y + r * 0.65f)
    }
    drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
