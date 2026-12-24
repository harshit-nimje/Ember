import com.ember.app.Lan
import com.ember.app.LanPeer
import com.ember.app.Offline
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
val ORB: Color by lazy {
    val f = File(System.getProperty("user.home"), "Ember/colour")
    Color(runCatching { f.readText().trim().toInt() }.getOrElse {
        (Color.HSBtoRGB(Math.random().toFloat(), .60f, .96f) and 0xFFFFFF)
            .also { c -> runCatching { f.parentFile.mkdirs(); f.writeText("$c") } }
    })
}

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
fun mascot(g0: Graphics2D, c: Color, x: Double, y: Double, u: Double, t: Double, mood: Int, reach: Double = 0.0) {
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
            QuadCurve2D.Double(x + s * .76 * rx, cy + .18 * ry, x + s * (.98 + .35 * reach) * rx,
                cy + (.25 - .3 * reach) * ry, x + s * (.98 + .42 * reach) * rx, cy + (.38 - swing - .95 * reach) * ry))))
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

private enum class Page { HOME, LINKING, MOVING, DONE, SETTINGS }

/** Desktop layout: devices down the left, your orb and the files on the right, buttons where a mouse expects them. */
class Stage : JPanel(), Lan.Watch {
    var settings: () -> List<Triple<String, String, () -> Unit>> = { emptyList() }
    var update: Pair<String, () -> Unit>? = null
    var peers = mapOf<String, LanPeer>()
    var send: (InetSocketAddress, List<File>) -> Unit = { _, _ -> }
    var cancel: () -> Unit = {}
    private var page = Page.HOME
    private val files = mutableListOf<File>()
    private var selected: String? = null
    private var catching = false
    private var reach = 0.0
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
    private var question: String? = null
    private var answer: CompletableFuture<Boolean>? = null
    private var mouse = Point()
    private val links = mutableListOf<Pair<Rectangle2D, () -> Unit>>()
    private val side = 240.0

    fun say(m: String) { note = m; noteUntil = t + 4 }

    fun ask(q: String): Boolean {
        val a = CompletableFuture<Boolean>()
        SwingUtilities.invokeLater { question = q; answer = a; SwingUtilities.getWindowAncestor(this)?.toFront() }
        return runCatching { a.get(60, TimeUnit.SECONDS) }.getOrDefault(false)
            .also { SwingUtilities.invokeLater { question = null } }
    }

    private fun busy() = page == Page.LINKING || page == Page.MOVING
    private fun add(more: List<File>) {
        if (busy()) return
        files += more.filter { it.isFile && it !in files }
        page = Page.HOME
    }
    fun choose() = pickFiles(this) { add(it) }
    private fun target() = peers[selected] ?: peers.values.singleOrNull()

    private fun sendNow() {
        if (busy()) return
        files.removeAll { !it.isFile }
        if (files.isEmpty()) return choose()
        val to = target() ?: return say("Pick a device on the left.")
        page = Page.LINKING; sending = true
        send(to.at, files.toList())
    }

    private fun back() { page = Page.HOME }
    private fun stop() { cancel(); back() }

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

    fun demo(what: String) {
        if (what == "send") files += listOf("desktop/Main.kt", "desktop/App.kt", "desktop/ember.png", "desktop/ember.ico").map { File(it) }
        if (what == "catch") { catching = true; reach = 1.0; files += File("desktop/Main.kt") }
    }

    private fun rowAt(p: Point) = peers.keys.sorted().getOrNull(floor((p.y - 64) / 64.0).toInt())
        ?.takeIf { p.x < side }

