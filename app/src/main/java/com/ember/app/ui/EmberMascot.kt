package com.ember.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.ember.app.Outgoing
import com.ember.app.Phase
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sign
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

/**
 * A small piece of business for a mascot that has been left alone: the things a toddler does when it thinks
 * nobody is watching. Each one is a face for a moment, and a few of them move it a little.
 */
internal enum class MascotBit(val holdMs: Long) {
    NONE(0),
    WINK(720),
    SQUINT(900),
    GAPE(820),
    PUFF(1_100),
    SPARKLE(1_000),
    HICCUP(620),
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
    /** A crowd's blink, set frame by frame by [Alive] instead of animated. */
    var blinkNow by mutableFloatStateOf(0f)

    // Sway angle for the stack of files perched on top of the head
    val stackSway = Animatable(0f)

    // How far the flipper arms reach out of the body: up and out when glad, tucked at rest
    val armReach = Animatable(0f)

    // Subtle continuous clock values
    var walkPhase by mutableFloatStateOf(0f)
    var ambientTime by mutableFloatStateOf(0f)
    var walking by mutableStateOf(false)

    /** The little bit of business it is in the middle of while nothing is happening. See [MascotBit]. */
    var bit by mutableStateOf(MascotBit.NONE)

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

    // ---- arms reach out of the body between poses ----
    LaunchedEffect(mood) {
        val target = when (mood) {
            MascotMood.HAPPY, MascotMood.LINKING -> 0.9f
            MascotMood.RECEIVING, MascotMood.STARTLED -> 0.6f
            else -> 0f
        }
        state.armReach.animateTo(target, spring(dampingRatio = 0.5f, stiffness = 200f))
    }

