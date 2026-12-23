package com.ember.app

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Everything in this file is plain JVM: no Android imports. That is deliberate, so the parts that decide who
 * may send you a file are covered by unit tests that run anywhere (PureTest).
 */

/**
 * Which side of the tap this phone is on. Nothing is chosen for you: the app opens neutral, and you move the orb
 * up to send or pull it down to receive. The orb's height *is* the mode, so there is nothing to read and believe.
 */
enum class Mode { NEUTRAL, RECEIVE, SEND }

fun bytesOf(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

// =====================================================================================================
// The tap
// =====================================================================================================

/**
 * What one touch hands over. The receiving phone invents a fresh [Handshake] every time it arms.
 *
 * - [id] is public. It is the Nearby endpoint name, so the sender can find *that* phone among the radios in the
 *   room without any device list.
 * - [secret] never goes over the air. It only travels through the NFC tap, a few centimetres, and is then used
 *   to prove both sides touched (see [Wire]). Anyone can see [id]; only whoever touched knows [secret].
 */
class Handshake(val id: ByteArray, val secret: ByteArray) {
    val name: String get() = id.hex()

    /** The 39 bytes a tap returns: version, id, secret. */
    fun tapBytes(): ByteArray = byteArrayOf(VERSION) + id + secret

    companion object {
        const val VERSION: Byte = 1
        const val ID_LEN = 6
        const val SECRET_LEN = 32

        /**
         * The same public id with a new secret. The id is what another phone discovers and what the ring keys
         * on, so a fresh one per arming makes one phone look like two. Only the secret, which never leaves the
         * tap, has to be new.
         */
        fun withId(id: ByteArray, rng: SecureRandom = SecureRandom()) = Handshake(
            id.copyOf(ID_LEN),
            ByteArray(SECRET_LEN).also { rng.nextBytes(it) },
        )

        fun fresh(rng: SecureRandom = SecureRandom()) = Handshake(
            ByteArray(ID_LEN).also { rng.nextBytes(it) },
            ByteArray(SECRET_LEN).also { rng.nextBytes(it) },
        )


        fun parse(tap: ByteArray): Handshake? {
            if (tap.size != 1 + ID_LEN + SECRET_LEN || tap[0] != VERSION) return null
            return Handshake(tap.copyOfRange(1, 1 + ID_LEN), tap.copyOfRange(1 + ID_LEN, tap.size))
        }
    }
}

/** The ISO-DEP framing of a tap: the sender SELECTs our AID, the receiver answers with its [Handshake]. */
object Apdu {
    /** 0xF0 then "EMBERTP". Keep in step with res/xml/apdu_service.xml. */
    val AID = bytesOf(0xF0, 0x45, 0x4D, 0x42, 0x45, 0x52, 0x54, 0x50)
    val OK = bytesOf(0x90, 0x00)
    val NOT_FOUND = bytesOf(0x6A, 0x82)
    val UNSUPPORTED = bytesOf(0x6D, 0x00)

    fun select(): ByteArray = bytesOf(0x00, 0xA4, 0x04, 0x00, AID.size) + AID + bytesOf(0x00)

    fun isSelect(cmd: ByteArray): Boolean {
        if (cmd.size < 5 + AID.size) return false
        if (cmd[0] != 0x00.toByte() || cmd[1] != 0xA4.toByte() || cmd[2] != 0x04.toByte()) return false
        if ((cmd[4].toInt() and 0xFF) != AID.size) return false
        return AID.indices.all { cmd[5 + it] == AID[it] }
    }

    /** What the receiving phone answers: its handshake, or "not found" when it isn't armed. */
    fun reply(h: Handshake?): ByteArray = if (h == null) NOT_FOUND else h.tapBytes() + OK

    /** The sending phone's reading of that answer. Null for anything that isn't a clean handshake. */
    fun read(reply: ByteArray?): Handshake? {
        if (reply == null || reply.size < 2) return null
        val n = reply.size
        if (reply[n - 2] != OK[0] || reply[n - 1] != OK[1]) return null
        return Handshake.parse(reply.copyOfRange(0, n - 2))
    }
}

// =====================================================================================================
// The channel
// =====================================================================================================

/**
 * What the two phones say to each other once Nearby has an encrypted link. The first byte is the message type.
 *
 * Nearby already encrypts the link, but it cannot know *which* phone you meant. These proofs can: each side
 * shows an HMAC keyed by the tap's secret over the link's own authentication token. A stranger who merely sees
 * the public id on the air cannot produce one, and a proof cannot be replayed on a different link. It is also
 * mutual, so the sender never starts sending to a phone that did not take part in the tap.
 */
object Wire {
    const val SENDER = 'S'
    const val RECEIVER = 'R'
    const val SLOT = 'B'
    const val META = 'M'
    const val ACK = 'K'
    const val GOT = 'G'
    /** No tap behind this link: the sender picked this phone off its ring instead. */
    const val OPEN = 'O'
    const val CANCEL = 'X'

    private fun mac(secret: ByteArray, auth: ByteArray, who: Char): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(secret, "HmacSHA256"))
        m.update("ember/1/".toByteArray(Charsets.UTF_8))
        m.update(who.code.toByte())
        return m.doFinal(auth)
    }

    fun proof(who: Char, secret: ByteArray, auth: ByteArray): ByteArray =
        byteArrayOf(who.code.toByte()) + mac(secret, auth, who)

    fun checks(msg: ByteArray, who: Char, secret: ByteArray, auth: ByteArray): Boolean =
        msg.size > 1 && msg[0] == who.code.toByte() &&
            MessageDigest.isEqual(msg.copyOfRange(1, msg.size), mac(secret, auth, who))
}