    init {
        background = PAPER
        isFocusable = true
        Timer(16) { t += .016; reach += ((if (catching) 1.0 else 0.0) - reach) * .2; repaint() }.start()
        fun key(code: Int, mods: Int, run: () -> Unit) {
            val id = "k$code$mods"
            getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(code, mods), id)
            actionMap.put(id, object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent) { if (question == null) run() }
            })
        }
        key(KeyEvent.VK_O, InputEvent.CTRL_DOWN_MASK) { choose() }
        key(KeyEvent.VK_ENTER, 0) { sendNow() }
        key(KeyEvent.VK_ESCAPE, 0) { if (busy()) stop() else back() }
        key(KeyEvent.VK_DELETE, 0) { if (!busy()) files.clear() }
        val m = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                mouse = e.point
                val hand = rowAt(e.point) != null || links.any { it.first.contains(e.point) }
                cursor = Cursor.getPredefinedCursor(if (hand) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR)
            }
            override fun mouseReleased(e: MouseEvent) {
                requestFocusInWindow()
                val link = links.lastOrNull { it.first.contains(e.point) }
                if (link != null) link.second() else if (question == null) rowAt(e.point)?.let { selected = it }
            }
        }
        addMouseListener(m); addMouseMotionListener(m)
        if (!GraphicsEnvironment.isHeadless()) dropTarget = DropTarget(this, object : DropTargetAdapter() {
            override fun dragEnter(e: DropTargetDragEvent) {
                catching = !busy() && e.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
            }
            override fun dragOver(e: DropTargetDragEvent) { rowAt(e.location)?.let { selected = it } }
            override fun dragExit(e: DropTargetEvent) { catching = false }
            override fun drop(e: DropTargetDropEvent) {
                catching = false
                e.acceptDrop(DnDConstants.ACTION_COPY)
                add((e.transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<File>())
                e.dropComplete(true)
                // Dropped straight on a device means send it there.
                if (rowAt(e.location) != null) sendNow()
            }
        })
    }

    private fun text(g: Graphics2D, s: String, x: Double, y: Double, size: Int, c: Color, align: Double = .5) {
        g.font = serif.deriveFont(size.toFloat()); g.color = c
        g.drawString(s, (x - g.fontMetrics.stringWidth(s) * align).toFloat(), y.toFloat())
    }

    private fun button(g: Graphics2D, label: String, x: Double, y: Double, w: Double, primary: Boolean, run: () -> Unit) {
        val r = Rectangle2D.Double(x - w / 2, y, w, 40.0)
        val pill = RoundRectangle2D.Double(r.x, r.y, r.width, r.height, 12.0, 12.0)
        val over = r.contains(mouse)
        if (primary) { g.color = if (over) mix(ORB, Color.WHITE, .2) else ORB; g.fill(pill) }
        else { g.color = INK.a(if (over) .14 else .07); g.fill(pill) }
        text(g, label, x, y + 26, 15, if (primary) PAPER else INK)
        links += r to run
    }

    private fun card(g0: Graphics2D, f: File, cx: Double, cy: Double, i: Int) {
        val spots = arrayOf(-78 to 30, 78 to 34, -46 to -70, 48 to -74, -104 to -20, 106 to -16, 0 to -100)
        val (dx, dy) = spots[i]
        val g = g0.create() as Graphics2D
        g.translate(cx + dx, cy + dy + sin(t * 2 + i) * 3)
        g.rotate(dx * .0022 + sin(t * 1.6 + i) * .03)
        g.color = mix(INK, ORB, .08 + i * .04)
        g.fill(RoundRectangle2D.Double(-23.0, -29.0, 46.0, 58.0, 9.0, 9.0))
        g.color = PAPER.a(.25)
        g.fill(Path2D.Double().apply { moveTo(9.0, -29.0); lineTo(23.0, -15.0); lineTo(9.0, -15.0); closePath() })
        text(g, f.extension.take(4).lowercase(), 0.0, 17.0, 14, PAPER)
        g.dispose()
    }

    private fun size(b: Long) = if (b >= 1 shl 20) "%.1f MB".format(b / 1048576.0) else "${(b + 1023) / 1024} KB"

    override fun paintComponent(gr: Graphics) {
        super.paintComponent(gr)
        val g = gr.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        links.clear()
        val dim = INK.a(.5)
        g.color = INK.a(.035); g.fill(Rectangle2D.Double(0.0, 0.0, side, height.toDouble()))
        text(g, "devices", 20.0, 38.0, 20, INK, 0.0)
        val to = target()
        peers.keys.sorted().forEachIndexed { i, k ->
            val p = peers.getValue(k); val y = 64.0 + i * 64
            if (p === to) { g.color = INK.a(.09); g.fill(RoundRectangle2D.Double(8.0, y, side - 16, 58.0, 12.0, 12.0)) }
            mascot(g, Color(p.colour), 42.0, y + 34, 16.0, t + i, if (p === to) 1 else 0)
            text(g, p.name.take(18), 76.0, y + 27, 15, INK, 0.0)
            text(g, if (p.kind == "pc") "computer" else "phone", 76.0, y + 46, 12, dim, 0.0)
        }
        if (peers.isEmpty()) listOf("looking…", "open Ember on your phone", "and drag the orb up or down")
            .forEachIndexed { i, s -> text(g, s, 20.0, 80.0 + i * 20, 13, dim, 0.0) }
        text(g, "no Wi-Fi around?", 20.0, height - 76.0, 12, dim, 0.0)
        button(g, if (Hotspot.on) "stop offline mode" else "go offline", side / 2, height - 62.0, side - 32, false) {
            Hotspot.toggle { say(it) }
        }

        val cx = side + (width - side) / 2; val oy = height * .34
        glow(g, cx, oy, (width - side) * .7, ORB.a(.07))
        val pile = if (page == Page.SETTINGS) 0 else min(files.size, 7)
        // Behind the body: the upper cards. In front, after it: the two it hugs.
        for (i in pile - 1 downTo 2) card(g, files[i], cx, oy, i)
        mascot(g, ORB, cx, oy, 54.0 + 8 * reach, t, if (catching || page == Page.DONE) 1 else 0,
            max(reach, if (pile > 0) .35 else 0.0))
        for (i in 0 until min(pile, 2)) card(g, files[i], cx, oy, i)
        val low = height - 70.0
        if (!busy() && question == null) {
            val label = if (page == Page.SETTINGS) "back" else "settings"
            text(g, label, width - 20.0, 32.0, 15, dim, 1.0)
            links += Rectangle2D.Double(width - 90.0, 12.0, 80.0, 28.0) to {
                page = if (page == Page.SETTINGS) Page.HOME else Page.SETTINGS
            }
            update?.let { (v, run) -> button(g, "update to $v", width - 100.0, 46.0, 160.0, true, run) }
        }
        when {
            question != null -> {
                text(g, question!!, cx, oy + 120, 20, INK)
                button(g, "decline", cx - 70, low, 120.0, false) { answer?.complete(false); question = null }
                button(g, "accept", cx + 70, low, 120.0, true) { answer?.complete(true); question = null }
            }
            busy() -> {
                val f = if (page == Page.MOVING) (done.toDouble() / total).coerceIn(0.0, 1.0) else 0.0
                val w = width - side - 120
                text(g, if (page == Page.LINKING) "linking" else (if (sending) "sending " else "receiving ") + name.take(36),
                    cx, oy + 110, 17, INK)
                g.color = INK.a(.12); g.fill(RoundRectangle2D.Double(cx - w / 2, oy + 134, w, 6.0, 6.0, 6.0))
                g.color = ORB; g.fill(RoundRectangle2D.Double(cx - w / 2, oy + 134, w * f, 6.0, 6.0, 6.0))
                if (page == Page.MOVING) text(g, "${(f * 100).toInt()}%  ·  ${size(speed.toLong())}/s", cx, oy + 168, 14, dim)
                button(g, "cancel", cx, low, 120.0, false) { stop() }
            }
            page == Page.SETTINGS -> {
                val x0 = side + 40; val x1 = width - 40.0; var y = oy + 80
                settings().forEach { (label, value, run) ->
                    text(g, label, x0, y, 15, INK, 0.0)
                    text(g, value.takeLast(34), x1, y, 15, ORB, 1.0)
                    links += Rectangle2D.Double(x0, y - 22, x1 - x0, 32.0) to run
                    y += 36
                }
            }
            page == Page.DONE -> {
                text(g, if (sending) "sent" else "received", cx, oy + 120, 30, INK)
                text(g, name.take(40) + "  ·  " + size(total), cx, oy + 148, 14, dim)
                button(g, "open folder", cx - 80, low, 140.0, false) { openFolder() }
                button(g, "done", cx + 80, low, 140.0, true) { back() }
            }
            else -> {
                if (files.isEmpty()) {
                    text(g, if (catching) "let go, I've got it" else "drop files anywhere", cx, oy + 115, 22, INK)
                    text(g, "or press Ctrl+O", cx, oy + 140, 13, dim)
                    button(g, "add files", cx, low, 150.0, true) { choose() }
                } else {
                    val fit = ((low - oy - 130) / 26).toInt().coerceIn(1, 8)
                    files.take(fit).forEachIndexed { i, f ->
                        val y = oy + 108 + i * 26
                        text(g, f.name.take(36), cx - 190, y, 14, INK, 0.0)
                        text(g, size(f.length()), cx + 160, y, 13, dim, 1.0)
                        text(g, "×", cx + 182, y, 17, dim)
                        links += Rectangle2D.Double(cx + 170, y - 16, 26.0, 22.0) to { files.remove(f); Unit }
                    }
                    if (files.size > fit) text(g, "and ${files.size - fit} more", cx, oy + 108 + fit * 26, 12, dim)
                    button(g, "add more", cx - 110, low, 120.0, false) { choose() }
                    button(g, if (to == null) "choose a device" else "send to " + to.name.take(14), cx + 70, low, 220.0, true) { sendNow() }
                }
            }
        }
        note?.takeIf { t < noteUntil }?.let { text(g, it, cx, height - 12.0, 13, dim) }
        g.dispose()
    }
}