    // ---- a toddler minding its own business ----
    // Keyed on the things that decide the mood, not on the mood itself: the mood is recomputed every frame by the
    // drawing, but this effect only sees what the last recomposition said, so keying on it could leave it asleep
    // in here for a long time. It asks fresh each time instead.
    LaunchedEffect(phase::class, files.size, sad) {
        state.bit = MascotBit.NONE
        val bits = MascotBit.entries.filter { it != MascotBit.NONE }
        while (true) {
            delay(Random.nextLong(3_200L, 7_400L))
            // Ask again: the mood this was launched with is a moment, not a promise.
            val now = state.moodFor(phase, files.size, sad)
            if (now != MascotMood.IDLE && now != MascotMood.CURIOUS) {
                state.bit = MascotBit.NONE
                continue
            }
            val bit = bits.random()
            state.bit = bit
            // The ones that move it too, so the face is not the only thing happening.
            when (bit) {
                MascotBit.HICCUP -> {
                    state.squash.snapTo(-0.10f)
                    state.squash.animateTo(0.14f, tween(90))
                    state.squash.animateTo(0f, spring(dampingRatio = 0.4f, stiffness = 420f))
                }
                MascotBit.PUFF -> {
                    state.squash.snapTo(0.07f)
                    state.squash.animateTo(0f, spring(dampingRatio = 0.6f, stiffness = 300f))
                    state.blush.animateTo(0.7f, tween(200))
                }
                MascotBit.SPARKLE -> state.blush.animateTo(0.5f, tween(160))
                else -> {}
            }
            delay(bit.holdMs)
            state.bit = MascotBit.NONE
            if (bit == MascotBit.PUFF || bit == MascotBit.SPARKLE) state.blush.animateTo(0f, tween(450))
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
    LaunchedEffect(phase::class, files.size, dragging, sad, mood) {
        // Whatever happens next, it is not walking: the flag was set before the glide, so a walk cancelled
        // half-way used to leave it waddling on the spot.
        state.walking = false

        // Nodding off is a change of time, not of state, so this loop cannot wait to be restarted when it
        // happens: it asks how the mascot feels before every walk, and a sleeping one sits down and stays there.
        fun asleep() = state.moodFor(phase, files.size, sad) == MascotMood.SLEEPY
        suspend fun sit() {
            state.walking = false
            state.roamX.snapTo(0f)      // unseen: the drawing ignores the roam entirely while it is asleep
            state.roamY.snapTo(0f)
            launch { state.tilt.animateTo(0f, tween(500, easing = Soft)) }
            launch { state.lookX.animateTo(0f, tween(600, easing = Soft)) }
            launch { state.lookY.animateTo(0.25f, tween(600, easing = Soft)) }
            // The plop. Any hop it was in the middle of is already over (SLEEPY has no hop), so this is the
            // landing: squashed wide, a small rebound, then settled and still until it is woken.
            state.squash.snapTo(0f)
            state.squash.animateTo(0.26f, tween(170, easing = FastOutSlowInEasing))
            state.squash.animateTo(-0.05f, tween(150, easing = Soft))
            state.squash.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 260f))
        }

        if (dragging || sad || phase is Phase.Moving || phase is Phase.NeedAccess) {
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

        // Only the falling asleep plops once; sitting is a state, not something to repeat every second.
        var seated = false
        while (true) {
            // Asleep: sat down and staying there. The loop keeps looking rather than ending, so waking up needs
            // nothing to recompose to notice — a tap changes how it feels, not how it is laid out.
            if (asleep()) {
                if (!seated) { seated = true; sit() }
                delay(700L)
                continue
            }
            seated = false
            val pause = when {
                phase is Phase.Neutral -> Random.nextLong(2400L, 4600L)
                phase is Phase.Send && files.size >= 3 -> Random.nextLong(1400L, 2600L)
                else -> Random.nextLong(2000L, 3800L)
            }
            delay(pause)
            if (asleep()) continue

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

/** Glossy ember blob: dome body, swirl tuft, glowing face, nub hands and feet, mood effects. */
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
    arms: Boolean = true,
) {
    if (r <= 2f || alpha <= 0.01f) return

    val t = state.ambientTime
    val tau = 2f * PI.toFloat()
    val u = r * 0.56f // half body width
    val happy = mood == MascotMood.HAPPY || mood == MascotMood.LINKING
    val petted = mood == MascotMood.PETTED
    val droopy = mood == MascotMood.SAD || mood == MascotMood.SLEEPY
    val loaded = files.isNotEmpty()

    // Asleep means at home. The drawing ignores the roam and the walk outright, so nothing can drag a sleeping
    // mascot around — not even a walk that was still in flight when it nodded off.
    val asleep = mood == MascotMood.SLEEPY
    val roam = if (asleep) Offset.Zero else Offset(state.roamX.value.dp.toPx(), state.roamY.value.dp.toPx())
    val walking = state.walking && !asleep
    val bit = state.bit
    val weight = when (mood) {
        MascotMood.OVERLOADED -> 1f
        MascotMood.STRUGGLING -> 0.6f
        MascotMood.BALANCING -> 0.25f
        else -> 0f
    }

    // Motion: waddle, double hop, breathing, squash and stretch
    val speed = if (walking) (state.roamX.velocity / 30f).coerceIn(-1f, 1f) else 0f
    val step = if (walking) sin(state.walkPhase) else 0f
    val beat = t % 4f
    val hop = when {
        happy -> abs(sin(t * 7f))
        (mood == MascotMood.IDLE || mood == MascotMood.CURIOUS) && beat < 0.7f -> abs(sin(beat / 0.35f * PI.toFloat()))
        else -> 0f
    }
    val lift = hop * u * 0.16f + abs(step) * u * 0.06f - state.hopY.value.dp.toPx()
    val squash = (state.squash.value + weight * 0.12f + (breath - 0.5f) * 0.06f +
        sin(t * 20f) * state.jiggle.value * 0.1f + (if (happy) (0.5f - hop) * 0.12f else 0f) +
        (if (droopy) 0.1f else 0f)).coerceIn(-0.25f, 0.4f)
    val rx = u * (1f + squash * 0.5f)
    val ry = u * (1f - squash * 0.5f)
    val ground = anchor.y + roam.y + u * 0.82f
    val center = Offset(
        anchor.x + roam.x + sin(t * 24f) * weight * 1.2f.dp.toPx(),
        ground - ry * 0.82f - lift,
    )
    fun at(x: Float, y: Float) = center + Offset(x * rx, y * ry)
    fun Path.to(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) {
        val a = at(x1, y1); val b = at(x2, y2); val e = at(x, y)
        cubicTo(a.x, a.y, b.x, b.y, e.x, e.y)
    }

    val warm = if (c.blue > c.red) Color(0xFFD8F6FF) else Color(0xFFFFD45A)
    val light = lerp(c, warm, 0.35f)
    val deep = lerp(c, Color(0xFF3A0818), 0.28f)
    val glow = lerp(c, warm, 0.85f).copy(alpha = alpha)

    // Halo and floor light
    drawCircle(
        Brush.radialGradient(
            listOf(c.copy(alpha = alpha * (0.30f + 0.1f * breath)), Color.Transparent),
            center = center, radius = u * 2.3f,
        ),
        u * 2.3f, center,
    )
    val pool = u * (1.3f - hop * 0.2f)
    drawOval(
        Brush.radialGradient(
            listOf(c.copy(alpha = alpha * 0.55f), Color.Transparent),
            center = Offset(center.x, ground), radius = pool,
        ),
        topLeft = Offset(center.x - pool, ground - pool * 0.16f),
        size = Size(pool * 2f, pool * 0.32f),
    )

    // Soft lit nub for feet and hands
    fun nub(p: Offset, w: Float, h: Float, deg: Float) = rotate(deg, p) {
        val tl = p - Offset(w / 2f, h / 2f)
        drawOval(
            Brush.verticalGradient(
                listOf(deep.copy(alpha = alpha), light.copy(alpha = alpha)),
                startY = tl.y, endY = tl.y + h,
            ),
            tl, Size(w, h),
        )
        drawOval(light.copy(alpha = alpha * 0.45f), tl, Size(w, h), style = Stroke(u * 0.035f))
    }
    // A glossy shape: gradient core plus an inner rim of light
    fun blob(path: Path) {
        drawPath(path, c.copy(alpha = alpha * 0.18f), style = Stroke(u * 0.12f, join = StrokeJoin.Round))
        drawPath(
            path,
            Brush.radialGradient(
                0f to deep.copy(alpha = alpha),
                0.45f to lerp(deep, c, 0.6f).copy(alpha = alpha),
                1f to light.copy(alpha = alpha),
                center = at(0f, -0.3f), radius = u * 1.25f,
            ),
        )
        clipPath(path) {
            listOf(0.30f to 0.10f, 0.17f to 0.16f, 0.07f to 0.35f).forEach { (w, a) ->
                drawPath(path, light.copy(alpha = alpha * a), style = Stroke(u * w))
            }
        }
    }

    // Motion lines trail behind while running
    if (abs(speed) > 0.25f) {
        for (i in 0..2) {
            val x = -speed.sign * (1.25f + ((t * 3f + i * 0.33f) % 1f) * 0.4f)
            drawLine(
                light.copy(alpha = alpha * abs(speed) * 0.8f),
                at(x, 0.05f + i * 0.24f), at(x - speed.sign * 0.28f, 0.05f + i * 0.24f),
                u * 0.05f, StrokeCap.Round,
            )
        }
    }

    rotate(state.tilt.value * 0.6f + speed * 8f + sin(t * 2.6f) * 4f * weight, Offset(center.x, ground)) {
        // Feet roll through an arc: lift and reach forward, then press flat
        var shape = Path().apply {
            moveTo(at(0f, -0.70f).x, at(0f, -0.70f).y)
            to(0.58f, -0.70f, 1f, -0.28f, 1f, 0.18f)
            to(1f, 0.56f, 0.66f, 0.70f, 0f, 0.70f)
            to(-0.66f, 0.70f, -1f, 0.56f, -1f, 0.18f)
            to(-1f, -0.28f, -0.58f, -0.70f, 0f, -0.70f)
            close()
        }
        for (side in listOf(-1f, 1f)) {
            val phase = state.walkPhase + if (side > 0f) PI.toFloat() else 0f
            val up = if (walking) maxOf(0f, sin(phase)) else hop * 0.5f
            val swing = if (walking) cos(phase) * 0.16f * speed.sign else 0f
            shape += limb(
                at(side * 0.40f, 0.48f), at(side * 0.43f + swing, 0.70f - up * 0.14f), at(side * 0.41f, 0.62f),
                u * 0.23f, u * (0.20f - up * 0.015f),
            )
        }

        // Arms are always there: soft flippers that trail their own motion
        if (arms && !loaded && !petted) {
            val reach = state.armReach.value
            for (side in listOf(-1f, 1f)) {
                val beatA = if (happy) t * 12f else t * 2.4f + side
                val amp = if (happy) 0.16f else 0.035f
                val swing = sin(beatA) * amp - step * side * 0.10f
                val drag = sin(beatA - 0.9f) * amp      // the middle lags the tip, so it bends
                shape += limb(
                    at(side * 0.76f, 0.18f),
                    at(side * (0.98f + 0.22f * reach), 0.38f - 0.44f * reach - swing),
                    at(side * (0.98f + 0.10f * reach), 0.25f - 0.14f * reach - drag),
                    u * 0.27f, u * 0.21f,
                )
            }
        }
        blob(shape)

        // Swirl tuft, lagging behind the body's movement; flattened under files or a hand
        if (!loaded) {
            val sway = sin(t * 2.8f) * 5f - speed * 12f + sin(t * 16f) * state.jiggle.value * 14f +
                state.stackSway.value * 8f + if (droopy) 24f else 0f
            rotate(sway, at(0.2f, -0.66f)) {
                blob(Path().apply {
                    moveTo(at(-0.27f, -0.68f).x, at(-0.27f, -0.68f).y)
                    to(-0.36f, -0.86f, -0.24f, -1.04f, -0.06f, -1.13f)
                    to(0.07f, -1.21f, 0.24f, -1.22f, 0.23f, -1.13f)
                    to(0.22f, -1.08f, 0.17f, -1.07f, 0.20f, -1.00f)
                    to(0.25f, -0.88f, 0.46f, -0.90f, 0.62f, -0.76f)
                    to(0.75f, -0.64f, 0.77f, -0.48f, 0.72f, -0.36f)
                    to(0.45f, -0.55f, 0.10f, -0.68f, -0.27f, -0.68f)
                    close()
                })
            }
        }

        // Face turns toward the gaze and running direction
        val fx = state.lookX.value * 0.14f + speed * 0.16f
        val fy = 0.14f + state.lookY.value * 0.1f + if (droopy) 0.08f else 0f

        // Cheeks: the warmth of a pet or a poke, and the roundness of a held breath.
        val cheeks = (state.blush.value.coerceIn(0f, 1f) * 0.55f + if (bit == MascotBit.PUFF) 0.55f else 0f)
            .coerceIn(0f, 1f)
        if (cheeks > 0.02f) {
            for (side in listOf(-1f, 1f)) {
                val c0 = at(fx + side * 0.62f, fy + 0.12f)
                drawOval(
                    glow.copy(alpha = alpha * 0.42f * cheeks),
                    c0 - Offset(u * 0.15f, u * 0.09f), Size(u * 0.30f, u * 0.18f),
                )
            }
        }

        val pen = Stroke(u * 0.065f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun line(build: Path.() -> Unit) = drawPath(Path().apply(build), glow, style = pen)
        fun Path.move(p: Offset) = moveTo(p.x, p.y)
        fun Path.dash(p: Offset) = lineTo(p.x, p.y)
        fun Path.curve(q: Offset, p: Offset) = quadraticTo(q.x, q.y, p.x, p.y)

        for (side in listOf(-1f, 1f)) {
            val x = fx + side * 0.37f
            val eye = at(x, fy)
            val e = u * 0.11f
            drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = alpha * 0.35f), Color.Transparent), eye, e * 2.4f), e * 2.4f, eye)
            when {
                // A bit of business while it is left alone: the face does something for a moment.
                bit == MascotBit.WINK && side < 0f ->
                    line { move(eye + Offset(-e, 0f)); curve(eye + Offset(0f, e * 0.9f), eye + Offset(e, 0f)) }
                bit == MascotBit.SQUINT -> {
                    // Narrowed, not shut: a squashed eye rather than the sleepy line or the wink's one lid.
                    val hh = e * 1.15f
                    drawOval(glow, eye - Offset(e * 0.8f, hh / 2f), Size(e * 1.6f, hh))
                }
                bit == MascotBit.GAPE -> {
                    val wide = 1.35f
                    val hh = e * 2.7f * wide * (1f - maxOf(state.blink.value, state.blinkNow) * 0.9f)
                    drawOval(glow, eye - Offset(e * 0.8f * wide, hh / 2f), Size(e * 1.6f * wide, hh))
                }
                mood == MascotMood.OVERLOADED || mood == MascotMood.STRUGGLING -> line {
                    move(eye + Offset(side * e, -e)); dash(eye + Offset(-side * e * 0.7f, 0f)); dash(eye + Offset(side * e, e))
                }
                happy || petted -> line {
                    move(eye + Offset(-e * 1.2f, e * 0.5f)); curve(eye + Offset(0f, -e * 1.4f), eye + Offset(e * 1.2f, e * 0.5f))
                }
                mood == MascotMood.SLEEPY -> line { move(eye + Offset(-e, 0f)); curve(eye + Offset(0f, e), eye + Offset(e, 0f)) }
                else -> {
                    val wide = if (mood == MascotMood.STARTLED) 1.25f else 1f
                    val h = e * 2.7f * wide * (1f - maxOf(state.blink.value, state.blinkNow) * 0.9f)
                    drawOval(glow, eye - Offset(e * 0.8f * wide, h / 2f), Size(e * 1.6f * wide, h))
                }
            }
        }

        // "w" mouth — or a small open one for a gasp or for cheeks full of held breath
        val m = at(fx, fy + 0.07f)
        val w = u * 0.14f
        if (bit == MascotBit.GAPE || bit == MascotBit.PUFF) {
            val r = w * (if (bit == MascotBit.GAPE) 0.52f else 0.40f)
            drawOval(glow, m - Offset(r, r * 1.1f), Size(r * 2f, r * 2.2f))
        } else {
            val dip = if (mood == MascotMood.SAD) -w * 0.6f else w * 0.8f
            line {
                move(m + Offset(-w, 0f))
                curve(m + Offset(-w / 2f, dip), m)
                curve(m + Offset(w / 2f, dip), m + Offset(w, 0f))
            }
        }

    }

