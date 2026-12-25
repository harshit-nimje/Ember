package com.ember.app

/** What the walking mascot is up to, read off the transfer's own numbers. */
enum class Gait { WALK, RUN, TRUDGE, WAIT, WATCH, CROSS, SCRAMBLE, TIDY }

enum class Finale { HOP, DIZZY, RELIEVED }

/** Pure and one-way: it is told the numbers and answers with a mood. Nothing in a transfer waits on it. */
class PorterBrain {
    private var last = -1L
    private var seen = 0L
    private var movedAt = 0L
    private var scrambleUntil = 0L
    private var pace = Gait.WALK
    private var next = Gait.WALK
    private var nextAt = 0L
    private var longest = 0L

    fun update(now: Long, done: Long, total: Long, speed: Double): Gait {
        // A first look, a new file or phone, or a screen that was away: none of those is a stall.
        if (last < 0 || done < last || now - seen > AWAY_MS) {
            movedAt = now
            last = done
        }
        seen = now
        if (done > last) {
            val stalled = now - movedAt
            longest = maxOf(longest, stalled)
            if (stalled >= WAIT_MS) scrambleUntil = now + SCRAMBLE_MS
            movedAt = now
            last = done
        }

        // Wi-Fi comes in bursts, so a new pace has to hold before it is believed.
        val wanted = when {
            speed >= FAST -> Gait.RUN
            speed > 0 && speed < SLOW -> Gait.TRUDGE
            else -> Gait.WALK
        }
        if (wanted != next) {
            next = wanted
            nextAt = now
        }
        if (now - nextAt >= HOLD_MS) pace = next

        val still = now - movedAt
        return when {
            total > 0 && done >= total -> Gait.TIDY
            still >= CROSS_MS -> Gait.CROSS
            still >= WATCH_MS -> Gait.WATCH
            still >= WAIT_MS -> Gait.WAIT
            now < scrambleUntil -> Gait.SCRAMBLE
            else -> pace
        }
    }

    fun finale(bytes: Long, seconds: Double): Finale = when {
        longest >= WATCH_MS -> Finale.RELIEVED
        bytes >= BIG && bytes / seconds.coerceAtLeast(.001) >= FAST -> Finale.DIZZY
        else -> Finale.HOP
    }

    companion object {
        const val FAST = 8e6          // bytes a second
        const val SLOW = 1e6
        const val BIG = 20_000_000L
        const val HOLD_MS = 1000L
        const val WAIT_MS = 2000L
        const val WATCH_MS = 5000L
        const val CROSS_MS = 12_000L
        const val SCRAMBLE_MS = 1200L
        const val AWAY_MS = 1000L
    }
}
