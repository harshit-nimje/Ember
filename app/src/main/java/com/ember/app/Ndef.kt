package com.ember.app

/** Read-only NFC Forum Type 4 tag holding one https link: what an iPhone reads on a tap. Plain JVM, tested. */
class Ndef(url: String) {
    private val file: ByteArray
    private var selected: ByteArray? = null

    init {
        require(url.startsWith("https://"))
        val rest = url.removePrefix("https://").toByteArray()
        require(rest.size <= 240)
        // Short URI record; prefix 0x04 means "https://".
        val record = bytesOf(0xD1, 0x01, rest.size + 1, 0x55, 0x04) + rest
        file = bytesOf(0, record.size) + record
    }

    fun process(c: ByteArray): ByteArray {
        if (c.contentEquals(SELECT_APP) || c.contentEquals(SELECT_APP + 0)) { selected = null; return Apdu.OK }
        if (c.size < 5 || c[0] != 0.toByte()) return Apdu.UNSUPPORTED
        if (c[1] == 0xA4.toByte() && c[2] == 0.toByte() && c.size >= 7) {
            selected = when {
                c[5] == 0xE1.toByte() && c[6] == 0x03.toByte() -> CC
                c[5] == 0xE1.toByte() && c[6] == 0x04.toByte() -> file
                else -> null
            }
            return if (selected == null) Apdu.NOT_FOUND else Apdu.OK
        }
        if (c[1] == 0xB0.toByte()) {
            val f = selected ?: return Apdu.NOT_FOUND
            val from = ((c[2].toInt() and 0xFF) shl 8) or (c[3].toInt() and 0xFF)
            if (from > f.size) return Apdu.NOT_FOUND
            val le = (c[4].toInt() and 0xFF).let { if (it == 0) 256 else it }
            return f.copyOfRange(from, minOf(f.size, from + le)) + Apdu.OK
        }
        return Apdu.UNSUPPORTED
    }

    companion object {
        val SELECT_APP = bytesOf(0x00, 0xA4, 0x04, 0x00, 0x07, 0xD2, 0x76, 0x00, 0x00, 0x85, 0x01, 0x01)
        private val CC = bytesOf(0, 0x0F, 0x20, 0, 0x7F, 0, 0x7F, 0x04, 0x06, 0xE1, 0x04, 0, 0xFF, 0, 0xFF)
    }
}