    if (loaded) {
        drawStackedFiles(
            headTop = at(0f, -0.68f), bodyRx = rx, files = files, state = state, alpha = alpha,
            weightLevel = weight, darkTheme = darkTheme, inkColor = inkColor,
            accentColor = accentColor, baseTilt = state.tilt.value + sin(t * 2.6f) * 4f * weight,
        )
    }

    // Arms that cross in front: hugging the stack up, or folded in while being petted
    if (loaded || petted) {
        for (side in listOf(-1f, 1f)) {
            val strain = sin(t * 28f + side) * 0.015f * weight + sin(t * 3f + side) * 0.012f
            val arm = if (loaded) {
                limb(at(side * 0.82f, 0.10f), at(side * 0.80f, -0.66f + strain), at(side * 1.22f, -0.30f), u * 0.22f, u * 0.22f)
            } else {
                limb(at(side * 0.86f, 0.16f), at(side * 0.50f, 0.42f + strain * 2f), at(side * 0.82f, 0.46f), u * 0.21f, u * 0.19f)
            }
            drawPath(
                arm,
                Brush.linearGradient(
                    listOf(c.copy(alpha = 0f), lerp(c, light, 0.5f).copy(alpha = alpha), light.copy(alpha = alpha)),
                    at(side * 0.86f, 0.16f), if (loaded) at(side * 0.80f, -0.70f) else at(side * 0.45f, 0.45f),
                ),
            )
        }
    }

