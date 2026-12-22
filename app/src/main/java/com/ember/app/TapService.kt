package com.ember.app

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What the receiving phone is offering right now. Null means "not armed": a reader that touches us gets
 * "not found" and nothing happens. The view model arms this while the app is open and idle, and disarms it
 * the moment a touch is taken, so a second phone cannot cut in.
 */
object Armed {
    @Volatile var handshake: Handshake? = null

    /**
     * True while the page itself is offering [handshake]. The tile's listener shares this one slot, and opening
     * the app always asks that listener to stop, so its teardown must not take away a handshake the page is
     * already advertising.
     */
    @Volatile var byApp = false

    /** Non-null while offering a link to an iPhone. */
    val link = MutableStateFlow<String?>(null)

    /** Time (elapsedRealtime) of the last touch that was answered. The view model watches it; the courier uses it. */
    val touches = MutableStateFlow(0L)
}

/**
 * The receiving half of the tap. The sending phone runs NFC reader mode, SELECTs our AID, and we answer with
 * the one-time [Handshake]. NFC only ever carries those 39 bytes; the file goes over Nearby.
 */
class TapService : HostApduService() {

    private var tag: Ndef? = null
    private var tagUrl: String? = null

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        if (commandApdu == null) return Apdu.UNSUPPORTED
        if (!Apdu.isSelect(commandApdu)) {
            val url = Armed.link.value ?: return Apdu.NOT_FOUND
            // Rebuilt only when the link changes: a reader expects the same tag across a whole read sequence.
            val t = if (tag != null && tagUrl == url) tag!! else Ndef(url).also { tag = it; tagUrl = url }
            return t.process(commandApdu)
        }
        val h = Armed.handshake ?: return Apdu.NOT_FOUND
        // Stamp the touch *before* the reply leaves, so by the time the sender connects we already expect it.
        Armed.touches.value = SystemClock.elapsedRealtime()
        return Apdu.reply(h)
    }

    override fun onDeactivated(reason: Int) { tag = null }
}
