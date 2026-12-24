package com.ember.app

import java.io.*
import java.net.*
import java.security.*
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** Someone on this network. [kind] is "pc" or "phone", so the other end draws the right body. */
class LanPeer(val name: String, val at: InetSocketAddress, val kind: String, val colour: Int = 0xFF8A4C)

/** Same-network road, shared by Android and desktop. Prototype: NOT encrypted. */
/** Shared by both ends of the no-router road. The PC's network is SSID [PREFIX]xxxx. Public: not a secret. */
object Offline {
    const val PREFIX = "Ember-"
    const val PASS = "ember-offline"
}

class Lan(
    private val name: String,
    private val kind: String,
    private val dir: File,
    private val peers: (Map<String, LanPeer>) -> Unit,
    private val ask: (String) -> Boolean,
    private val log: (String) -> Unit,
    private val progress: (Float) -> Unit = {},
    /** Where this device keeps its key and the keys it has accepted. */
    private val home: File = dir,
    /** This device's orb, 0xRRGGBB, so the other end draws the same one. */
    private val colour: Int = 0xFF8A4C,
    /** A transfer with this device just succeeded. */
    private val met: (String, Int) -> Unit = { _, _ -> },
) {
    /** One transfer's life, byte counts included, for a page that draws more than a fraction. */
    interface Watch {
        fun moving(sending: Boolean, index: Int, count: Int, name: String, done: Long, total: Long)
        fun ended(sending: Boolean, ok: Boolean, why: String, count: Int, name: String, bytes: Long, files: List<File>)
    }

    @Volatile var watch: Watch? = null
    @Volatile private var live: Socket? = null
    private var told = 0L

    /** At most ten updates a second: one per read floods the ui thread and slows the copy itself. */
    private fun tick(sending: Boolean, index: Int, count: Int, name: String, done: Long, total: Long) {
        val now = System.nanoTime()
        if (now - told < 100_000_000L && done < total) return
        told = now
        progress((done.toFloat() / total.coerceAtLeast(1L)).coerceIn(0f, 1f))
        watch?.moving(sending, index, count, name, done, total)
    }

    /** Made once, kept. The other end remembers the public half, so it only has to ask the first time. */
    private val keys: KeyPair by lazy {
        val f = File(home.apply { mkdirs() }, "lan.key")
        runCatching {
            DataInputStream(f.inputStream()).use { i ->
                val make = KeyFactory.getInstance("EC")
                val pub = make.generatePublic(X509EncodedKeySpec(i.blob()))
                KeyPair(pub, make.generatePrivate(PKCS8EncodedKeySpec(i.blob())))
            }
        }.getOrElse {
            KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair().also { k ->
                DataOutputStream(f.outputStream()).use { it.blob(k.public.encoded); it.blob(k.private.encoded) }
            }
        }
    }

    private fun DataInputStream.blob(): ByteArray {
        val n = readInt()
        require(n in 1..1024)
        return ByteArray(n).also { readFully(it) }
    }

    private fun DataOutputStream.blob(b: ByteArray) { writeInt(b.size); write(b) }

    fun cancel() { runCatching { live?.close() } }

    private val id = java.util.UUID.randomUUID().toString()
    private val server = ServerSocket(0)
    private val port = 53318
    private var udp: MulticastSocket? = null // opened in start(), so a busy port is a message and not a crash
    private val group = InetAddress.getByName("224.0.0.168")
    private val seen = ConcurrentHashMap<String, Pair<LanPeer, Long>>()
    @Volatile private var open = true

    /**
     * Every card that can carry an announcement: up, not loopback, multicast-capable, has an IPv4 address.
     * The default interface is not always the right one — Windows happily picks a virtual adapter, Android
     * picks mobile data when it is on — so we announce and listen on all of them instead of trusting it.
     */
    private fun cards(): List<NetworkInterface> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
    }.getOrDefault(emptyList()).filter { n ->
        runCatching {
            n.isUp && !n.isLoopback && n.supportsMulticast() &&
                n.inetAddresses.toList().any { it is Inet4Address && !it.isLoopbackAddress }
        }.getOrDefault(false)
    }

    private fun ipv4(n: NetworkInterface) =
        n.inetAddresses.toList().filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress ?: "?"

    fun start() {
        dir.mkdirs()
        // Anything the network throws here is reported, never thrown: this runs on a ui thread, and an
        // exception there looks like an app that died for no reason.
        val sock = runCatching {
            // Built out here on purpose: inside the socket's apply, `port` is DatagramSocket.getPort(),
            // which is -1 until connected, and that is what "port out of range:-1" was about.
            val at = InetSocketAddress(port)
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(at)
                broadcast = true
            }
        }.getOrElse {
            log("could not open port $port (${it.message})")
            return
        }
        udp = sock
        var cards = cards()
        log(if (cards.isEmpty()) "no network to talk on" else "on " + cards.joinToString { "${it.name} ${ipv4(it)}" })
        var joined = 0
        for (n in cards) if (runCatching { sock.joinGroup(InetSocketAddress(group, port), n) }.isSuccess) joined++
        if (cards.isNotEmpty() && joined == 0) log("could not join the group here")
        thread(isDaemon = true) {
            while (open) {
                val now = cards()
                for (n in now) if (cards.none { it.name == n.name }) runCatching { sock.joinGroup(InetSocketAddress(group, port), n) }
                cards = now
                val b = "EMBER4|$id|${server.localPort}|$kind|${colour and 0xFFFFFF}|$name".toByteArray()
                for (n in cards) runCatching {
                    sock.networkInterface = n
                    sock.send(DatagramPacket(b, b.size, group, port))
                    // The subnet's own broadcast too: routers often pass one of the two and drop the other.
                    for (a in n.interfaceAddresses) {
                        val to = a.broadcast ?: continue
                        sock.send(DatagramPacket(b, b.size, to, port))
                    }
                }
                seen.values.removeIf { System.currentTimeMillis() - it.second > 7000 }
                publish()
                Thread.sleep(2000)
            }
        }
        thread(isDaemon = true) {
            val buf = ByteArray(1024)
            while (open) runCatching {
                val p = DatagramPacket(buf, buf.size)
                sock.receive(p)
                val m = String(p.data, 0, p.length).split("|", limit = 6)
                if (m.size == 6 && m[0] == "EMBER4" && m[1] != id) {
                    val peer = LanPeer(m[5], InetSocketAddress(p.address, m[2].toInt()), m[3], m[4].toInt())
                    seen["${peer.name} (${p.address.hostAddress})"] = peer to System.currentTimeMillis()
                    publish()
                }
            }
        }
        thread(isDaemon = true) {
            while (open) runCatching { val s = server.accept(); thread { receive(s) } }
        }
    }

    private fun publish() = peers(seen.mapValues { it.value.first })

    fun close() { open = false; cancel(); udp?.close(); server.close() }

    private fun receive(s: Socket) = s.use {
        var started = false
        var count = 0
        var done = 0L
        val got = mutableListOf<File>()
        runCatching {
            s.soTimeout = 60_000
            val i = DataInputStream(s.getInputStream().buffered())
            val o = DataOutputStream(s.getOutputStream())
            val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
            o.write(nonce); o.flush()
            val from = i.readUTF()
            val theirs = i.readInt()
            count = i.readInt()
            require(count in 1..1000)
            val total = i.readLong()
            val pub = i.blob()
            val proof = i.blob()
            val genuine = Signature.getInstance("SHA256withECDSA").run {
                initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pub)))
                update(nonce)
                verify(proof)
            }
            require(genuine) { "bad key" }
            val mark = Base64.getEncoder().encodeToString(pub)
            val list = File(home.apply { mkdirs() }, "lan.trusted")
            val known = list.exists() && mark in list.readLines()
            val yes = live == null && (known || ask("$from wants to send $count file(s)"))
            if (yes && !known) list.appendText("$mark\n")
            if (yes) { live = s; started = true }
            o.writeBoolean(yes); o.writeUTF(name); o.writeInt(colour); o.flush()
            if (!yes) return@use
            progress(0f)
            repeat(count) { index ->
                // Never trust a remote file name as a path.
                val clean = i.readUTF().substringAfterLast('/').substringAfterLast('\\')
                    .replace(Regex("[<>:\"|?*\\x00-\\x1f]"), "_").trim('.', ' ').ifEmpty { "file" }
                var left = i.readLong()
                var out = File(dir, clean)
                var n = 1
                while (out.exists()) out = File(dir, "${n++}-$clean")
                val part = File.createTempFile("ember", ".part", dir)
                try {
                    part.outputStream().use { f ->
                        val buf = ByteArray(1 shl 18)
                        while (left > 0) {
                            val r = i.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                            if (r < 0) throw EOFException()
                            f.write(buf, 0, r); left -= r; done += r
                            tick(false, index, count, clean, done, total)
                        }
                    }
                    check(part.renameTo(out))
                } finally { part.delete() }
                got += out
                log("saved ${out.name}")
            }
            o.writeBoolean(true); o.flush()
            met(from, theirs)
            progress(-1f) // idle
            watch?.ended(false, true, "", count, got.last().name, done, got)
        }.onFailure {
            log("receive failed: ${it.message}"); progress(-1f)
            if (started) watch?.ended(false, false, "Receive failed.", count, "", done, got)
        }
        if (live === s) live = null
    }

    class Item(val name: String, val size: Long, val open: () -> InputStream)

    fun send(to: InetSocketAddress, items: List<Item>) = thread {
        val s = Socket()
        if (live != null) return@thread log("busy")
        live = s
        val total = items.sumOf { it.size }
        var done = 0L
        var ok = false
        var why = "Send failed. Same Wi-Fi?"
        runCatching {
            s.use {
                s.connect(to, 5000); s.soTimeout = 90_000
                val o = DataOutputStream(s.getOutputStream().buffered(1 shl 18))
                val i = DataInputStream(s.getInputStream())
                val nonce = ByteArray(16).also { i.readFully(it) }
                val proof = Signature.getInstance("SHA256withECDSA").run {
                    initSign(keys.private); update(nonce); sign()
                }
                o.writeUTF(name); o.writeInt(colour); o.writeInt(items.size); o.writeLong(total)
                o.blob(keys.public.encoded); o.blob(proof); o.flush()
                val yes = i.readBoolean()
                val peer = i.readUTF(); val theirs = i.readInt()
                if (!yes) { why = "Declined."; log("declined"); return@use }
                log("sending…")
                progress(0f)
                items.forEachIndexed { index, item ->
                    o.writeUTF(item.name); o.writeLong(item.size)
                    var sent = 0L
                    item.open().use { input ->
                        val buf = ByteArray(1 shl 18)
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            o.write(buf, 0, r); done += r; sent += r
                            tick(true, index, items.size, item.name, done, total)
                        }
                    }
                    // A size that moved would shift every byte after it.
                    check(sent == item.size) { "file changed" }
                }
                o.flush()
                ok = i.readBoolean()
                if (ok) met(peer, theirs)
                log(if (ok) "sent" else "failed")
            }
        }.onFailure { log("send failed: ${it.message}") }
        progress(-1f) // idle
        if (live === s) live = null
        watch?.ended(true, ok, why, items.size, items.firstOrNull()?.name.orEmpty(), done, emptyList())
    }
}