/** Windows' own Wi-Fi Direct access point: no router, no internet. Lives as long as the PowerShell process. */
object Hotspot {
    private var process: Process? = null
    val ssid = Offline.PREFIX + (System.getenv("COMPUTERNAME") ?: "PC").take(12)
    val on get() = process?.isAlive == true

    fun toggle(said: (String) -> Unit) {
        if (on) { process?.destroy(); process = null; return said("offline mode off") }
        val script = """
            [void][Windows.Devices.WiFiDirect.WiFiDirectAdvertisementPublisher,Windows.Devices.WiFiDirect,ContentType=WindowsRuntime]
            [void][Windows.Security.Credentials.PasswordCredential,Windows.Security.Credentials,ContentType=WindowsRuntime]
            ${'$'}p = New-Object Windows.Devices.WiFiDirect.WiFiDirectAdvertisementPublisher
            ${'$'}a = ${'$'}p.Advertisement
            ${'$'}a.IsAutonomousGroupOwnerEnabled = ${'$'}true
            ${'$'}a.LegacySettings.IsEnabled = ${'$'}true
            ${'$'}a.LegacySettings.Ssid = '${ssid.replace("'", "")}'
            ${'$'}c = New-Object Windows.Security.Credentials.PasswordCredential
            ${'$'}c.Password = '${Offline.PASS}'
            ${'$'}a.LegacySettings.Passphrase = ${'$'}c
            ${'$'}p.Start(); Start-Sleep 2; Write-Output ${'$'}p.Status
            [void][Console]::In.ReadLine(); ${'$'}p.Stop()
        """.trimIndent()
        kotlin.concurrent.thread {
            val ok = runCatching {
                val p = ProcessBuilder("powershell", "-NoProfile", "-Command", script.lines().joinToString("; ")).start()
                process = p
                p.inputStream.bufferedReader().readLine()?.trim() == "Started"
            }.getOrDefault(false)
            if (!ok) { process?.destroy(); process = null }
            SwingUtilities.invokeLater {
                said(if (ok) "offline: on your phone, tap \"find my PC\"" else "this PC's Wi-Fi can't do offline mode")
            }
        }
    }
}

