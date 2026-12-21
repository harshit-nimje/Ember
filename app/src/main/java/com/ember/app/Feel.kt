package com.ember.app

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * How the app feels: every sound and every touch response lives here, so a moment never has a haptic without
 * its sound (or the other way round) and the whole texture can be retuned in one file. Same idea, same sounds
 * as Still.
 *
 * - Sounds are short generated bells and bowls, played through a SoundPool on the *sonification* stream: no
 *   audio focus is taken, so your music keeps playing, and the ringer's silent mode silences the app too.
 * - Haptics go through View.performHapticFeedback, so the system's "touch feedback" setting still wins.
 */
object Feel {

    enum class Cue(val res: Int, val gain: Float) {
        TICK(R.raw.snd_tick, .50f),
        PLUCK(R.raw.snd_pluck, .60f),
        FOCUS(R.raw.snd_focus, .45f),
        RELEASE(R.raw.snd_release, .65f),
        ASIDE(R.raw.snd_aside, .50f),
        HOLD(R.raw.snd_hold, .50f),
        CONFIRM(R.raw.snd_confirm, .55f),
    }

    private var pool: SoundPool? = null
    private val ids = IntArray(Cue.values().size)

    fun init(context: Context) {
        if (pool != null) return
        val app = context.applicationContext
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val p = SoundPool.Builder().setMaxStreams(6).setAudioAttributes(attrs).build()
        Cue.values().forEach { ids[it.ordinal] = p.load(app, it.res, 1) }
        pool = p
    }

    private fun play(cue: Cue, rate: Float = 1f, vol: Float = 1f) {
        val v = (cue.gain * vol).coerceIn(0f, 1f)
        pool?.play(ids[cue.ordinal], v, v, 1, 0, rate.coerceIn(0.5f, 2f))
    }

    // ---- haptic vocabulary (newer constants where they exist, the closest old one otherwise) ------

    private fun buzz(v: View, kind: Int) { v.performHapticFeedback(kind) }

    private val light get() =
        if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.TEXT_HANDLE_MOVE else HapticFeedbackConstants.CLOCK_TICK
    private val confirm get() =
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
    private val end get() =
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.VIRTUAL_KEY

    // ---- the cues -----------------------------------------------------------------------------

    /** A finger landed on the glow, nothing more. */
    fun press(v: View) { play(Cue.TICK, 1.2f, .7f); buzz(v, light) }

    /** A file was chosen and is waiting for a touch. */
    fun queued(v: View) { play(Cue.HOLD); buzz(v, HapticFeedbackConstants.LONG_PRESS) }

    /** A queued file was set aside. */
    fun aside(v: View) { play(Cue.ASIDE); buzz(v, light) }

    /** The two phones touched: the moment this app exists for. */
    fun touched(v: View) { play(Cue.PLUCK); buzz(v, confirm) }

    /** The link is proven and bytes are about to move. */
    fun linked(v: View) { play(Cue.FOCUS); buzz(v, light) }

    /** Every tenth of a transfer climbs one step of the pentatonic scale, so progress sounds like a tune. */
    fun step(v: View, idx: Int) { play(Cue.TICK, Scale.rate(idx), .8f); buzz(v, HapticFeedbackConstants.CLOCK_TICK) }

    /** Delivered. */
    fun done(v: View) { play(Cue.RELEASE); buzz(v, end) }

    /** Something broke. Falling notes, not an alarm. */
    fun lost(v: View) { play(Cue.ASIDE); buzz(v, light) }

    /** A quiet "yes": nearby access allowed. */
    fun begin(v: View) { play(Cue.CONFIRM); buzz(v, confirm) }

    /** A row in the settings sheet stepped one notch: the dial's own click, softer than a press. */
    fun dial(v: View) { play(Cue.TICK, 1.6f, .55f); buzz(v, HapticFeedbackConstants.CLOCK_TICK) }

    /** A switch went on or off: up for on, down for off, so the two sound different without being told apart. */
    fun select(v: View, on: Boolean) {
        play(Cue.TICK, if (on) 1.5f else .9f, .8f)
        buzz(v, HapticFeedbackConstants.VIRTUAL_KEY)
    }
}
