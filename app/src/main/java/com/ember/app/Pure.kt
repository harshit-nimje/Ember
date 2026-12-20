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

    /** The 23 bytes a tap returns: version, id, secret. */
    fun tapBytes(): ByteArray = byteArrayOf(VERSION) + id + secret

    companion object {
        const val VERSION: Byte = 1
        const val ID_LEN = 6
        const val SECRET_LEN = 16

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
        if (lastT < 0) { lastT = nowMs; lastB = bytes; return }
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

object Fmt {
    fun size(bytes: Long): String = when {
        bytes < 1_000_000L -> String.format(Locale.US, "%d KB", maxOf(1L, (bytes + 500) / 1000))
        bytes < 1_000_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
        else -> String.format(Locale.US, "%.2f GB", bytes / 1e9)
    }

    fun speed(bytesPerSec: Double): String = String.format(Locale.US, "%.1f", bytesPerSec / 1e6)

    fun seconds(s: Double): String =
        if (s < 10) String.format(Locale.US, "%.1f s", s) else String.format(Locale.US, "%.0f s", s)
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
