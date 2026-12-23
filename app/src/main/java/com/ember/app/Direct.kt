package com.ember.app

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Ember's own Wi-Fi Direct road, for when Nearby's link stays slow. No router and no internet: the receiver
 * makes a private group, the sender joins it with the name and passphrase it was handed over the proven
 * Nearby link, and the files go over one socket. Every callback arrives on the main thread.
 *
 * One object is one attempt. After [close] nothing more is reported.
 */
@SuppressLint("MissingPermission")
class Direct(context: Context) {

    private val ctx = context.applicationContext
    private val manager = ctx.getSystemService(WifiP2pManager::class.java)
    private val channel = manager?.initialize(ctx, Looper.getMainLooper(), null)
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var closed = false
    @Volatile private var server: ServerSocket? = null
    @Volatile private var socket: Socket? = null
    private var grouped = false
    private val verdicts = LinkedBlockingQueue<Boolean>()

    /** True once the socket is up: from then on the Nearby link no longer matters. */
    @Volatile var streaming = false
        private set

    private fun post(block: () -> Unit) { main.post { if (!closed) block() } }

    private fun random(chars: Int): String {
        val set = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        val r = SecureRandom()
        return String(CharArray(chars) { set[r.nextInt(set.length)] })
    }

    @RequiresApi(29)
    private fun config(network: String, pass: String, band: Int) =
        WifiP2pConfig.Builder().setNetworkName(network).setPassphrase(pass).setGroupOperatingBand(band).build()

    // ---- receiver ----------------------------------------------------------------------------------

    interface Sink {
        fun head(slot: Slot, meta: Meta)
        fun progress(index: Int, done: Long, total: Long, at: Long)
        fun file(file: File, meta: Meta, slot: Slot)
        fun broke()
    }

