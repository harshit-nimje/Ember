package com.ember.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class StreamTest {

    @Test fun directOnlyWhenItHelps() {
        assertTrue(Road.direct(wide = false, sdk = 29, bytes = 25_000_000, failedBefore = false))
        assertFalse(Road.direct(wide = true, sdk = 34, bytes = 25_000_000, failedBefore = false))
        assertFalse(Road.direct(wide = false, sdk = 28, bytes = 25_000_000, failedBefore = false))
        assertFalse(Road.direct(wide = false, sdk = 34, bytes = 10_000, failedBefore = false))
        assertFalse(Road.direct(wide = false, sdk = 34, bytes = 25_000_000, failedBefore = true))
        assertFalse(Road.disruptive(1))
        assertFalse(Road.disruptive(2))
    }

    @Test fun offerRoundTripsAndRefusesJunk() {
        val o = Offer.decode(Offer("DIRECT-em-abc", "passphrase1", 4000, "tok").encode())!!
        assertEquals("DIRECT-em-abc", o.network)
        assertEquals(4000, o.port)
        assertNull(Offer.decode(Offer("HomeWifi", "passphrase1", 4000, "tok").encode()))
        assertNull(Offer.decode(Offer("DIRECT-em-abc", "short", 4000, "tok").encode()))
        assertNull(Offer.decode(Offer("DIRECT-em-abc", "passphrase1", 0, "tok").encode()))
    }

    @Test fun aFileCrossesWhole() {
        val data = ByteArray(200_000) { (it % 251).toByte() }
        val wire = ByteArrayOutputStream()
        Frames.writeFile(wire, Slot(0, 1, data.size.toLong()), Meta("a.jpg", data.size.toLong(), "image/jpeg"),
            ByteArrayInputStream(data)) {}
        val input = ByteArrayInputStream(wire.toByteArray())
        val (slot, meta) = Frames.readHead(input, 1_000_000)
        val got = ByteArrayOutputStream()
        Frames.readBody(input, meta.size, got) {}
        assertEquals(1, slot.count)
        assertEquals("a.jpg", meta.name)
        assertArrayEquals(data, got.toByteArray())
    }

    @Test(expected = IOException::class) fun aCutLinkIsNotAFile() {
        Frames.readBody(ByteArrayInputStream(ByteArray(10)), 20, ByteArrayOutputStream()) {}
    }
}