/**
 * Where a file sits in the batch: which one, how many, and how many bytes the whole batch is. Sent immediately
 * before the [Meta] it belongs to, so the receiving page can show "2 of 5" and a bar against the real total from
 * the first byte rather than growing as each file is announced.
 */
class Slot(val index: Int, val count: Int, val bytes: Long) {
    fun encode(): ByteArray = "${Wire.SLOT}$index/$count/$bytes".toByteArray(Charsets.UTF_8)

    companion object {
        fun decode(b: ByteArray): Slot? {
            if (b.size < 2 || b[0] != Wire.SLOT.code.toByte()) return null
            val parts = String(b, 1, b.size - 1, Charsets.UTF_8).split('/')
            if (parts.size != 3) return null
            val index = parts[0].toIntOrNull() ?: return null
            val count = parts[1].toIntOrNull() ?: return null
            val bytes = parts[2].toLongOrNull() ?: return null
            if (count < 1 || index < 0 || index >= count) return null
            return Slot(index, count, bytes.coerceAtLeast(0L))
        }
    }
}

/**
 * R -> S: "file [index] is whole on this phone". The sender's own SUCCESS only means the bytes left it, so it
 * waits for this before sending the next file, or calling the batch done and dropping the link.
 */
object Ack {
    fun encode(index: Int): ByteArray = "${Wire.ACK}$index".toByteArray(Charsets.UTF_8)

    fun decode(b: ByteArray): Int? =
        if (b.size < 2 || b[0] != Wire.ACK.code.toByte()) null
        else String(b, 1, b.size - 1, Charsets.UTF_8).toIntOrNull()
}

/** R -> S: bytes of the current file that have landed. Both pages draw this one number, so they agree. */
object Got {
    fun encode(bytes: Long, at: Long = 0L): ByteArray = "${Wire.GOT}$bytes@$at".toByteArray(Charsets.UTF_8)

    fun decode(b: ByteArray): Long? =
        if (b.size < 2 || b[0] != Wire.GOT.code.toByte()) null
        else String(b, 1, b.size - 1, Charsets.UTF_8).substringBefore('@').toLongOrNull()

    /** The receiver's clock for this count, so both phones work out the same speed. */
    fun at(b: ByteArray): Long = String(b, Charsets.UTF_8).substringAfter('@', "").toLongOrNull() ?: -1L
}

/** The file's name, size and type, sent once the proofs have passed. */
class Meta(val name: String, val size: Long, val mime: String) {
    fun encode(): ByteArray =
        "${Wire.META}$size\n$mime\n${name.replace('\n', ' ').replace('\r', ' ')}".toByteArray(Charsets.UTF_8)

    companion object {
        fun decode(b: ByteArray): Meta? {
            if (b.size < 2 || b[0] != Wire.META.code.toByte()) return null
            val parts = String(b, 1, b.size - 1, Charsets.UTF_8).split('\n', limit = 3)
            if (parts.size < 3) return null
            val size = parts[0].toLongOrNull() ?: return null
            // A name from the other phone is untrusted: keep only the last path segment.
            val cleaned = parts[2].substringAfterLast('/').substringAfterLast('\\').trim()
            val name = if (cleaned.isEmpty() || cleaned.all { it == '.' }) "file" else cleaned
            val mime = parts[1].ifBlank { "application/octet-stream" }
            return Meta(name, size.coerceAtLeast(0L), mime)
        }
    }
}

// =====================================================================================================
// How it looks and sounds while it moves
// =====================================================================================================

/** Smoothed bytes per second. Progress callbacks are bursty; the numbers on screen should not be. */
class SpeedMeter(private val alpha: Double = 0.25) {
    private var lastT = -1L
    private var lastB = 0L
    var bytesPerSec = 0.0
        private set

