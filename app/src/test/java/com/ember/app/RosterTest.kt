package com.ember.app

import org.junit.Assert.assertEquals
import org.junit.Test

class RosterTest {
    @Test fun addsOnceAndSurvivesStorage() {
        var l = Roster.add(emptyList(), Tag.encode("abc", 0xFF112233.toInt(), "Jess"))
        l = Roster.add(l, "jess")
        assertEquals(listOf(Friend("jess", 0xFF112233.toInt())), l)
        assertEquals(l, Roster.decode(Roster.encode(l)))
        assertEquals(l, Roster.add(l, "  "))
    }
}
