import com.ember.app.Lan
import java.awt.*
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.*
import java.awt.event.*
import java.awt.geom.*
import java.io.File
import java.net.InetSocketAddress
import javax.swing.*
import kotlin.math.*

val PAPER = Color(0x07080A); val INK = Color(0xE8EAEE); val EMBER = Color(0xFF8A4C)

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

class Stage : JPanel() {
    var peers = mapOf<String, InetSocketAddress>()
    var status = "Looking for friends…"
    var mood = 0
    var send: (InetSocketAddress, List<File>) -> Unit = { _, _ -> }
    private var t = 0.0
    private var hover: String? = null

    private fun spots() = peers.keys.sorted().mapIndexed { i, k ->
        k to Point2D.Double(width * (i + 1.0) / (peers.size + 1), height * 0.24)
    }
    private fun hit(p: Point) = spots().firstOrNull { it.second.distance(p.x.toDouble(), p.y.toDouble()) < 60 }?.first

    init {
        background = PAPER
        Timer(33) { t += 0.033; repaint() }.start()
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val to = peers[hit(e.point) ?: return] ?: return
                val c = JFileChooser().apply { isMultiSelectionEnabled = true }
                if (c.showOpenDialog(this@Stage) == 0) send(to, c.selectedFiles.toList())
            }
        })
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
                if (files.isNotEmpty()) send(to, files)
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
            mascot(g, p.x, p.y, if (name == hover) 40.0 else 30.0, t + i + 1, if (name == hover) 1 else 0)
            text(g, name.substringBefore(" ("), p.x, p.y + 60, 13, INK)
        }
        mascot(g, width / 2.0, height * 0.64, 72.0, t, mood)
        text(g, status, width / 2.0, height - 62.0, 15, INK)
        text(g, "drop files on a friend, or click one", width / 2.0, height - 36.0, 12, Color(0x777B85))
        text(g, "experimental", width - 46.0, 26.0, 11, Color(0x55595F))
        g.dispose()
    }
}

fun main(args: Array<String>) {
    // An app-image has no console. Without this, a crash before the window is up looks like a process that
    // does nothing, which is exactly what happened.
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
            stage.peers = mapOf("Pixel (demo)" to InetSocketAddress(1))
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
            Lan(System.getenv("COMPUTERNAME") ?: "PC", File(System.getProperty("user.home"), "Downloads/Ember"),
                { p -> SwingUtilities.invokeLater { stage.peers = p } },
                { q ->
                    var yes = false
                    SwingUtilities.invokeAndWait {
                        yes = JOptionPane.showConfirmDialog(frame, q, "Ember", JOptionPane.YES_NO_OPTION) == 0
                    }
                    yes
                },
                { m ->
                    say(m)
                    SwingUtilities.invokeLater {
                        stage.status = m
                        stage.mood = if (m.startsWith("Sent") || m.startsWith("Saved")) 1
                        else if ("fail" in m.lowercase() || m == "Declined") -1 else 0
                    }
                })
        }.onFailure {
            say("lan: " + it.stackTraceToString())
            stage.status = "lan: ${it.message}"
        }.getOrNull() ?: return@invokeLater
        stage.send = { to, files -> lan.send(to, files.map { f -> Lan.Item(f.name, f.length()) { f.inputStream() } }) }
        runCatching { lan.start() }.onFailure {
            say("start: " + it.stackTraceToString())
            stage.status = "lan: ${it.message}"
        }
    }
}