    /** Make a group and listen. [offer] gets null if this phone can't. */
    fun host(fiveGhz: Boolean, offer: (Offer?) -> Unit, sink: Sink) {
        val m = manager
        val c = channel
        if (m == null || c == null) { offer(null); return }
        // Left behind by a link that died at the wrong moment.
        ctx.cacheDir.listFiles()?.forEach {
            if (it.name.startsWith("direct") && System.currentTimeMillis() - it.lastModified() > 3_600_000L) it.delete()
        }
        fun listen(network: String, pass: String) {
            if (closed) return
            val s = try { ServerSocket(0) } catch (e: IOException) { offer(null); return }
            server = s
            val token = random(24)
            Thread({ serve(s, token, sink) }, "ember-direct-in").start()
            offer(Offer(network, pass, s.localPort, token))
        }

        fun action(ok: () -> Unit, no: () -> Unit) = object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                grouped = true
                if (closed) leave() else ok()
            }
            override fun onFailure(reason: Int) { if (!closed) no() }
        }

        /** Before Android 10 the system names the group, and says what it chose a moment later. */
        fun legacy(tries: Int) {
            m.requestGroupInfo(c) { g ->
                val name = g?.networkName
                val pass = g?.passphrase
                when {
                    closed -> Unit
                    name != null && pass != null -> listen(name, pass)
                    tries > 0 -> main.postDelayed({ legacy(tries - 1) }, 300L)
                    else -> offer(null)
                }
            }
        }

        fun create(bands: List<Int>) {
            if (closed) return
            try {
                if (Build.VERSION.SDK_INT < 29) {
                    m.createGroup(c, action({ legacy(10) }, { offer(null) }))
                    return
                }
                val band = bands.firstOrNull() ?: run { offer(null); return }
                val network = "DIRECT-em-" + random(6)
                val pass = random(16)
                m.createGroup(c, config(network, pass, band), action({ listen(network, pass) }, { create(bands.drop(1)) }))
            } catch (e: Exception) {
                offer(null)
            }
        }

        // 5 GHz is much faster, but only if the sender can hear it.
        val bands = if (Build.VERSION.SDK_INT < 29) emptyList()
        else listOf(
            if (fiveGhz) WifiP2pConfig.GROUP_OWNER_BAND_5GHZ else WifiP2pConfig.GROUP_OWNER_BAND_2GHZ,
            WifiP2pConfig.GROUP_OWNER_BAND_AUTO,
        )
        // A group left over from an earlier try makes every new one fail as busy.
        try {
            m.removeGroup(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = create(bands)
                override fun onFailure(reason: Int) = create(bands)
            })
        } catch (e: Exception) {
            offer(null)
        }
    }

    private fun serve(s: ServerSocket, token: String, sink: Sink) {
        try {
            s.soTimeout = ACCEPT_MS
            var link: Socket
            var input: java.io.InputStream
            while (true) {
                link = s.accept()
                socket = link
                link.soTimeout = IDLE_MS
                input = link.getInputStream().buffered()
                val said = ByteArray(token.length)
                val read = runCatching { java.io.DataInputStream(input).readFully(said) }.isSuccess
                if (read && String(said) == token) break
                link.close()
            }
            val output = link.getOutputStream()
            streaming = true
            while (!closed) {
                val (slot, meta) = Frames.readHead(input, Courier.MAX_FILE)
                post { sink.head(slot, meta) }
                val file = File.createTempFile("direct", null, ctx.cacheDir)
                var told = 0L
                try {
                    file.outputStream().use { to ->
                        Frames.readBody(input, meta.size, to) { done ->
                            val now = SystemClock.elapsedRealtime()
                            if (now - told >= REPORT_MS || done == meta.size) {
                                told = now
                                post { sink.progress(slot.index, done, meta.size, now) }
                            }
                        }
                    }
                } catch (e: IOException) {
                    file.delete()
                    throw e
                }
                post { sink.file(file, meta, slot) }
                var ok: Boolean? = null
                while (ok == null && !closed) {
                    ok = verdicts.poll(3, TimeUnit.SECONDS)
                    if (ok == null) { output.write(Frames.WAIT); output.flush() }
                }
                output.write(if (ok == true) Frames.SAVED else Frames.FAILED)
                output.flush()
                if (Consent.lastOfBatch(slot.index, slot.count)) break
            }
        } catch (e: Exception) {
            post { sink.broke() }
        }
    }

    /** The page has saved (or failed to save) the last file handed to it. */
    fun verdict(ok: Boolean) { verdicts.offer(ok) }

    // ---- sender ------------------------------------------------------------------------------------

    interface Source {
        fun started(index: Int)
        fun progress(index: Int, done: Long, total: Long, at: Long)
        fun delivered(index: Int)
        fun finished()
        /** [began] false means nothing was sent, so another road can still carry the whole batch. */
        fun broke(began: Boolean)
    }

    @RequiresApi(29)
    fun join(offer: Offer, files: List<Outgoing>, from: Int, source: Source) {
        val m = manager
        val c = channel
        if (m == null || c == null) { source.broke(false); return }
        val deadline = SystemClock.elapsedRealtime() + JOIN_MS

        fun wait() {
            if (closed) return
            m.requestConnectionInfo(c) { info ->
                val host = info?.groupOwnerAddress?.hostAddress
                when {
                    closed -> Unit
                    info != null && info.groupFormed && !info.isGroupOwner && host != null ->
                        Thread({ push(host, offer, files, from, source) }, "ember-direct-out").start()
                    SystemClock.elapsedRealtime() > deadline -> source.broke(false)
                    else -> main.postDelayed({ wait() }, 300L)
                }
            }
        }

        try {
            val cfg = config(offer.network, offer.pass, WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
            m.connect(c, cfg, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { grouped = true; if (closed) leave() else wait() }
                override fun onFailure(reason: Int) { if (!closed) source.broke(false) }
            })
        } catch (e: Exception) {
            source.broke(false)
        }
    }

    private fun push(host: String, offer: Offer, files: List<Outgoing>, from: Int, source: Source) {
        var began = false
        try {
            val link = connect(host, offer.port)
            link.soTimeout = IDLE_MS
            val out = link.getOutputStream()
            out.write(offer.token.toByteArray())
            out.flush()
            streaming = true
            val bytes = files.sumOf { it.meta.size }
            val reply = link.getInputStream()
            for (i in from until files.size) {
                val f = files[i]
                val input = ctx.contentResolver.openInputStream(f.uri) ?: throw IOException("unreadable")
                began = true
                post { source.started(i) }
                var told = 0L
                input.use {
                    Frames.writeFile(out, Slot(i, files.size, bytes), f.meta, it) { done ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - told >= REPORT_MS) {
                            told = now
                            post { source.progress(i, done, f.meta.size, now) }
                        }
                    }
                }
                var answer = reply.read()
                while (answer == Frames.WAIT) {
                    post { source.progress(i, f.meta.size, f.meta.size, -1L) }
                    answer = reply.read()
                }
                if (answer != Frames.SAVED) throw IOException("not saved")
                post { source.delivered(i) }
            }
            post { source.finished() }
        } catch (e: Exception) {
            post { source.broke(began) }
        }
    }

    private fun connect(host: String, port: Int): Socket {
        val until = SystemClock.elapsedRealtime() + CONNECT_MS
        while (true) {
            val link = Socket()
            socket = link
            try {
                link.connect(InetSocketAddress(host, port), CONNECT_MS)
                return link
            } catch (e: IOException) {
                link.close()
                if (closed || SystemClock.elapsedRealtime() > until) throw e
                Thread.sleep(300L)
            }
        }
    }

    // ---- ending ------------------------------------------------------------------------------------

    fun close() {
        if (closed) return
        closed = true
        verdicts.offer(false)
        runCatching { server?.close() }
        // A moment for the last answer to leave before the radio goes.
        main.postDelayed({
            runCatching { socket?.close() }
            if (grouped) leave() else runCatching { channel?.let { manager?.cancelConnect(it, null) } }
        }, 500L)
    }

    private fun leave() {
        grouped = false
        runCatching { channel?.let { c -> manager?.removeGroup(c, null) } }
        main.postDelayed({ runCatching { channel?.close() } }, 500L)
    }

    private companion object {
        const val ACCEPT_MS = 15_000
        const val CONNECT_MS = 5_000
        const val IDLE_MS = 20_000
        const val JOIN_MS = 10_000L
        const val REPORT_MS = 400L
    }
}
