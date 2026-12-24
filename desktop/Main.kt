import com.ember.app.Lan
import com.ember.app.LanPeer
import java.awt.*
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.*
import java.awt.event.*
import java.awt.geom.*
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.swing.*
import kotlin.math.*

// The phone's dark palette. The orb colour is rolled per launch, the same way the phone rolls it per boot.
val PAPER = Color(0x07080A); val INK = Color(0xE8EAEE)
val ORB: Color = Color.getHSBColor(Math.random().toFloat(), .60f, .96f)

fun Color.a(alpha: Double) = Color(red, green, blue, (alpha.coerceIn(0.0, 1.0) * 255).toInt())
fun mix(a: Color, b: Color, f: Double) = Color(
    (a.red + (b.red - a.red) * f).toInt(), (a.green + (b.green - a.green) * f).toInt(),
    (a.blue + (b.blue - a.blue) * f).toInt())

private val serif: Font by lazy {
    runCatching { Font.createFont(Font.TRUETYPE_FONT, Stage::class.java.getResourceAsStream("/serif.ttf")!!) }
        .getOrElse { Font(Font.SERIF, Font.ITALIC, 1) }
}

private fun glow(g: Graphics2D, x: Double, y: Double, r: Double, c: Color) {
    g.paint = RadialGradientPaint(Point2D.Double(x, y), r.toFloat(), floatArrayOf(0f, 1f), arrayOf(c, c.a(0.0)))
    g.fill(Ellipse2D.Double(x - r, y - r, r * 2, r * 2))
}

