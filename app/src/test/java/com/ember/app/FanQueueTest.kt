package com.ember.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FanQueueTest {
    private fun t(id: String) = TapViewModel.Target(id, "Pixel 7", 0, "e$id")

    @Test fun sameNamePhonesStayApartAcrossRestart() {
        val q = FanQueue()
        q.start(listOf(t("a"), t("b")))
        q.advance()
        val saved = Tray.readQueue(Tray.queue(q.items()))
        val back = FanQueue().apply { restore(saved) }
        assertTrue(back.has("a"))
        assertFalse(back.has("b"))
        assertEquals(listOf("Pixel 7"), back.owed.value)
    }

    @Test fun skippedPhoneStaysOwed() {
        val q = FanQueue()
        q.start(listOf(t("a"), t("b")))
        q.skip()
        q.advance()
        assertEquals(listOf("Pixel 7"), q.finish())
        assertEquals(listOf("a"), q.items().filter { !it.done }.map { it.id })
    }
}