    // Little effects around the head
    val mark = light.copy(alpha = alpha)
    // The sparkle bit: two four-point stars, out of phase, so it twinkles rather than blinks.
    if (bit == MascotBit.SPARKLE) {
        for (i in 0..1) {
            val grow = sin(((t * 1.7f) + i * 0.5f) % 1f * PI.toFloat()).coerceAtLeast(0f)
            val s = u * 0.17f * grow
            if (s > u * 0.01f) {
                val c0 = at(if (i == 0) -0.88f else 0.94f, if (i == 0) -0.82f else -0.54f)
                drawPath(Path().apply {
                    moveTo(c0.x, c0.y - s)
                    quadraticTo(c0.x + s * 0.16f, c0.y - s * 0.16f, c0.x + s, c0.y)
                    quadraticTo(c0.x + s * 0.16f, c0.y + s * 0.16f, c0.x, c0.y + s)
                    quadraticTo(c0.x - s * 0.16f, c0.y + s * 0.16f, c0.x - s, c0.y)
                    quadraticTo(c0.x - s * 0.16f, c0.y - s * 0.16f, c0.x, c0.y - s)
                    close()
                }, mark.copy(alpha = alpha * grow))
            }
        }
    }
    if (happy || mood == MascotMood.STARTLED) {
        val pulse = 1f + sin(t * 9f) * 0.08f
        for (s in listOf(-1f, 1f)) {
            drawLine(mark, at(s * 0.95f * pulse, -0.72f * pulse), at(s * 1.15f * pulse, -0.92f * pulse), u * 0.08f, StrokeCap.Round)
            drawLine(mark, at(s * 1.08f * pulse, -0.46f * pulse), at(s * 1.32f * pulse, -0.54f * pulse), u * 0.08f, StrokeCap.Round)
        }
    }
    if (weight >= 0.6f) {
        for (i in 0..1) {
            val p = (state.sweatProgress + i * 0.5f) % 1f
            nub(at(1.2f + p * 0.3f + i * 0.08f, -0.6f + p * 0.5f), u * 0.11f * (1f - p), u * 0.18f * (1f - p), -40f)
        }
    }
    if (mood == MascotMood.SLEEPY) {
        for (i in 0..1) {
            val p = (t * 0.35f + i * 0.5f) % 1f
            val o = at(0.8f + p * 0.5f, -0.8f - p * 0.7f)
            val z = u * (0.07f + p * 0.08f)
            drawPath(Path().apply {
                moveTo(o.x - z, o.y - z); lineTo(o.x + z, o.y - z); lineTo(o.x - z, o.y + z); lineTo(o.x + z, o.y + z)
            }, mark.copy(alpha = alpha * (1f - p)), style = Stroke(u * 0.04f, cap = StrokeCap.Round))
        }
    }
    if (petted) {
        // Floating heart
        val rise = (t * 0.8f) % 1f
        val h = at(-0.95f, -0.75f - rise * 0.35f)
        val s = u * 0.18f
        drawPath(Path().apply {
            moveTo(h.x, h.y + s)
            cubicTo(h.x - s * 2f, h.y - s * 0.3f, h.x - s * 0.7f, h.y - s * 1.5f, h.x, h.y - s * 0.4f)
            cubicTo(h.x + s * 0.7f, h.y - s * 1.5f, h.x + s * 2f, h.y - s * 0.3f, h.x, h.y + s)
        }, mark.copy(alpha = alpha * (1f - rise * 0.7f)))
        // Stroking hand: an arm from the upper right with a thumb
        val rub = sin(t * 9f) * 0.12f
        val skin = Color(0xFFFFC3A0)
        val tip = at(0.05f + rub, -0.95f)
        val wrist = at(1.55f + rub, -1.35f)
        val hand = limb(wrist, tip, at(0.85f + rub, -1.38f), u * 0.24f, u * 0.14f) +
            limb(at(0.55f + rub, -1.14f), at(0.24f + rub, -0.82f), at(0.46f + rub, -0.90f), u * 0.14f, u * 0.10f)
        drawPath(hand, Brush.linearGradient(listOf(skin.copy(alpha = alpha), skin.copy(alpha = alpha * 0.9f), Color.Transparent), tip, wrist))
    }
}

