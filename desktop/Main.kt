import com.ember.app.Lan
import java.awt.BorderLayout
import java.io.File
import java.net.InetSocketAddress
import javax.swing.*

fun main() = SwingUtilities.invokeLater {
    val model = DefaultListModel<String>()
    val list = JList(model)
    val status = JLabel("Looking on this network…")
    val tag = JLabel("experimental").apply { font = font.deriveFont(11f); foreground = foreground.darker() }
    var found = mapOf<String, InetSocketAddress>()
    val frame = JFrame("Ember")
    val lan = Lan(System.getenv("COMPUTERNAME") ?: "PC", File(System.getProperty("user.home"), "Downloads/Ember"),
        { p -> SwingUtilities.invokeLater {
            found = p
            if (p.keys != model.elements().toList().toSet()) { model.clear(); p.keys.forEach(model::addElement) }
        } },
        { q ->
            var yes = false
            SwingUtilities.invokeAndWait { yes = JOptionPane.showConfirmDialog(frame, q, "Ember", JOptionPane.YES_NO_OPTION) == 0 }
            yes
        },
        { m -> SwingUtilities.invokeLater { status.text = m } })
    val send = JButton("Send files")
    send.addActionListener {
        val to = found[list.selectedValue]
        if (to == null) status.text = "Pick a device first" else {
            val c = JFileChooser().apply { isMultiSelectionEnabled = true }
            if (c.showOpenDialog(frame) == 0) lan.send(to, c.selectedFiles.map { f -> Lan.Item(f.name, f.length()) { f.inputStream() } })
        }
    }
    val header = JPanel(BorderLayout()).apply { add(tag, BorderLayout.NORTH); add(status, BorderLayout.CENTER) }
    frame.add(header, BorderLayout.NORTH); frame.add(JScrollPane(list)); frame.add(send, BorderLayout.SOUTH)
    frame.setSize(420, 480); frame.defaultCloseOperation = JFrame.EXIT_ON_CLOSE
    lan.start(); frame.isVisible = true
}
