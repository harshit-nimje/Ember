package com.ember.app

import android.content.ComponentName
import android.content.Intent
import android.nfc.cardemulation.CardEmulation
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.ember.app.ui.EmberTheme
import com.ember.app.ui.Root
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val vm: TapViewModel by viewModels()
    @Volatile private var lastTag = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Feel.init(this)
        Settings.init(application)      // before the first frame: the look and the orb's name come from here
        if (savedInstanceState == null) {
            takeShare(intent)
            takeTile(intent)
        }
        setContent { EmberTheme { Root(vm) } }

        // NFC reader mode is on only while a batch is queued and this screen is in front. Leaving the screen
        // cancels the collector, and `finally` switches the reader off with it.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                try {
                    // Stays on through the link: switching it off with the phones still touching restarts NFC
                    // polling on this side, which can bounce the screen in the middle of connecting.
                    vm.phase.map {
                        (it is Phase.Send && it.files.isNotEmpty()) ||
                            (it is Phase.Linking && it.sending) || (it is Phase.Moving && it.sending)
                    }.distinctUntilChanged().collect { reading ->
                        if (reading) readerOn() else readerOff()
                    }
                } finally {
                    prefer(false)
                    readerOff()
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                try {
                    vm.phase.map {
                        it is Phase.Receive || (it is Phase.Linking && !it.sending) || (it is Phase.Moving && !it.sending)
                    }.distinctUntilChanged().collect { listenOnly(it) }
                } finally {
                    listenOnly(false)
                }
            }
        }

        // Waiting to be found, or moving bytes: a screen that sleeps here takes the phone out of the other's ring.
        lifecycleScope.launch {
            vm.phase.map {
                it is Phase.Linking || it is Phase.Moving || it is Phase.Receive ||
                    (it is Phase.Send && it.files.isNotEmpty())
            }.distinctUntilChanged().collect { busy ->
                if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeShare(intent)
        takeTile(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
        swallowStrayTags()
    }

    override fun onPause() {
        vm.onPause()
        try { NfcAdapter.getDefaultAdapter(this)?.disableForegroundDispatch(this) } catch (e: Exception) { }
        super.onPause()
    }

    /**
     * Without this, a phone that is not in reader mode (the receiver, or a sender with nothing queued) still
     * polls, sees the other phone as a tag, and Android pops "no supported apps for this NFC tag". Claiming
     * tags in the foreground sends them to us (and onNewIntent ignores them) instead of that dialog. Reader mode
     * on a sending phone still takes precedence, and card emulation on the receiver is unaffected.
     */
    private fun swallowStrayTags() {
        val nfc = NfcAdapter.getDefaultAdapter(this) ?: return
        val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or
            (if (android.os.Build.VERSION.SDK_INT >= 31) android.app.PendingIntent.FLAG_MUTABLE else 0)
        val pi = android.app.PendingIntent.getActivity(
            this, 0, Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags,
        )
        try { nfc.enableForegroundDispatch(this, pi, null, null) } catch (e: Exception) { }
    }

    /** "Share → Ember" from another app: one file, or several at once (Gallery and Files share many). */
    private fun takeShare(i: Intent?) {
        val intent = i ?: return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) { vm.add(uris); return }
        // A link or a note: no file to move, so it is written out as one and travels the same road.
        if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            if (!text.isNullOrBlank()) vm.addText(text)
        }
    }

    /**
     * The gear beside the Quick Settings tile. The platform owns the long-press itself, so this is the only hook
     * an app gets: it opens Ember already in send mode, where the orb is one tap from the picker.
     */
    private fun takeTile(i: Intent?) {
        if (i?.action != TILE_PREFERENCES) return
        vm.setMode(Mode.SEND)
    }

    // ---- the sending half of the tap -------------------------------------------------------------------

    private fun readerOn() {
        val nfc = NfcAdapter.getDefaultAdapter(this) ?: return
        nfc.enableReaderMode(
            this,
            NfcAdapter.ReaderCallback { tag -> onTag(tag) },
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS,
            null,
        )
    }

    /** Some phones route the NDEF AID elsewhere unless the foreground app claims it. */
    private fun prefer(on: Boolean) {
        val nfc = NfcAdapter.getDefaultAdapter(this) ?: return
        try {
            val card = CardEmulation.getInstance(nfc)
            if (on) card.setPreferredService(this, ComponentName(this, TapService::class.java))
            else card.unsetPreferredService(this)
        } catch (e: Exception) { }   // no HCE on this phone
    }

    private fun readerOff() {
        NfcAdapter.getDefaultAdapter(this)?.disableReaderMode(this)
    }

    /**
     * Runs on an NFC thread: ask the other phone for its handshake, then hand the answer to the main thread.
     * A phone-to-phone read is flaky for the first few hundred ms (field settling, tag briefly lost), so one
     * failed or garbled read must not be the answer: retry a few times inside the same touch before reporting.
     */
    private fun onTag(tag: Tag) {
        val iso = IsoDep.get(tag) ?: return
        // A wobbling field rediscovers the same phone over and over; one touch is one attempt.
        val now = SystemClock.elapsedRealtime()
        if (now - lastTag < TAG_COOLDOWN_MS) return
        lastTag = now
        var reply: ByteArray? = null
        for (attempt in 0 until 4) {
            reply = try {
                if (!iso.isConnected) iso.connect()
                iso.timeout = 3000
                iso.transceive(Apdu.select())
            } catch (e: Exception) {
                null
            }
            if (Apdu.read(reply) != null) break          // a clean handshake: done
            try { Thread.sleep(80) } catch (e: InterruptedException) { break }
        }
        try { iso.close() } catch (e: Exception) { }
        runOnUiThread { vm.tapped(reply) }
    }

    /** Android 15+: a receiving phone only listens, so two phones don't both poll and fight over the tap. */
    private fun listenOnly(on: Boolean) {
        if (Build.VERSION.SDK_INT < 35) return
        val nfc = NfcAdapter.getDefaultAdapter(this) ?: return
        runCatching {
            if (on) nfc.setDiscoveryTechnology(this, NfcAdapter.FLAG_READER_DISABLE, NfcAdapter.FLAG_LISTEN_KEEP)
            else nfc.resetDiscoveryTechnology(this)
        }
    }

    private companion object {
        const val TAG_COOLDOWN_MS = 3_000L
        /** The action the gear beside the Quick Settings tile arrives with. */
        const val TILE_PREFERENCES = "android.service.quicksettings.action.QS_TILE_PREFERENCES"
    }
}
