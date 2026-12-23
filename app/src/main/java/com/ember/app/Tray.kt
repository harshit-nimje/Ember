package com.ember.app

/*
 * What is waiting to be handed over, written down.
 *
 * The queue lives in memory while it runs, but a phone gets put down, a process gets killed, and a batch that was
 * half delivered should not come back as a mystery. So the batch and the queue are also kept as text in the same
 * SharedPreferences file everything else uses — a prefs apply(), which is a disk write and nothing more: no
 * service, no wake lock, nothing that has to stay alive to keep remembering.
 *
 * Everything here is plain JVM, so the format is covered by unit tests that run anywhere (PureTest).
 *
 * Two shapes, both line-per-entry, both versioned by their first line:
 *   files:  <uri>|<size>|<name>|<mime>
 *   queue:  <name>|<argb colour>|<done 0 or 1>[|<id>]
 *
 * The separator is escaped inside every field, so a file called "a|b" or an orb called "maya's pixel" cannot
 * turn one row into two.
 */
object Tray {

    /** One file of the batch, as text. */
    class File(val uri: String, val name: String, val size: Long, val mime: String)

    /** One orb of the queue: what it was called, the colour it showed, and whether it has the batch already. */
    class Item(val name: String, val colour: Int, val done: Boolean, val id: String = "")

    private const val V = "1"

    fun files(list: List<File>): String =
        (listOf(V) + list.map { esc(it.uri) + "|" + it.size + "|" + esc(it.name) + "|" + esc(it.mime) })
            .joinToString("\n")

    fun readFiles(text: String?): List<File> {
        val rows = rows(text) ?: return emptyList()
        return rows.mapNotNull { row ->
            val f = row.split('|')
            if (f.size < 4) return@mapNotNull null
            val size = f[1].toLongOrNull() ?: return@mapNotNull null
            File(unesc(f[0]), unesc(f[2]), size, unesc(f[3]))
        }
    }

    fun queue(items: List<Item>): String =
        (listOf(V) + items.map {
            esc(it.name) + "|" + (it.colour.toLong() and 0xFFFFFFFFL).toString(16) + "|" + (if (it.done) "1" else "0") +
                (if (it.id.isEmpty()) "" else "|" + esc(it.id))
        }).joinToString("\n")

    fun readQueue(text: String?): List<Item> {
        val rows = rows(text) ?: return emptyList()
        return rows.mapNotNull { row ->
            val f = row.split('|')
            if (f.size < 3) return@mapNotNull null
            val colour = f[1].toLongOrNull(16)?.toInt() ?: 0
            Item(unesc(f[0]), colour, f[2] == "1", unesc(f.getOrElse(3) { "" }))
        }
    }

    /** One handover to one phone, as it measured: how many bytes in how many milliseconds. */
    class Run(val bytes: Long, val ms: Long) {
        /** Bytes per millisecond. A run that took no time measures nothing, and ranks slowest. */
        val rate: Double get() = if (ms <= 0L) 0.0 else bytes.toDouble() / ms
    }

    /**
     * What each phone measured last time, keyed by the name its orb goes by (case-folded by the caller).
     *   speeds: <name>|<bytes>|<ms>
     */
    fun speeds(map: Map<String, Run>): String =
        (listOf(V) + map.map { esc(it.key) + "|" + it.value.bytes + "|" + it.value.ms }).joinToString("\n")

    fun readSpeeds(text: String?): Map<String, Run> {
        val rows = rows(text) ?: return emptyMap()
        return rows.mapNotNull { row ->
            val f = row.split('|')
            if (f.size < 3) return@mapNotNull null
            val bytes = f[1].toLongOrNull() ?: return@mapNotNull null
            val ms = f[2].toLongOrNull() ?: return@mapNotNull null
            unesc(f[0]) to Run(bytes, ms)
        }.toMap()
    }

    /**
     * Indices of [names], in the order they should be served: the fastest phone measured last time first, and a
     * phone never measured at all after every one that has, still in the order the finger swept them.
     *
     * Sorting is stable, so two phones with nothing to choose between them keep their sweep order.
     */
    fun rank(names: List<String>, speeds: Map<String, Run>): List<Int> {
        fun rate(i: Int): Double = speeds[names[i].trim().lowercase()]?.rate ?: -1.0
        return names.indices.sortedWith(compareByDescending<Int> { rate(it) })
    }

    /** The rows after the version line, or null for nothing worth reading. */
    private fun rows(text: String?): List<String>? {
        if (text.isNullOrBlank()) return null
        val all = text.split('\n')
        if (all.firstOrNull() != V) return null
        return all.drop(1).filter { it.isNotEmpty() }
    }

    private fun esc(s: String): String =
        s.replace("%", "%25").replace("|", "%7C").replace("\n", "%0A")

    /** The escapes are undone in the reverse order they were applied, so "%257C" comes back as "%7C". */
    private fun unesc(s: String): String =
        s.replace("%0A", "\n").replace("%7C", "|").replace("%25", "%")
}