    fun reset() { lastT = -1L; lastB = 0L; bytesPerSec = 0.0 }

    fun sample(nowMs: Long, bytes: Long) {
        // The first sample, or a count that went backwards (a new file restarting at zero): take a fresh
        // baseline instead of measuring a negative speed.
        if (lastT < 0 || bytes < lastB) { lastT = nowMs; lastB = bytes; return }
        val dt = nowMs - lastT
        if (dt < 150) return
        val inst = (bytes - lastB) * 1000.0 / dt
        bytesPerSec = if (bytesPerSec == 0.0) inst else bytesPerSec + alpha * (inst - bytesPerSec)
        lastT = nowMs
        lastB = bytes
    }
}

/** Speed is heat. 0 is cold, 1 is "blazing". The curve is a square root so a slow link still visibly warms. */
object Heat {
    const val FULL_MBPS = 20.0

    fun of(bytesPerSec: Double): Float =
        sqrt((bytesPerSec / 1e6 / FULL_MBPS).coerceIn(0.0, 1.0)).toFloat()

    /** Weight is temperature (Fraunces 250..720), quantised so a number warming up never builds 470 typefaces. */
    fun weight(heat: Float): Int = ((250 + heat.coerceIn(0f, 1f) * 470).roundToInt() / 20) * 20
}

object Progress {
    fun percent(done: Long, total: Long): Int =
        if (total <= 0) 0 else ((done * 100) / total).toInt().coerceIn(0, 100)

    /** 0..10: one step per tenth. */
    fun step(percent: Int): Int = (percent / 10).coerceIn(0, 10)
}

/**
 * What a phone advertises itself as: its public id, the colour it wants to be seen as, and the name its orb
 * goes by. The id is what the tap hands over and what a ring of orbs links by; the colour is only decoration,
 * but it is the one thing that makes two phones in the same room tell each other apart before anything is
 * connected. The name is what a ring of several orbs labels itself with.
 *
 * Format: `<12 hex id>~<6 hex RGB>~<name>`. A phone that sends no name (or an older build) still parses: the
 * name comes back empty and the ring draws nothing where a label would be.
 */
object Tag {
    private const val SEP = '~'
    private const val FALLBACK = 0xFF8E9CFF.toInt()

    fun encode(id: String, colour: Int, name: String = ""): String =
        id + SEP + (colour and 0xFFFFFF).toString(16).padStart(6, '0') + SEP + clean(name)

    fun id(name: String): String = name.substringBefore(SEP)

    fun colour(name: String): Int {
        val rgb = name.substringAfter(SEP, "").substringBefore(SEP).toIntOrNull(16) ?: return FALLBACK
        return 0xFF000000.toInt() or (rgb and 0xFFFFFF)
    }

    /** The name that rode along, or "" for a phone that does not send one. */
    fun name(tag: String): String = clean(tag.substringAfter(SEP).substringAfter(SEP, ""))

    /**
     * The separator is the wire format and Nearby caps how long an endpoint name may be, so both are handled
     * here rather than at every caller: a name is never able to break the parse it travels in.
     */
    private fun clean(v: String): String =
        v.replace(SEP, ' ').replace('\n', ' ').trim().take(MAX_NAME)

    /** Long enough for a phone's model name, short enough to leave the tag well inside Nearby's limit. */
    const val MAX_NAME = 24
}

/** Where a file sits inside a batch. Progress, speed and the bead are all measured across the whole batch. */
object Batch {
    /** Bytes of every file before [index]: where that file's own progress starts in the batch's total. */
    fun before(sizes: List<Long>, index: Int): Long = sizes.take(index.coerceIn(0, sizes.size)).sum()
}

/** Seconds left at the current speed. */
object Eta {
    /** Null while there is no honest answer: nothing measured yet, nothing left, or no size to measure against. */
    fun seconds(done: Long, total: Long, bytesPerSec: Double): Double? {
        if (total <= 0 || done >= total || bytesPerSec < 1.0) return null
        return (total - done) / bytesPerSec
    }
}

/**
 * What letting go of the orb means. The orb is the only control, so a stray touch must never be able to do
 * something that cannot be undone.
 */
object Orb {
    /** Where a released orb lands: past half the travel up is send, past half down is receive, else neither. */
    fun landing(y: Float, stop: Float): Mode = when {
        y < -stop * .5f -> Mode.SEND
        y > stop * .5f -> Mode.RECEIVE
        else -> Mode.NEUTRAL
    }

    /**
     * Whether letting go at [landing] changes anything. At rest every landing counts. While bytes move, only a
     * real pull to the *other* side cancels (sender pulls down, receiver pushes up). A brush, a wobble or a
     * drag that ends where it started must not throw away a transfer and the queue behind it.
     */
    fun counts(current: Mode, landing: Mode, busy: Boolean): Boolean =
        !busy || (landing != Mode.NEUTRAL && landing != current)
}

