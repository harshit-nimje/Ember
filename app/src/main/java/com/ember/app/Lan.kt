package com.ember.app

import java.io.*
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** Someone on this network. [kind] is "pc" or "phone", so the other end draws the right body. */
class LanPeer(val name: String, val at: InetSocketAddress, val kind: String)

/** Same-network road, shared by Android and desktop. Prototype: NOT encrypted. */
class Lan(
    private val name: String,
    private val kind: String,
    private val dir: File,
    private val peers: (Map<String, LanPeer>) -> Unit,
    private val ask: (String) -> Boolean,
    private val log: (String) -> Unit,
    private val progress: (Float) -> Unit = {},
) {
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
        val cards = cards()
        log(if (cards.isEmpty()) "no network to talk on" else "on " + cards.joinToString { "${it.name} ${ipv4(it)}" })
        var joined = 0
        for (n in cards) if (runCatching { sock.joinGroup(InetSocketAddress(group, port), n) }.isSuccess) joined++
        if (cards.isNotEmpty() && joined == 0) log("could not join the group here")
        thread(isDaemon = true) {
            while (open) {
                val b = "EMBER2|$id|${server.localPort}|$kind|$name".toByteArray()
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
                val m = String(p.data, 0, p.length).split("|", limit = 5)
                if (m.size == 5 && m[0] == "EMBER2" && m[1] != id) {
                    val peer = LanPeer(m[4], InetSocketAddress(p.address, m[2].toInt()), m[3])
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

    fun close() { open = false; udp?.close(); server.close() }

    private fun receive(s: Socket) = s.use {
        runCatching {
            s.soTimeout = 60_000
            val i = DataInputStream(s.getInputStream().buffered())
            val o = DataOutputStream(s.getOutputStream())
            val from = i.readUTF()
            val count = i.readInt()
            require(count in 1..1000)
            val yes = ask("$from wants to send $count file(s)")
            o.writeBoolean(yes); o.flush()
            if (!yes) return@use
            progress(0f)
            var done = 0L
            var total = 0L
            repeat(count) {
                // Never trust a remote file name as a path.
                val clean = i.readUTF().substringAfterLast('/').substringAfterLast('\\')
                    .replace(Regex("[<>:\"|?*\\x00-\\x1f]"), "_").trim('.', ' ').ifEmpty { "file" }
                var left = i.readLong()
                total += left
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
                            if (total > 0) progress((done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                    check(part.renameTo(out))
                } finally { part.delete() }
                log("saved ${out.name}")
            }
            o.writeBoolean(true); o.flush()
            progress(-1f) // idle
        }.onFailure { log("receive failed: ${it.message}"); progress(-1f) }
        Unit
    }

    class Item(val name: String, val size: Long, val open: () -> InputStream)

    fun send(to: InetSocketAddress, items: List<Item>) = thread {
        runCatching {
            Socket().use { s ->
                s.connect(to, 5000); s.soTimeout = 90_000
                val o = DataOutputStream(s.getOutputStream().buffered(1 shl 18))
                val i = DataInputStream(s.getInputStream())
                o.writeUTF(name); o.writeInt(items.size); o.flush()
                if (!i.readBoolean()) return@use log("declined")
                log("sending…")
                progress(0f)
                val total = items.sumOf { it.size }.coerceAtLeast(1L)
                var done = 0L
                for (item in items) {
                    o.writeUTF(item.name); o.writeLong(item.size)
                    item.open().use { input ->
                        val buf = ByteArray(1 shl 18)
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            o.write(buf, 0, r); done += r
                            progress((done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                    check(done >= 0) { "file changed" }
                }
                o.flush()
                log(if (i.readBoolean()) "sent" else "failed")
                progress(-1f) // idle
            }
        }.onFailure { log("send failed: ${it.message}"); progress(-1f) }
    }
}
