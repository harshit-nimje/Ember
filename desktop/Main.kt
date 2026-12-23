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

val PAPER = Color(0x07080A); val INK = Color(0xE8EAEE); val EMBER = Color(0xFF8A4C)

/** java.awt.Color has no copy(); this is the same idea. */
fun Color.a(alpha: Float) = Color(red, green, blue, (alpha * 255).roundToInt())

/** Ember's body, same curves as the phone's. [mood]: 0 idle, 1 happy, -1 sad. */
fun mascot(g: Graphics2D, x: Double, y: Double, u: Double, t: Double, mood: Int) {
    val breath = sin(t * 2.2)
    val rx = u * (1 - 0.02 * breath); val ry = u * (1 + 0.035 * breath)
    g.paint = RadialGradientPaint(Point2D.Double(x, y), (u * 2.1).toFloat(), floatArrayOf(0f, 1f),
        arrayOf(Color(255, 138, 76, 80), Color(255, 138, 76, 0)))
    g.fill(Ellipse2D.Double(x - u * 2.1, y - u * 2.1, u * 4.2, u * 4.2))
    val body = Path2D.Double().apply {
        fun c(a: Double, b: Double, d: Double, e: Double, f: Double, h: Double) =
            curveTo(x + a * rx, y + b * ry, x + d * rx, y + e * ry, x + f * rx, y + h * ry)
        moveTo(x, y - 0.70 * ry)
        c(0.58, -0.70, 1.0, -0.28, 1.0, 0.18); c(1.0, 0.56, 0.66, 0.70, 0.0, 0.70)
        c(-0.66, 0.70, -1.0, 0.56, -1.0, 0.18); c(-1.0, -0.28, -0.58, -0.70, 0.0, -0.70)
        closePath()
    }
    g.color = Color(0xD9653A)
    for (s in listOf(-1, 1)) g.fill(Ellipse2D.Double(x + s * u * 0.45 - u * 0.24, y + ry * 0.58, u * 0.48, u * 0.3))
    g.paint = GradientPaint(x.toFloat(), (y - ry).toFloat(), Color(0xFFB066), x.toFloat(), (y + ry).toFloat(), Color(0xD9553A))
    g.fill(body)
    g.color = Color(0xFFF1D0)
    val blink = if (t % 4.0 < 0.14) 0.15 else 1.0
    g.stroke = BasicStroke((u * 0.07).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
    for (s in listOf(-1, 1)) {
        val ex = x + s * u * 0.33; val ey = y + u * 0.02
        if (mood == 1) g.draw(Arc2D.Double(ex - u * 0.13, ey - u * 0.08, u * 0.26, u * 0.24, 0.0, 180.0, Arc2D.OPEN))
        else g.fill(Ellipse2D.Double(ex - u * 0.1, ey - u * 0.16 * blink, u * 0.2, u * 0.32 * blink))
    }
    g.draw(Arc2D.Double(x - u * 0.13, y + u * (if (mood < 0) 0.3 else 0.18), u * 0.26, u * 0.18,
        if (mood < 0) 0.0 else 180.0, 180.0, Arc2D.OPEN))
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

class Stage : JPanel() {
    var peers = mapOf<String, LanPeer>()
    var status = "looking for friends…"
    var mood = 0
    var progress: Float? = null
    var send: (InetSocketAddress, List<File>) -> Unit = { _, _ -> }
    private var t = 0.0
    private var hoverAmt = 0.0
    private var shownProgress = 0.0
    private var hover: String? = null
    private var question: String? = null
    private var answer: CompletableFuture<Boolean>? = null
    private val card = Rectangle2D.Double()

    private fun spots() = peers.keys.sorted().mapIndexed { i, k ->
        k to Point2D.Double(width * (i + 1.0) / (peers.size + 1), height * 0.22)
    }
    private fun hit(p: Point) = spots().firstOrNull { it.second.distance(p.x.toDouble(), p.y.toDouble()) < 60 }?.first

    /** Asked from the network thread; answered by a click inside the card, never a system dialog. */
    fun ask(q: String): Boolean {
        val a = CompletableFuture<Boolean>()
        SwingUtilities.invokeLater { question = q; answer = a; repaint() }
        return runCatching { a.get(60, TimeUnit.SECONDS) }.getOrDefault(false)
    }

    private fun reply(yes: Boolean) {
        answer?.complete(yes); answer = null; question = null; repaint()
    }

    init {
        background = PAPER
        Timer(16) {
            t += 0.016
            hoverAmt += ((if (hover != null) 1.0 else 0.0) - hoverAmt) * 0.18
            shownProgress += ((progress ?: 0f) - shownProgress) * 0.16
            repaint()
        }.start()
        val mouse = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) { hover = hit(e.point) }
            override fun mouseExited(e: MouseEvent) { hover = null }
            override fun mouseClicked(e: MouseEvent) {
                if (question != null) {
                    val no = Rectangle2D.Double(card.x + 40, card.y + card.height - 62, 90.0, 40.0)
                    val yes = Rectangle2D.Double(card.x + card.width - 130, card.y + card.height - 62, 90.0, 40.0)
                    if (no.contains(e.point)) reply(false) else if (yes.contains(e.point)) reply(true)
                    return
                }
                val to = peers[hit(e.point) ?: return] ?: return
                // FileDialog is the os's own picker on windows, not swing's painted-in-1998 one.
                val c = FileDialog(SwingUtilities.getWindowAncestor(this@Stage) as? Frame, "send to ember", FileDialog.LOAD)
                c.isMultipleMode = true
                c.isVisible = true
                val picked = c.files?.toList().orEmpty()
                if (picked.isNotEmpty()) send(to.at, picked)
            }
        }
        addMouseListener(mouse); addMouseMotionListener(mouse)
        if (!GraphicsEnvironment.isHeadless()) dropTarget = DropTarget(this, object : DropTargetAdapter() {
            override fun dragOver(e: DropTargetDragEvent) { hover = hit(e.location) }
            override fun dragExit(e: DropTargetEvent) { hover = null }
            override fun drop(e: DropTargetDropEvent) {
                val to = peers[hit(e.location) ?: peers.keys.singleOrNull()]
                hover = null
                if (to == null) return e.rejectDrop()
                e.acceptDrop(DnDConstants.ACTION_COPY)
                val files = (e.transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<*>)
                    .filterIsInstance<File>().filter { it.isFile }
                e.dropComplete(true)
                if (files.isNotEmpty()) send(to.at, files)
            }
        })
    }

    private fun text(g: Graphics2D, s: String, x: Double, y: Double, size: Int, c: Color) {
        g.font = Font("Segoe UI", Font.PLAIN, size); g.color = c
        g.drawString(s, (x - g.fontMetrics.stringWidth(s) / 2).toFloat(), y.toFloat())
    }

    override fun paintComponent(gr: Graphics) {
        super.paintComponent(gr)
        val g = gr.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        spots().forEachIndexed { i, (name, p) ->
            val peer = peers[name] ?: return@forEachIndexed
            val u = 26.0 + 9.0 * (if (name == hover) max(hoverAmt, 0.35) else hoverAmt * 0.35)
            mascot(g, p.x, p.y, u, t + i + 1, if (name == hover) 1 else 0)
            if (peer.kind == "pc") laptop(g, p.x, p.y, u)
            text(g, peer.name, p.x, p.y + 58, 13, INK)
            text(g, if (peer.kind == "pc") "computer" else "phone", p.x, p.y + 76, 11, Color(0x777B85))
        }
        val cx = width / 2.0; val cy = height * 0.64
        mascot(g, cx, cy, 72.0, t, mood)
        progress?.let { f ->
            g.stroke = BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.color = EMBER.a(.18f)
            g.draw(Arc2D.Double(cx - 86, cy - 86, 172.0, 172.0, 90.0, -360.0, Arc2D.OPEN))
            g.color = EMBER
            g.draw(Arc2D.Double(cx - 86, cy - 86, 172.0, 172.0, 90.0, -360.0 * shownProgress.coerceIn(0.0, 1.0), Arc2D.OPEN))
            text(g, "${(f * 100).roundToInt()}%", cx, cy + 116, 12, INK.a(.55f))
        }
        text(g, status, cx, height - 62.0, 15, INK)
        text(g, "drop files on a friend, or click one", cx, height - 36.0, 12, Color(0x777B85))
        text(g, "experimental", width - 46.0, 26.0, 11, Color(0x55595F))
        question?.let { q ->
            val w = min(width - 60.0, 380.0); val h = 170.0
            card.setRect((width - w) / 2, (height - h) / 2, w, h)
            g.color = Color(0x14161B)
            g.fill(RoundRectangle2D.Double(card.x, card.y, card.width, card.height, 22.0, 22.0))
            g.color = Color(0x2A2E36)
            g.stroke = BasicStroke(1f)
            g.draw(RoundRectangle2D.Double(card.x, card.y, card.width, card.height, 22.0, 22.0))
            text(g, q, card.centerX, card.y + 56, 15, INK)
            text(g, "no", card.x + 85, card.y + card.height - 36, 14, Color(0x8A8F99))
            text(g, "accept", card.x + card.width - 85, card.y + card.height - 36, 14, EMBER)
        }
        g.dispose()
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
            stage.setSize(440, 620)
            stage.peers = mapOf("Pixel (demo)" to LanPeer("Pixel", InetSocketAddress(1), "phone"))
            val img = java.awt.image.BufferedImage(440, 620, java.awt.image.BufferedImage.TYPE_INT_RGB)
            stage.paint(img.createGraphics())
            javax.imageio.ImageIO.write(img, "png", File(args[1]))
            kotlin.system.exitProcess(0)
        }
        val frame = JFrame("Ember")
        frame.add(stage); frame.setSize(440, 620); frame.setLocationRelativeTo(null)
        frame.defaultCloseOperation = JFrame.EXIT_ON_CLOSE
        frame.isVisible = true // window first: nothing the network does may keep it off the screen
        val lan = runCatching {
            Lan(
                name = System.getenv("COMPUTERNAME") ?: "PC",
                kind = "pc",
                dir = File(System.getProperty("user.home"), "Downloads/Ember"),
                peers = { p -> SwingUtilities.invokeLater { stage.peers = p } },
                ask = { q -> stage.ask(q) },
                log = { m ->
                    say(m)
                    SwingUtilities.invokeLater {
                        stage.status = m
                        stage.mood = if (m.startsWith("sent") || m.startsWith("saved")) 1
                        else if ("fail" in m || m == "declined") -1 else 0
                    }
                },
                progress = { f -> SwingUtilities.invokeLater { stage.progress = if (f < 0f) null else f } },
            )
        }.onFailure {
            say("lan: " + it.stackTraceToString())
            stage.status = "lan: ${it.message}"
        }.getOrNull() ?: return@invokeLater
        stage.send = { to, files ->
            lan.send(to, files.map { f -> Lan.Item(f.name, f.length()) { f.inputStream() } })
        }
        runCatching { lan.start() }.onFailure {
            say("start: " + it.stackTraceToString())
            stage.status = "lan: ${it.message}"
        }
    }
}
