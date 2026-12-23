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

    @Test fun keepsOnlyLatest() {
        var l = emptyList<Friend>()
        for (i in 1..Roster.KEPT + 2) l = Roster.add(l, "p$i")
        l = Roster.add(l, "p3")
        assertEquals(Roster.KEPT, l.size)
        assertEquals("p3", l.last().name)
        assertEquals("p4", l.first().name)
    }
}
