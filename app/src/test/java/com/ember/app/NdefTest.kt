package com.ember.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class NdefTest {
    @Test fun readerGetsTheLink() {
        val tag = Ndef("https://example.com/a")
        assertArrayEquals(Apdu.OK, tag.process(Ndef.SELECT_APP + 0))
        assertArrayEquals(Apdu.OK, tag.process(bytesOf(0, 0xA4, 0, 0x0C, 2, 0xE1, 0x04)))
        val len = tag.process(bytesOf(0, 0xB0, 0, 0, 2))[1].toInt()
        val body = tag.process(bytesOf(0, 0xB0, 0, 2, len)).dropLast(2).toByteArray()
        assertEquals("example.com/a", String(body, 5, body.size - 5))
    }

    @Test fun readBeforeSelectIsRefused() {
        assertArrayEquals(Apdu.NOT_FOUND, Ndef("https://a.b").process(bytesOf(0, 0xB0, 0, 0, 2)))
    }
}