/** The phone's body: same curves, tuft, flippers, feet and lit face. [mood]: 0 idle, 1 happy, -1 sad. */
fun mascot(g0: Graphics2D, c: Color, x: Double, y: Double, u: Double, t: Double, mood: Int) {
    val g = g0.create() as Graphics2D
    val warm = if (c.blue > c.red) Color(0xD8F6FF) else Color(0xFFD45A)
    val light = mix(c, warm, .35); val deep = mix(c, Color(0x3A0818), .28); val lit = mix(c, warm, .85)
    val hop = if (mood == 1) abs(sin(t * 7)) else if (t % 4 < .7) abs(sin(t % 4 / .35 * PI)) else 0.0
    val squash = sin(t * 2.2) * .03 + if (mood < 0) .1 else 0.0
    val rx = u * (1 + squash * .5); val ry = u * (1 - squash * .5)
    val cy = y + u * .82 - ry * .82 - hop * u * .16
    glow(g, x, cy, u * 2.3, c.a(.32))
    fun shape(vararg p: Double) = Path2D.Double(Path2D.WIND_NON_ZERO).apply {
        moveTo(x + p[0] * rx, cy + p[1] * ry)
        var i = 2
        while (i < p.size) {
            curveTo(x + p[i] * rx, cy + p[i + 1] * ry, x + p[i + 2] * rx, cy + p[i + 3] * ry,
                x + p[i + 4] * rx, cy + p[i + 5] * ry)
            i += 6
        }
        closePath()
    }
    val body = Area(shape(0.0, -.70, .58, -.70, 1.0, -.28, 1.0, .18, 1.0, .56, .66, .70, 0.0, .70,
        -.66, .70, -1.0, .56, -1.0, .18, -1.0, -.28, -.58, -.70, 0.0, -.70))
    for (s in listOf(-1, 1)) {
        val swing = sin(t * (if (mood == 1) 12.0 else 2.4) + s) * (if (mood == 1) .16 else .035)
        val limbs = BasicStroke((u * .44).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        body.add(Area(limbs.createStrokedShape(
            QuadCurve2D.Double(x + s * .76 * rx, cy + .18 * ry, x + s * .98 * rx, cy + .25 * ry,
                x + s * .98 * rx, cy + (.38 - swing) * ry))))
        body.add(Area(limbs.createStrokedShape(
            Line2D.Double(x + s * .40 * rx, cy + .48 * ry, x + s * .43 * rx, cy + .68 * ry))))
    }
    val tuft = Area(shape(-.27, -.68, -.36, -.86, -.24, -1.04, -.06, -1.13, .07, -1.21, .24, -1.22, .23, -1.13,
        .22, -1.08, .17, -1.07, .20, -1.0, .25, -.88, .46, -.90, .62, -.76, .75, -.64, .77, -.48, .72, -.36,
        .45, -.55, .10, -.68, -.27, -.68))
    body.add(tuft)
    g.color = c.a(.18); g.stroke = BasicStroke((u * .12).toFloat()); g.draw(body)
    g.paint = RadialGradientPaint(Point2D.Double(x, cy - .3 * ry), (u * 1.25).toFloat(),
        floatArrayOf(0f, .45f, 1f), arrayOf(deep, mix(deep, c, .6), light))
    g.fill(body)
    g.color = lit
    val blink = if (t % 3.6 < .14) .12 else 1.0
    g.stroke = BasicStroke((u * .07).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
    for (s in listOf(-1, 1)) {
        val ex = x + s * u * .30; val ey = cy + u * .12
        if (mood == 1) g.draw(Arc2D.Double(ex - u * .1, ey - u * .06, u * .2, u * .18, 0.0, 180.0, Arc2D.OPEN))
        else g.fill(Ellipse2D.Double(ex - u * .08, ey - u * .12 * blink, u * .16, u * .24 * blink))
    }
    g.draw(Arc2D.Double(x - u * .12, cy + u * (if (mood < 0) .32 else .18), u * .24, u * .15,
        if (mood < 0) 0.0 else 180.0, 180.0, Arc2D.OPEN))
    g.dispose()
}

/** A laptop riding on the blob's head, so a pc reads as a pc at mascot size. */
fun laptop(g: Graphics2D, x: Double, y: Double, u: Double) {
    val w = u * 1.5; val h = u * 0.95
    val top = y - u * 1.95
    g.color = Color(0xC8CBD3)
    g.fill(RoundRectangle2D.Double(x - w / 2, top, w, h, u * 0.3, u * 0.3))
    g.color = Color(0x2A2F38)
    g.fill(RoundRectangle2D.Double(x - w / 2 + u * 0.12, top + u * 0.12, w - u * 0.24, h - u * 0.24, u * 0.14, u * 0.14))
    g.color = Color(0xC8CBD3)
    g.fill(RoundRectangle2D.Double(x - w * 0.62, top + h, w * 1.24, u * 0.22, u * 0.2, u * 0.2))
}

private enum class Page { HOME, LINKING, MOVING, DONE }

class Stage : JPanel(), Lan.Watch {
    var peers = mapOf<String, LanPeer>()
    var send: (InetSocketAddress, List<File>) -> Unit = { _, _ -> }
    var cancel: () -> Unit = {}
    private var page = Page.HOME
    private var mode = 0                       // 1 send (orb high), -1 receive (orb low)
    private val files = mutableListOf<File>()
    private var orbY = 0.0
    private var t = 0.0
    private var note: String? = null
    private var noteUntil = 0.0
    private var sending = false
    private var name = ""
    private var done = 0L
    private var total = 1L
    private var count = 1
    private var speed = 0.0
    private var started = 0L
    private var seconds = 0.0
    private var hover: String? = null
    private var press: Point? = null
    private var dragFrom = 0.0
    private var question: String? = null
    private var answer: CompletableFuture<Boolean>? = null
    /** Clickable words drawn this frame. */
    private val links = mutableListOf<Pair<Rectangle2D, () -> Unit>>()

    private fun stop() = height * .17
    private fun rest() = mode * -stop()
    private fun orbR() = min(width, height) * .11
    fun say(m: String) { note = m; noteUntil = t + 2.6 }

    private fun spots() = peers.keys.sorted().mapIndexed { i, k ->
        k to Point2D.Double(width * (i + 1.0) / (peers.size + 1), 92.0)
    }
    private fun peerAt(p: Point) =
        if (mode != 1 || page != Page.HOME) null
        else spots().firstOrNull { it.second.distance(p.x.toDouble(), p.y.toDouble()) < 46 }?.first
    private fun onOrb(p: Point) = hypot(p.x - width / 2.0, p.y - height / 2.0 - orbY) < orbR() * 1.5

    /** Asked from the network thread; answered by a click on the page, never a system dialog. */
    fun ask(q: String): Boolean {
        val a = CompletableFuture<Boolean>()
        SwingUtilities.invokeLater { question = q; answer = a }
        return runCatching { a.get(60, TimeUnit.SECONDS) }.getOrDefault(false)
            .also { SwingUtilities.invokeLater { question = null } }
    }

    private fun add(more: List<File>) {
        if (page == Page.LINKING || page == Page.MOVING) return
        files += more.filter { it.isFile && it !in files }
        page = Page.HOME; mode = 1
    }

    private fun choose() {
        val c = FileDialog(SwingUtilities.getWindowAncestor(this) as? Frame, "send with ember", FileDialog.LOAD)
        c.isMultipleMode = true
        c.isVisible = true
        add(c.files?.toList().orEmpty())
    }

    private fun sendTo(peer: LanPeer) {
        files.removeAll { !it.isFile }
        if (files.isEmpty()) return say("Pick something to send first.")
        page = Page.LINKING; sending = true
        send(peer.at, files.toList())
    }

    private fun back() { page = Page.HOME }

    override fun moving(sending: Boolean, index: Int, count: Int, name: String, done: Long, total: Long) =
        SwingUtilities.invokeLater {
            val now = System.nanoTime()
            if (page != Page.MOVING) { page = Page.MOVING; started = now; speed = 0.0 }
            val secs = (now - started) / 1e9
            if (secs > .3) speed = done / secs
            this.sending = sending; this.name = name; this.done = done; this.total = total.coerceAtLeast(1)
        }

    override fun ended(sending: Boolean, ok: Boolean, why: String, count: Int, name: String, bytes: Long, files: List<File>) =
        SwingUtilities.invokeLater {
            if (page == Page.HOME) return@invokeLater      // cancelled
            seconds = if (page == Page.MOVING) (System.nanoTime() - started) / 1e9 else 0.0
            this.sending = sending; this.name = name; this.count = count; total = bytes
            if (ok) page = Page.DONE else { back(); say(why) }
        }

    /** Poses the page for --shot. */
    fun demo(what: String) {
        if (what == "send") { mode = 1; files += File("desktop/Main.kt"); orbY = rest() }
        if (what == "moving") { page = Page.MOVING; sending = true; name = "IMG_2041.jpg"; done = 42; total = 100 }
    }

    private fun act(code: Int) {
        if (page == Page.LINKING || page == Page.MOVING) return
        when (code) {
            KeyEvent.VK_UP -> { mode = if (mode == -1) 0 else 1; back() }
            KeyEvent.VK_DOWN -> { if (mode == 1) { mode = 0; files.clear() } else mode = -1; back() }
            KeyEvent.VK_ENTER -> if (mode == 1) choose()
        }
    }

    init {
        background = PAPER
        isFocusable = true
        Timer(16) {
            t += .016
            if (press == null) orbY += (rest() - orbY) * .14
            repaint()
        }.start()
        addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) = act(e.keyCode)
        })
        val mouse = object : MouseAdapter() {
            var dragged = false
            override fun mouseMoved(e: MouseEvent) {
                hover = peerAt(e.point)
                val hand = hover != null || onOrb(e.point) || links.any { it.first.contains(e.point) }
                cursor = Cursor.getPredefinedCursor(if (hand) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR)
            }
            override fun mousePressed(e: MouseEvent) {
                requestFocusInWindow()
                press = e.point; dragFrom = orbY; dragged = false
            }
            override fun mouseDragged(e: MouseEvent) {
                val p = press ?: return
                if (p.distance(e.point) > 6) dragged = true
                if (page == Page.HOME && onOrb(p) || dragged && page == Page.HOME && abs(e.y - p.y) > abs(e.x - p.x))
                    orbY = (dragFrom + e.y - p.y).coerceIn(-stop() * 1.8, stop() * 1.8)
            }
            override fun mouseReleased(e: MouseEvent) {
                val p = press ?: return
                press = null
                if (question != null || !dragged) return click(e.point)
                if (page != Page.HOME) return
                val row = row(p)
                if (row != null && p.x - e.x > 90) { files.removeAt(row); return }
                val moved = orbY - dragFrom
                if (moved < -stop() * .45) act(KeyEvent.VK_UP) else if (moved > stop() * .45) act(KeyEvent.VK_DOWN)
            }
        }
        addMouseListener(mouse); addMouseMotionListener(mouse)
        if (!GraphicsEnvironment.isHeadless()) dropTarget = DropTarget(this, object : DropTargetAdapter() {
            override fun dragOver(e: DropTargetDragEvent) { hover = peerAt(e.location) }
            override fun drop(e: DropTargetDropEvent) {
                e.acceptDrop(DnDConstants.ACTION_COPY)
                val to = peers[peerAt(e.location)]
                add((e.transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<File>())
                e.dropComplete(true)
                if (to != null) sendTo(to)
            }
        })
    }

    private fun listTop() = height / 2.0 - stop() + orbR() * 1.9
    private fun row(p: Point) = ((p.y - listTop() + 22) / 30).toInt()
        .takeIf { mode == 1 && p.y > listTop() - 22 && it in 0 until min(files.size, 5) }

    private fun click(p: Point) {
        val link = links.firstOrNull { it.first.contains(p) }
        if (link != null) return link.second()
        if (question != null || page != Page.HOME) return
        peers[peerAt(p)]?.let { return sendTo(it) }
        if (onOrb(p)) when (mode) {
            1 -> choose()
            -1 -> say("Waiting for a device that has a file.")
        }
    }

    /** [align]: 0 left of x, .5 centred, 1 ending at x. */
    private fun text(g: Graphics2D, s: String, x: Double, y: Double, size: Int, c: Color, align: Double = .5,
                     onClick: (() -> Unit)? = null) {
        g.font = serif.deriveFont(size.toFloat()); g.color = c
        val w = g.fontMetrics.stringWidth(s)
        val left = x - w * align
        g.drawString(s, left.toFloat(), y.toFloat())
        if (onClick != null) links += Rectangle2D.Double(left - 14, y - size - 10, w + 28.0, size + 22.0) to onClick
    }

    /** Drawn, because the serif has no such glyph. */
    private fun cross(g: Graphics2D, x: Double, y: Double) {
        g.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.color = INK.a(.6)
        g.draw(Line2D.Double(x - 7, y - 7, x + 7, y + 7)); g.draw(Line2D.Double(x - 7, y + 7, x + 7, y - 7))
        links += Rectangle2D.Double(x - 24, y - 24, 48.0, 48.0) to { cancel(); back() }
    }

    private fun size(b: Long) = if (b >= 1 shl 20) "%.1f MB".format(b / 1048576.0) else "${(b + 1023) / 1024} KB"

    override fun paintComponent(gr: Graphics) {
        super.paintComponent(gr)
        val g = gr.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        links.clear()
        val cx = width / 2.0; val cy = height / 2.0
        val dim = INK.a(.45)
        glow(g, cx, cy + orbY, width * 1.15, ORB.a(.06))

        if (question != null) {
            mascot(g, ORB, cx, cy - 90, orbR() * .8, t, 0)
            text(g, question!!, cx, cy + 30, 20, INK)
            text(g, "no", cx - 50, cy + 90, 17, dim) { answer?.complete(false); question = null }
            text(g, "accept", cx + 50, cy + 90, 17, ORB) { answer?.complete(true); question = null }
            g.dispose(); return
        }
        when (page) {
            Page.HOME -> home(g, cx, cy, dim)
            Page.LINKING -> {
                mascot(g, ORB, cx, cy, orbR() * .5, t, 0)
                text(g, "linking", cx, height - 110.0, 17, dim)
                cross(g, cx, height - 62.0)
            }
            Page.MOVING -> {
                // The orb becomes a bead on a line: the line is the batch.
                val f = (done.toDouble() / total).coerceIn(0.0, 1.0)
                val x0 = 40.0; val to = x0 + (width - 80) * f
                g.stroke = BasicStroke(1f); g.color = INK.a(.12); g.draw(Line2D.Double(x0, cy, width - x0, cy))
                g.stroke = BasicStroke(2f); g.color = ORB; g.draw(Line2D.Double(x0, cy, to, cy))
                glow(g, to, cy, 26.0, ORB.a(.5))
                g.color = ORB; g.fill(Ellipse2D.Double(to - 6, cy - 6, 12.0, 12.0))
                text(g, "${(f * 100).toInt()}%", cx, cy - 70, 56, INK)
                text(g, (if (sending) "sending " else "receiving ") + name.take(34), cx, cy + 56, 15, dim)
                val left = if (speed > 0) "  ·  ${((total - done) / speed).toInt() + 1}s left" else ""
                text(g, size(speed.toLong()) + "/s" + left, cx, cy + 82, 14, dim)
                cross(g, cx, height - 62.0)
            }
            Page.DONE -> {
                mascot(g, ORB, cx, cy - 90, orbR() * .8, t, 1)
                text(g, if (sending) "sent" else "received", cx, cy + 30, 34, INK)
                text(g, name.take(40), cx, cy + 62, 15, dim)
                val avg = if (seconds > 0) "  ·  ${size((total / seconds).toLong())}/s" else ""
                text(g, size(total) + avg, cx, cy + 86, 14, dim)
                if (!sending) text(g, "open folder", cx, cy + 134, 17, ORB) {
                    runCatching { Desktop.getDesktop().open(File(System.getProperty("user.home"), "Downloads/Ember")) }
                }
                text(g, if (sending) "send to another" else "done", cx, cy + 172, 17, INK.a(.6)) { back() }
            }
        }
        g.dispose()
    }

    private fun home(g: Graphics2D, cx: Double, cy: Double, dim: Color) {
        val happy = hover != null || mode == 1 && files.isNotEmpty() && t % 5 < 1
        mascot(g, ORB, cx, cy + orbY, orbR() * (if (mode == 0) 1.0 else .9), t, if (happy) 1 else 0)
        if (mode != 0) text(g, if (mode == 1) "send" else "receive",
            if (mode == 1) 28.0 else width - 28.0, if (mode == 1) 40.0 else 184.0, 17, dim,
            if (mode == 1) 0.0 else 1.0)
        if (mode == 1) {
            spots().forEachIndexed { i, (key, p) ->
                val peer = peers[key] ?: return@forEachIndexed
                val u = if (key == hover) 24.0 else 20.0
                mascot(g, Color.getHSBColor((peer.name.hashCode() and 255) / 255f, .60f, .96f),
                    p.x, p.y, u, t + i + 1, if (key == hover) 1 else 0)
                if (peer.kind == "pc") laptop(g, p.x, p.y, u)
                text(g, peer.name.take(14), p.x, p.y + 48, 12, dim)
            }
            files.take(5).forEachIndexed { i, f ->
                val y = listTop() + i * 30
                text(g, f.name.take(30), cx - 150, y, 15, INK.a(.85), 0.0)
                text(g, size(f.length()), cx + 130, y, 13, dim, 1.0)
                text(g, "×", cx + 150, y, 16, dim) { files.remove(f) }
            }
            if (files.size > 5) text(g, "+${files.size - 5}", cx, listTop() + 150, 13, ORB)
        }
        val hint = note?.takeIf { t < noteUntil } ?: when (mode) {
            1 -> if (files.isEmpty()) "tap the glow to choose files"
                 else if (peers.isEmpty()) "looking. open Ember on the other device" else "tap a glow to send"
            -1 -> "waiting. the sender taps your glow"
            else -> "drag me up to send, down to receive"
        }
        text(g, hint, 28.0, height - 40.0, 15, dim, 0.0)
        text(g, if (peers.isEmpty()) "alone" else "${peers.size} nearby", width - 28.0, height - 18.0, 12,
            INK.a(.22), 1.0)
    }
}