private operator fun Path.plus(other: Path) = Path().also { it.op(this, other, PathOperation.Union) }

/**
 * A curved, tapered limb: wide where it grows out of the body (so the joint flares smoothly), round at the tip.
 */
internal fun limb(root: Offset, tip: Offset, bend: Offset, rootR: Float, tipR: Float): Path {
    val n = 16
    val spine = Array(n + 1) { i ->
        val s = i / n.toFloat()
        root * ((1 - s) * (1 - s)) + bend * (2 * s * (1 - s)) + tip * (s * s)
    }
    val normal = Array(n + 1) { i ->
        val d = spine[minOf(n, i + 1)] - spine[maxOf(0, i - 1)]
        val len = maxOf(0.001f, d.getDistance())
        Offset(-d.y / len, d.x / len)
    }
    fun radius(i: Int) = tipR + (rootR - tipR) * (1f - i / n.toFloat()).pow(2)
    val path = Path()
    val start = spine[0] + normal[0] * radius(0)
    path.moveTo(start.x, start.y)
    for (i in 1..n) (spine[i] + normal[i] * radius(i)).let { path.lineTo(it.x, it.y) }
    // round tip
    val end = normal[n]
    val ahead = Offset(end.y, -end.x)
    for (k in 1..12) {
        val a = k / 12f * PI.toFloat()
        (spine[n] + (end * cos(a) + ahead * sin(a)) * tipR).let { path.lineTo(it.x, it.y) }
    }
    for (i in n - 1 downTo 0) (spine[i] - normal[i] * radius(i)).let { path.lineTo(it.x, it.y) }
    path.close()
    return path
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

    val cardFill = Color(0xFFFFD3BF)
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
                        Color(0xFF8A4A3A).copy(alpha = cardAlpha * 0.4f),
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
                    Color(0xFF8A4A3A).copy(alpha = cardAlpha * 0.42f),
                    Offset(lineStart, cardCenter.y - hPx * 0.14f),
                    Offset(lineEnd, cardCenter.y - hPx * 0.14f),
                    1.4f.dp.toPx(),
                    StrokeCap.Round,
                )
                drawLine(
                    Color(0xFF8A4A3A).copy(alpha = cardAlpha * 0.22f),
                    Offset(lineStart, cardCenter.y + hPx * 0.18f),
                    Offset(lineStart + (lineEnd - lineStart) * 0.6f, cardCenter.y + hPx * 0.18f),
                    1.4f.dp.toPx(),
                    StrokeCap.Round,
                )
            }
        }
    }
}