/**
 * Release tags look like "v0.6-b9": the numbers before the dash are the version, the rest is which build of it.
 * Comparing numbers rather than strings is what stops 0.10 from looking older than 0.9.
 */
object Version {
    fun parse(tag: String): List<Int> =
        tag.trim().removePrefix("v").substringBefore('-')
            .split('.').mapNotNull { it.toIntOrNull() }

    fun newer(candidate: String, current: String): Boolean {
        val a = parse(candidate)
        if (a.isEmpty()) return false
        val b = parse(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}

object Fmt {
    fun size(bytes: Long): String = when {
        bytes < 1_000_000L -> String.format(Locale.US, "%d KB", maxOf(1L, (bytes + 500) / 1000))
        bytes < 1_000_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
        else -> String.format(Locale.US, "%.2f GB", bytes / 1e9)
    }

    fun speed(bytesPerSec: Double): String = String.format(Locale.US, "%.1f", bytesPerSec / 1e6)

    fun seconds(s: Double): String =
        if (s < 10) String.format(Locale.US, "%.1f s", s) else String.format(Locale.US, "%.0f s", s)

    /** "12 s left" or "3 min left". Never "0 s left". */
    fun remaining(s: Double): String =
        if (s < 60) "${s.roundToInt().coerceAtLeast(1)} s left" else "${(s / 60).roundToInt()} min left"

    /** The small line under the percentage while bytes move: which file, how fast, how long. */
    fun status(index: Int, count: Int, bytesPerSec: Double, left: Double?): String {
        val parts = ArrayList<String>()
        if (count > 1) parts.add("${index + 1} of $count")
        if (bytesPerSec > 0) parts.add(speed(bytesPerSec) + " MB/s")
        if (left != null) parts.add(remaining(left))
        return if (parts.isEmpty()) "·" else parts.joinToString("  ·  ")
    }

    /** The line on the result page: how much, how long, and the speed it really averaged. */
    fun summary(bytes: Long, seconds: Double): String {
        val s = size(bytes) + "  ·  " + seconds(seconds)
        return if (seconds >= 0.5 && bytes > 0) s + "  ·  " + speed(bytes / seconds) + " MB/s" else s
    }
}

/**
 * The progress ruler's pitch. Eleven steps climb a two-octave pentatonic scale, so a transfer always sounds like
 * a tune and never like a mistake. The tick file is C5; SoundPool plays 0.5x to 2.0x, which is exactly C4 to C6.
 */
object Scale {
    private val SEMITONES = intArrayOf(0, 2, 4, 7, 9, 12, 14, 16, 19, 21, 24)

    fun rate(idx: Int): Float {
        val semis = SEMITONES[idx.coerceIn(0, SEMITONES.lastIndex)] - 12
        return 2.0.pow(semis / 12.0).toFloat()
    }
}

/** Who may send, and when a batch is over. */
object Consent {
    /** A tap counts as a yes for [window] ms. A [touch] of 0 means there was never one. */
    fun tapped(now: Long, touch: Long, window: Long): Boolean = touch > 0L && now - touch in 0L..window

    fun lastOfBatch(index: Int, count: Int): Boolean = index + 1 >= count
}

data class Friend(val name: String, val colour: Int)

object Roster {
    const val KEPT = 30

    /** An older build sends a bare name instead of a [Tag]. */
    fun nameOf(tag: String): String = if ('~' in tag) Tag.name(tag) else tag.trim().take(Tag.MAX_NAME)

    fun add(list: List<Friend>, tag: String): List<Friend> {
        val name = nameOf(tag)
        if (name.isBlank() || name == "ember") return list
        val at = list.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        // A bare name carries no colour: keep the one already known, or derive a steady one.
        val colour = when {
            '~' in tag -> Tag.colour(tag)
            at >= 0 -> list[at].colour
            else -> intArrayOf(0xFFF56262.toInt(), 0xFFF5B062.toInt(), 0xFF62C9F5.toInt(), 0xFFB062F5.toInt())[
                Math.floorMod(name.lowercase().hashCode(), 4)]
        }
        val f = Friend(name, colour)
        // Latest last, so the cap drops whoever was met longest ago.
        return (list.filterIndexed { i, _ -> i != at } + f).takeLast(KEPT)
    }

    fun encode(list: List<Friend>): String = list.joinToString("\n") { Tag.encode("", it.colour, it.name) }

    fun decode(text: String): List<Friend> =
        text.lines().filter { it.isNotBlank() }.map { Friend(Tag.name(it), Tag.colour(it)) }
}