fun main(args: Array<String>) {
    // An app-image has no console. Without this, a crash before the window is up looks like a process that
    // does nothing.
    val logFile = File(System.getProperty("user.home"), "Ember/ember.log")
    fun say(m: String) {
        runCatching { logFile.parentFile?.mkdirs(); logFile.appendText("${java.time.LocalTime.now().withNano(0)}  $m\n") }
    }
    Thread.setDefaultUncaughtExceptionHandler { _, e ->
        say("crash: " + e.stackTraceToString())
        runCatching {
            SwingUtilities.invokeLater {
                JOptionPane.showMessageDialog(
                    null, "${e.message}\n\nFull trace in ${logFile.path}", "Ember", JOptionPane.ERROR_MESSAGE
                )
            }
        }
    }
    say("start ${args.joinToString(" ").ifEmpty { "no args" }}")
    SwingUtilities.invokeLater {
        val stage = Stage()
        if (args.firstOrNull() == "--shot") {
            stage.setSize(440, 720)
            stage.peers = mapOf("Pixel (demo)" to LanPeer("Pixel", InetSocketAddress(1), "phone"))
            args.drop(2).forEach { stage.demo(it) }
            val img = java.awt.image.BufferedImage(440, 720, java.awt.image.BufferedImage.TYPE_INT_RGB)
            stage.paint(img.createGraphics())
            javax.imageio.ImageIO.write(img, "png", File(args[1]))
            kotlin.system.exitProcess(0)
        }
        val frame = JFrame("Ember")
        frame.add(stage); frame.setSize(440, 720); frame.setLocationRelativeTo(null)
        frame.defaultCloseOperation = JFrame.EXIT_ON_CLOSE
        frame.isVisible = true // window first: nothing the network does may keep it off the screen
        val lan = runCatching {
            Lan(
                name = System.getenv("COMPUTERNAME") ?: "PC",
                kind = "pc",
                home = File(System.getProperty("user.home"), "Ember"),
                dir = File(System.getProperty("user.home"), "Downloads/Ember"),
                peers = { p -> SwingUtilities.invokeLater { stage.peers = p } },
                ask = { q -> stage.ask(q) },
                log = { m -> say(m) },
            )
        }.onFailure {
            say("lan: " + it.stackTraceToString())
            stage.say("lan: ${it.message}")
        }.getOrNull() ?: return@invokeLater
        lan.watch = stage
        stage.cancel = lan::cancel
        stage.send = { to, files ->
            lan.send(to, files.map { f -> Lan.Item(f.name, f.length()) { f.inputStream() } })
        }
        runCatching { lan.start() }.onFailure {
            say("start: " + it.stackTraceToString())
            stage.say("lan: ${it.message}")
        }
    }
}
