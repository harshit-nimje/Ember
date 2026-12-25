package com.ember.app

import org.junit.Assert.assertEquals
import org.junit.Test

class PorterTest {
    /** Feeds the brain every 100 ms, as the screen would, and returns the last answer. */
    private fun PorterBrain.run(from: Long, to: Long, done: Long, speed: Double = 3e6): Gait {
        var g = Gait.WALK
        for (t in from..to step 100) g = update(t, done, 100, speed)
        return g
    }

    @Test fun aStallEscalatesThenScrambles() {
        val b = PorterBrain()
        assertEquals(Gait.WAIT, b.run(0, 2000, 67))
        assertEquals(Gait.WATCH, b.run(2100, 5000, 67))
        assertEquals(Gait.CROSS, b.run(5100, 12_000, 67))
        assertEquals(Gait.SCRAMBLE, b.update(12_100, 68, 100, 3e6))
        assertEquals(Finale.RELIEVED, b.finale(100, 13.0))
    }

    @Test fun aScreenThatWasAwayIsNotAStall() {
        val b = PorterBrain()
        b.run(0, 500, 10)
        assertEquals(Gait.WALK, b.update(60_000, 50, 100, 3e6))
    }

    @Test fun aNewPaceHasToHold() {
        val b = PorterBrain()
        assertEquals(Gait.WALK, b.update(0, 1, 100, 20e6))
        assertEquals(Gait.RUN, b.update(1000, 2, 100, 20e6))
    }

    @Test fun onlyABigFastOneMakesItDizzy() {
        assertEquals(Finale.DIZZY, PorterBrain().finale(200_000_000, 8.0))
        assertEquals(Finale.HOP, PorterBrain().finale(2_000, .01))
    }
}
