package com.ember.app

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/*
 * The wire format of the direct road, plain JVM like Pure.kt so it is tested without a phone (StreamTest).
 *
 * Over Nearby: the sender asks (Q), the receiver offers a private Wi-Fi Direct group (D) or says no (N).
 * Over the socket: the token, then for each file a slot, a meta, and exactly meta.size bytes. The receiver
 * answers each file with any number of WAIT bytes (still saving) and then SAVED or FAILED.
 */

/** Which road to try. Kept pure so the choice is testable. */
object Road {
    /** Below this the time to set up a group costs more than it saves. */
    const val WORTH_BYTES = 20_000_000L

    /** A/B switch. False keeps the first attempt on the ordinary Nearby connection path. */
    const val DISRUPTIVE_FIRST = false

    fun disruptive(attempt: Int): Boolean = DISRUPTIVE_FIRST && attempt <= 1

    fun direct(wide: Boolean, sdk: Int, bytes: Long, failedBefore: Boolean): Boolean =
        !wide && sdk >= 29 && bytes >= WORTH_BYTES && !failedBefore
}

class Offer(val network: String, val pass: String, val port: Int, val token: String) {
    fun encode(): ByteArray = "$TYPE$network\n$pass\n$port\n$token".toByteArray(Charsets.UTF_8)

    companion object {
        const val ASK = 'Q'
        /** [ASK] from a phone with no 5 GHz radio: it can't join a 5 GHz group. */
        const val ASK_24 = 'q'
        const val TYPE = 'D'
        const val NO = 'N'

        fun decode(b: ByteArray): Offer? {
            if (b.size < 2 || b[0] != TYPE.code.toByte()) return null
            val p = String(b, 1, b.size - 1, Charsets.UTF_8).split('\n')
            if (p.size != 4) return null
            val port = p[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            // What Android accepts for a group: the DIRECT-xy prefix and a WPA passphrase length.
            if (!p[0].startsWith("DIRECT-") || p[0].length > 32 || p[1].length !in 8..63) return null
            return Offer(p[0], p[1], port, p[3])
        }
    }
}

object Frames {
    const val SAVED = 1
    const val FAILED = 0
    const val WAIT = 2
    private const val CHUNK = 64 * 1024

    fun writeFile(out: OutputStream, slot: Slot, meta: Meta, from: InputStream, moved: (Long) -> Unit) {
        val d = DataOutputStream(out)
        for (part in listOf(slot.encode(), meta.encode())) { d.writeShort(part.size); d.write(part) }
        val buf = ByteArray(CHUNK)
        var left = meta.size
        while (left > 0) {
            val n = from.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw IOException("file ended early")
            d.write(buf, 0, n)
            left -= n
            moved(meta.size - left)
        }
        d.flush()
    }

    fun readHead(from: InputStream, max: Long): Pair<Slot, Meta> {
        val d = DataInputStream(from)
        fun part() = ByteArray(d.readUnsignedShort()).also { d.readFully(it) }
        val slot = Slot.decode(part()) ?: throw IOException("bad slot")
        val meta = Meta.decode(part()) ?: throw IOException("bad meta")
        if (meta.size > max) throw IOException("too big")
        return slot to meta
    }

    fun readBody(from: InputStream, size: Long, to: OutputStream, moved: (Long) -> Unit) {
        val buf = ByteArray(CHUNK)
        var left = size
        while (left > 0) {
            val n = from.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw IOException("link ended early")
            to.write(buf, 0, n)
            left -= n
            moved(size - left)
        }
    }
}