private fun openFolder() {
    runCatching { Desktop.getDesktop().open(Prefs.saveTo.apply { mkdirs() }) }
}

/** Windows' everyday Explorer picker. AWT's dialog is the old one, so ask .NET; fall back to AWT elsewhere. */
private fun pickFiles(owner: Component, got: (List<File>) -> Unit) {
    fun awt() {
        val c = FileDialog(SwingUtilities.getWindowAncestor(owner) as? Frame, "send with Ember", FileDialog.LOAD)
        c.isMultipleMode = true; c.isVisible = true
        got(c.files.toList())
    }
    if (!System.getProperty("os.name").startsWith("Windows")) return awt()
    kotlin.concurrent.thread {
        val script = "Add-Type -AssemblyName System.Windows.Forms; [Console]::OutputEncoding=[Text.Encoding]::UTF8; " +
            "\$d = New-Object System.Windows.Forms.OpenFileDialog; \$d.Multiselect = \$true; \$d.Title = 'Send with Ember'; " +
            "\$o = New-Object System.Windows.Forms.Form -Property @{TopMost=\$true}; " +
            "if (\$d.ShowDialog(\$o) -eq 'OK') { \$d.FileNames }"
        val out = runCatching {
            val p = ProcessBuilder("powershell", "-NoProfile", "-STA", "-Command", script).start()
            val lines = p.inputStream.bufferedReader(Charsets.UTF_8).readLines()
            check(p.waitFor() == 0)
            lines
        }
        SwingUtilities.invokeLater {
            out.onSuccess { l -> got(l.filter { it.isNotBlank() }.map { File(it) }) }.onFailure { awt() }
        }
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
    if (args.firstOrNull() == "--icon") {
        val img = java.awt.image.BufferedImage(256, 256, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        mascot(g, Color(0xFF8A4C), 128.0, 144.0, 100.0, 1.0, 1)
        javax.imageio.ImageIO.write(img, "png", File(args[1]))
        return
    }
    SwingUtilities.invokeLater {
        val stage = Stage()
        if (args.firstOrNull() == "--shot") {
            stage.setSize(900, 600)
            stage.peers = mapOf("Pixel (demo)" to LanPeer("Pixel", InetSocketAddress(1), "phone"))
            args.drop(2).forEach { stage.demo(it) }
            val img = java.awt.image.BufferedImage(900, 600, java.awt.image.BufferedImage.TYPE_INT_RGB)
            stage.paint(img.createGraphics())
            javax.imageio.ImageIO.write(img, "png", File(args[1]))
            kotlin.system.exitProcess(0)
        }
        val frame = JFrame("Ember")
        if (!firstInstance { frame.isVisible = true; frame.extendedState = Frame.NORMAL; frame.toFront() })
            kotlin.system.exitProcess(0)
        frame.add(stage)
        frame.minimumSize = Dimension(720, 600)
        frame.setSize(900, 640); frame.setLocationRelativeTo(null)
        val icon = javax.imageio.ImageIO.read(Stage::class.java.getResource("/ember.png")!!)
        frame.iconImage = icon
        tray(frame, icon)
        frame.isVisible = "--tray" !in args // window first: nothing the network does may keep it off the screen
        var lan: Lan? = null
        fun connect() {
            lan?.close()
            stage.peers = emptyMap()
            lan = runCatching {
                Lan(
                    name = Prefs.name,
                    kind = "pc",
                    colour = ORB.rgb and 0xFFFFFF,
                    home = File(System.getProperty("user.home"), "Ember"),
                    dir = Prefs.saveTo,
                    peers = { p -> SwingUtilities.invokeLater { stage.peers = p } },
                    ask = { q -> SwingUtilities.invokeLater { frame.isVisible = true }; stage.ask(q) },
                    log = { m -> say(m) },
                ).also { it.watch = stage; it.start() }
            }.onFailure {
                say("lan: " + it.stackTraceToString())
                stage.say("lan: ${it.message}")
            }.getOrNull()
        }
        connect()
        stage.cancel = { lan?.cancel() }
        stage.send = { to, files -> lan?.send(to, files.map { f -> Lan.Item(f.name, f.length()) { f.inputStream() } }) }
        fun yes(b: Boolean) = if (b) "on" else "off"
        stage.settings = {
            listOf(
                Triple("name", Prefs.name) {
                    JOptionPane.showInputDialog(frame, "Name other devices see", Prefs.name)
                        ?.takeIf { it.isNotBlank() }?.let { Prefs.name = it; connect() }
                    Unit
                },
                Triple("close button", if (Prefs.tray) "hides to tray" else "quits") { Prefs.tray = !Prefs.tray },
                Triple("start with Windows", yes(Prefs.startup)) { Prefs.startup = !Prefs.startup; applyStartup() },
                Triple("offline mode when no Wi-Fi", yes(Prefs.autoOffline)) { Prefs.autoOffline = !Prefs.autoOffline },
                Triple("save files to", Prefs.saveTo.path) {
                    val c = JFileChooser(Prefs.saveTo).apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }
                    if (c.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) { Prefs.saveTo = c.selectedFile; connect() }
                },
                Triple("trusted devices", "forget all") {
                    File(System.getProperty("user.home"), "Ember/lan.trusted").delete()
                    stage.say("next transfer from each device asks again")
                },
                Triple("version", Update.current) {},
            )
        }
        watchNetwork { stage.say(it) }
        Update.check { v, url -> stage.update = v to { Update.install(url) { stage.say(it) }; Unit } }
    }
}
