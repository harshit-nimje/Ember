package com.ember.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The handshake, the NFC framing and the proofs: what decides who may send you a file. */
class HandshakeTest {

    @Test fun aTapRoundTripsThroughTheApduFraming() {
        val h = Handshake.fresh()
        val back = Apdu.read(Apdu.reply(h))
        assertNotNull(back)
        assertArrayEquals(h.id, back!!.id)
        assertArrayEquals(h.secret, back.secret)
        assertEquals(h.name, back.name)
    }

    @Test fun everyHandshakeIsNew() {
        val a = Handshake.fresh()
        val b = Handshake.fresh()
        assertNotEquals(a.name, b.name)
        assertFalse(a.secret.contentEquals(b.secret))
    }


    @Test fun theTapCarriesExactly39Bytes() {
        assertEquals(1 + 6 + 32, Handshake.fresh().tapBytes().size)
    }

    @Test fun theSecretNeverAppearsInThePublicName() {
        val h = Handshake.fresh()
        assertEquals(12, h.name.length)                 // 6 bytes of id, hex
        assertFalse(h.name.contains(h.secret.hex()))
    }

    @Test fun anUnarmedPhoneAnswersNotFoundAndNothingParses() {
        assertArrayEquals(Apdu.NOT_FOUND, Apdu.reply(null))
        assertNull(Apdu.read(Apdu.reply(null)))
    }

    @Test fun badRepliesAreRejected() {
        val ok = Apdu.reply(Handshake.fresh())
        assertNull(Apdu.read(null))
        assertNull(Apdu.read(ByteArray(0)))
        assertNull(Apdu.read(ok.copyOfRange(0, ok.size - 1)))               // truncated
        assertNull(Apdu.read(ok.copyOf().also { it[0] = 2 }))               // wrong version
        assertNull(Apdu.read(ok.copyOf().also { it[ok.size - 2] = 0x69 }))  // status word not 9000
        assertNull(Apdu.read(ok + bytesOf(0x00)))                           // trailing junk
    }

    @Test fun selectIsRecognisedAndOnlyOurOwn() {
        assertTrue(Apdu.isSelect(Apdu.select()))
        assertFalse(Apdu.isSelect(ByteArray(0)))
        assertFalse(Apdu.isSelect(Apdu.select().copyOfRange(0, 8)))                       // too short
        assertFalse(Apdu.isSelect(Apdu.select().also { it[8] = 0x00 }))                   // another AID
        assertFalse(Apdu.isSelect(Apdu.select().also { it[1] = 0xB0.toByte() }))          // not a SELECT
    }

    @Test fun theAidIsInTheRangeReservedForPrivateUse() {
        assertEquals(0xF0, Apdu.AID[0].toInt() and 0xFF)
        assertTrue(Apdu.AID.size in 5..16)
    }

    @Test fun theManifestAidMatchesTheCode() {
        // res/xml/apdu_service.xml declares F0454D4245525450. If either side changes, taps silently stop working.
        assertEquals("f0454d4245525450", Apdu.AID.hex())
    }
}

class WireTest {
    private val secret = ByteArray(16) { (it * 7).toByte() }
    private val auth = ByteArray(32) { (it * 3 + 1).toByte() }

    @Test fun aProofVerifiesWithTheSameSecretOnTheSameLink() {
        assertTrue(Wire.checks(Wire.proof(Wire.SENDER, secret, auth), Wire.SENDER, secret, auth))
        assertTrue(Wire.checks(Wire.proof(Wire.RECEIVER, secret, auth), Wire.RECEIVER, secret, auth))
    }

    @Test fun aStrangerWhoSawOnlyThePublicIdCannotProve() {
        val guess = ByteArray(16) { 9 }
        assertFalse(Wire.checks(Wire.proof(Wire.SENDER, guess, auth), Wire.SENDER, secret, auth))
    }

    @Test fun aProofCannotBeReplayedOnAnotherLink() {
        val other = auth.copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertFalse(Wire.checks(Wire.proof(Wire.SENDER, secret, auth), Wire.SENDER, secret, other))
    }

    @Test fun theTwoDirectionsCannotBeSwapped() {
        // Echoing the sender's own proof back must not satisfy the sender.
        val s = Wire.proof(Wire.SENDER, secret, auth)
        assertFalse(Wire.checks(s, Wire.RECEIVER, secret, auth))
        val relabelled = s.copyOf().also { it[0] = Wire.RECEIVER.code.toByte() }
        assertFalse(Wire.checks(relabelled, Wire.RECEIVER, secret, auth))
    }

    @Test fun aTamperedOrEmptyProofFails() {
        val p = Wire.proof(Wire.SENDER, secret, auth)
        assertFalse(Wire.checks(p.copyOf().also { it[5] = (it[5] + 1).toByte() }, Wire.SENDER, secret, auth))
        assertFalse(Wire.checks(p.copyOfRange(0, p.size - 1), Wire.SENDER, secret, auth))
        assertFalse(Wire.checks(ByteArray(0), Wire.SENDER, secret, auth))
        assertFalse(Wire.checks(bytesOf('S'.code), Wire.SENDER, secret, auth))
    }

    @Test fun aProofIsATagPlusAFullSha256Mac() {
        assertEquals(1 + 32, Wire.proof(Wire.SENDER, secret, auth).size)
    }
}

class MetaTest {
    @Test fun roundTrips() {
        val m = Meta.decode(Meta("holiday.mp4", 4_200_000_000L, "video/mp4").encode())!!
        assertEquals("holiday.mp4", m.name)
        assertEquals(4_200_000_000L, m.size)
        assertEquals("video/mp4", m.mime)
    }

    @Test fun namesWithNewlinesStayOneName() {
        val m = Meta.decode(Meta("a\nb.txt", 1, "text/plain").encode())!!
        assertEquals("a b.txt", m.name)
    }

    @Test fun aNameFromTheOtherPhoneCannotEscapeItsFolder() {
        assertEquals("passwd", Meta.decode(Meta("../../etc/passwd", 1, "x/y").encode())!!.name)
        assertEquals("evil.exe", Meta.decode(Meta("C:\\Windows\\evil.exe", 1, "x/y").encode())!!.name)
        assertEquals("file", Meta.decode(Meta("..", 1, "x/y").encode())!!.name)
        assertEquals("file", Meta.decode(Meta("", 1, "x/y").encode())!!.name)
        assertEquals("file", Meta.decode(Meta("a/", 1, "x/y").encode())!!.name)
    }

    @Test fun garbageIsRejected() {
        assertNull(Meta.decode(ByteArray(0)))
        assertNull(Meta.decode("Mnope\nx/y\nname".toByteArray()))
        assertNull(Meta.decode("M12\nonly-two-parts".toByteArray()))
        assertNull(Meta.decode("X12\nx/y\nname".toByteArray()))
    }

    @Test fun aMissingTypeFallsBackAndANegativeSizeClamps() {
        val m = Meta.decode("M-5\n\nname.bin".toByteArray())!!
        assertEquals("application/octet-stream", m.mime)
        assertEquals(0L, m.size)
    }
}

class MotionTest {
    @Test fun speedSettlesOnTheRealRate() {
        val s = SpeedMeter()
        var t = 0L
        var b = 0L
        s.sample(t, b)
        repeat(60) { t += 200; b += 2_000_000; s.sample(t, b) }   // 10 MB/s
        assertEquals(10_000_000.0, s.bytesPerSec, 50_000.0)
    }

    @Test fun burstsCloserThanAFewHundredMsAreIgnored() {
        val s = SpeedMeter()
        s.sample(0, 0)
        s.sample(50, 5_000_000)
        assertEquals(0.0, s.bytesPerSec, 0.0)
    }

    @Test fun resetForgetsEverything() {
        val s = SpeedMeter()
        s.sample(0, 0); s.sample(1000, 1_000_000)
        s.reset()
        assertEquals(0.0, s.bytesPerSec, 0.0)
    }

    @Test fun heatRisesWithSpeedAndStaysInRange() {
        assertEquals(0f, Heat.of(0.0), 0f)
        assertEquals(1f, Heat.of(20e6), 0.001f)
        assertEquals(1f, Heat.of(500e6), 0f)
        assertEquals(0f, Heat.of(-5.0), 0f)
        var last = -1f
        for (mb in 0..20) { val h = Heat.of(mb * 1e6); assertTrue(h >= last); last = h }
        assertTrue(Heat.of(1e6) > 0.2f)   // a slow link still visibly warms
    }

    @Test fun weightIsTemperatureWithinTheFontsRangeAndQuantised() {
        assertEquals(240, Heat.weight(0f))
        assertEquals(720, Heat.weight(1f))
        assertEquals(720, Heat.weight(9f))
        val seen = (0..1000).map { Heat.weight(it / 1000f) }.toSet()
        assertTrue("typeface cache stays small", seen.size <= 26)
        assertTrue(seen.all { it % 20 == 0 })
    }

    @Test fun progressIsAPercentInTenSteps() {
        assertEquals(0, Progress.percent(0, 0))
        assertEquals(50, Progress.percent(5, 10))
        assertEquals(100, Progress.percent(11, 10))
        assertEquals(0, Progress.step(0))
        assertEquals(5, Progress.step(59))
        assertEquals(10, Progress.step(100))
    }

    @Test fun sizesAndSpeedsReadWell() {
        assertEquals("1 KB", Fmt.size(0))
        assertEquals("340 KB", Fmt.size(340_000))
        assertEquals("12.3 MB", Fmt.size(12_300_000))
        assertEquals("4.20 GB", Fmt.size(4_200_000_000L))
        assertEquals("18.4", Fmt.speed(18_400_000.0))
        assertEquals("4.1 s", Fmt.seconds(4.1))
        assertEquals("83 s", Fmt.seconds(83.0))
    }
}

/** SoundPool only plays 0.5x to 2.0x. The progress scale must stay inside that, and only ever climb. */
class ScaleTest {
    @Test fun theScaleSpansExactlyTwoOctaves() {
        assertEquals(0.5f, Scale.rate(0), 0.001f)
        assertEquals(1.0f, Scale.rate(5), 0.001f)
        assertEquals(2.0f, Scale.rate(10), 0.001f)
    }

    @Test fun everyStepIsHigherThanTheLast() {
        for (i in 1..10) assertTrue(Scale.rate(i) > Scale.rate(i - 1))
    }

    @Test fun outOfRangeStepsAreClamped() {
        assertEquals(Scale.rate(0), Scale.rate(-3), 0f)
        assertEquals(Scale.rate(10), Scale.rate(99), 0f)
    }
}

/** Where a file sits in a batch. The receiver trusts this for "2 of 5", so it has to be checked, not assumed. */
class SlotTest {
    @Test fun roundTrips() {
        val s = Slot.decode(Slot(2, 5, 4_200_000_000L).encode())!!
        assertEquals(2, s.index)
        assertEquals(5, s.count)
        assertEquals(4_200_000_000L, s.bytes)
    }

    @Test fun theFirstFileOfASingleFileBatchIsStillValid() {
        val s = Slot.decode(Slot(0, 1, 10).encode())!!
        assertEquals(0, s.index)
        assertEquals(1, s.count)
    }

    @Test fun nonsenseIsRejected() {
        assertNull(Slot.decode(ByteArray(0)))
        assertNull(Slot.decode("B".toByteArray()))
        assertNull(Slot.decode("B0/1".toByteArray()))              // no byte count
        assertNull(Slot.decode("B1/1/9".toByteArray()))            // index at the count
        assertNull(Slot.decode("B2/2/9".toByteArray()))            // index equal to the count
        assertNull(Slot.decode("B0/0/9".toByteArray()))            // a batch of nothing
        assertNull(Slot.decode("Bx/1/9".toByteArray()))
        assertNull(Slot.decode("M0/1/9".toByteArray()))            // another message type
    }

    @Test fun aNegativeByteCountClamps() {
        assertEquals(0L, Slot.decode("B0/1/-5".toByteArray())!!.bytes)
    }
}

/** The speed meter is fed bytes across the whole batch, and must survive a count that goes backwards. */
class MeterAcrossFilesTest {
    @Test fun aCountThatGoesBackwardsNeverMakesANegativeSpeed() {
        val s = SpeedMeter()
        var t = 0L
        s.sample(t, 0)
        t += 200; s.sample(t, 2_000_000)
        t += 200; s.sample(t, 4_000_000)
        val before = s.bytesPerSec
        t += 200; s.sample(t, 0)                 // a new file restarts at zero
        assertEquals(before, s.bytesPerSec, 0.0) // nothing measured, nothing changed
        t += 200; s.sample(t, 2_000_000)         // and it carries on from the new baseline
        assertTrue(s.bytesPerSec > 0.0)
    }

    @Test fun cumulativeBytesKeepTheSpeedSteadyAcrossAFileBoundary() {
        val s = SpeedMeter()
        var t = 0L
        var b = 0L
        s.sample(t, b)
        repeat(40) { t += 200; b += 1_000_000; s.sample(t, b) }   // 5 MB/s, one file's worth then the next's
        assertEquals(5_000_000.0, s.bytesPerSec, 50_000.0)
    }
}

class BatchTest {
    private val sizes = listOf(10L, 20L, 30L)

    @Test fun eachFileStartsAfterTheOnesBeforeIt() {
        assertEquals(0L, Batch.before(sizes, 0))
        assertEquals(10L, Batch.before(sizes, 1))
        assertEquals(30L, Batch.before(sizes, 2))
    }

    @Test fun outOfRangeIndexesAreClamped() {
        assertEquals(0L, Batch.before(sizes, -4))
        assertEquals(60L, Batch.before(sizes, 99))
        assertEquals(0L, Batch.before(emptyList(), 3))
    }
}

class EtaTest {
    @Test fun secondsLeftAtTheCurrentSpeed() {
        assertEquals(5.0, Eta.seconds(50_000_000, 100_000_000, 10_000_000.0)!!, 1e-9)
    }

    @Test fun noAnswerUntilThereIsAnHonestOne() {
        assertNull(Eta.seconds(0, 100, 0.0))               // nothing measured yet
        assertNull(Eta.seconds(100, 100, 5e6))             // nothing left
        assertNull(Eta.seconds(120, 100, 5e6))             // over
        assertNull(Eta.seconds(10, 0, 5e6))                // unknown size
    }
}

class OrbTest {
    private val stop = 100f

    @Test fun landingFollowsHalfTheTravel() {
        assertEquals(Mode.SEND, Orb.landing(-60f, stop))
        assertEquals(Mode.RECEIVE, Orb.landing(60f, stop))
        assertEquals(Mode.NEUTRAL, Orb.landing(0f, stop))
        assertEquals(Mode.NEUTRAL, Orb.landing(49f, stop))
        assertEquals(Mode.NEUTRAL, Orb.landing(-49f, stop))
    }

    @Test fun atRestEveryLandingCounts() {
        for (cur in Mode.values()) for (land in Mode.values()) assertTrue(Orb.counts(cur, land, busy = false))
    }

    @Test fun aBrushDuringATransferNeverCancelsIt() {
        // The bead sits mid-page while bytes move, so a wobble lands in the middle: that is NEUTRAL.
        assertFalse(Orb.counts(Mode.SEND, Mode.NEUTRAL, busy = true))
        assertFalse(Orb.counts(Mode.RECEIVE, Mode.NEUTRAL, busy = true))
    }

    @Test fun pullingTowardsTheSameSideDoesNotCancelEither() {
        assertFalse(Orb.counts(Mode.SEND, Mode.SEND, busy = true))
        assertFalse(Orb.counts(Mode.RECEIVE, Mode.RECEIVE, busy = true))
    }

    @Test fun aRealPullToTheOtherSideCancels() {
        assertTrue(Orb.counts(Mode.SEND, Mode.RECEIVE, busy = true))      // sender pulls down
        assertTrue(Orb.counts(Mode.RECEIVE, Mode.SEND, busy = true))      // receiver pushes up
    }
}

class StatusLineTest {
    @Test fun oneFileShowsSpeedAndTimeLeft() {
        assertEquals("8.4 MB/s  ·  12 s left", Fmt.status(0, 1, 8_400_000.0, 12.0))
    }

    @Test fun aBatchAlsoSaysWhichFile() {
        assertEquals("2 of 5  ·  8.4 MB/s  ·  3 min left", Fmt.status(1, 5, 8_400_000.0, 170.0))
    }

    @Test fun beforeAnythingIsMeasuredThereIsOnlyADot() {
        assertEquals("·", Fmt.status(0, 1, 0.0, null))
        assertEquals("2 of 3", Fmt.status(1, 3, 0.0, null))
    }

    @Test fun timeLeftNeverReadsZero() {
        assertEquals("1 s left", Fmt.remaining(0.2))
        assertEquals("59 s left", Fmt.remaining(59.0))
        assertEquals("1 min left", Fmt.remaining(60.0))
    }

    @Test fun theResultPageShowsTheRealAverage() {
        assertEquals("42.0 MB  ·  6.0 s  ·  7.0 MB/s", Fmt.summary(42_000_000, 6.0))
        assertEquals("1 KB  ·  0.1 s", Fmt.summary(0, 0.1))
        assertEquals("340 KB  ·  0.2 s", Fmt.summary(340_000, 0.2))     // too quick to call a speed
    }
}

/** The advertising name is the only thing another phone sees before it connects, so it has to parse cleanly. */
class TagTest {
    @Test fun theNameCarriesTheIdAndTheColour() {
        val name = Tag.encode("a1b2c3d4e5f6", 0xFF63D9B6.toInt())
        assertEquals("a1b2c3d4e5f6", Tag.id(name))
        assertEquals(0xFF63D9B6.toInt(), Tag.colour(name))
    }

    @Test fun theIdIsThePartTheTapMatchesOn() {
        val name = Tag.encode(Handshake.fresh().name, 0xFFFF8A4C.toInt())
        assertEquals(12, Tag.id(name).length)
        assertTrue(Tag.id(name).all { it in "0123456789abcdef" })
    }

    @Test fun aNameWithNoColourStillGivesAnIdAndTheAccent() {
        assertEquals("abc", Tag.id("abc"))
        assertEquals(0xFF8E9CFF.toInt(), Tag.colour("abc"))
        assertEquals(0xFF8E9CFF.toInt(), Tag.colour("abc~nonsense"))
    }

    @Test fun anEmptyNameDoesNotThrow() {
        assertEquals("", Tag.id(""))
        assertEquals(0xFF8E9CFF.toInt(), Tag.colour(""))
    }

    // ---- the orb's name -----------------------------------------------------------------------------

    @Test fun theOrbsNameRidesAlongAndComesBackWhole() {
        val tag = Tag.encode("a1b2c3d4e5f6", 0xFF63D9B6.toInt(), "maya's pixel")
        assertEquals("a1b2c3d4e5f6", Tag.id(tag))
        assertEquals(0xFF63D9B6.toInt(), Tag.colour(tag))
        assertEquals("maya's pixel", Tag.name(tag))
    }

    @Test fun aPhoneThatSendsNoNameStillParses() {
        val old = "a1b2c3d4e5f6~63d9b6"
        assertEquals("a1b2c3d4e5f6", Tag.id(old))
        assertEquals(0xFF63D9B6.toInt(), Tag.colour(old))
        assertEquals("", Tag.name(old))
        assertEquals("", Tag.name("a1b2c3d4e5f6"))
    }

    @Test fun aNameCannotBreakTheTagItTravelsIn() {
        // The separator is the wire format: a name carrying one would cut the tag short, so it never leaves
        // this phone with one in it.
        val tag = Tag.encode("a1b2c3d4e5f6", 0xFF63D9B6.toInt(), "pixel~7~pro")
        assertEquals("a1b2c3d4e5f6", Tag.id(tag))
        assertEquals(0xFF63D9B6.toInt(), Tag.colour(tag))
        assertEquals("pixel 7 pro", Tag.name(tag))
        assertEquals(2, tag.count { it == '~' })
    }

    @Test fun aLongNameIsCutAndNewlinesAreFolded() {
        val tag = Tag.encode("a1b2c3d4e5f6", 0xFF63D9B6.toInt(), "a\n" + "b".repeat(60))
        assertEquals(Tag.MAX_NAME, Tag.name(tag).length)
        assertFalse(Tag.name(tag).contains('\n'))
    }

    @Test fun theWholeTagStaysWellInsideNearbysLimit() {
        // 131 bytes is Nearby's endpoint name cap; the id, the colour and a full name leave plenty of room.
        val tag = Tag.encode(Handshake.fresh().name, 0xFFFFFFFF.toInt(), "w".repeat(200))
        assertTrue(tag.length < 60)
    }

    // ---- the code -----------------------------------------------------------------------------------








}

/** Which release is newer. Tags carry a build suffix, and 0.10 must not look older than 0.9. */
class VersionTest {
    @Test fun theTagIsReadUpToTheBuildSuffix() {
        assertEquals(listOf(0, 6), Version.parse("v0.6-b9"))
        assertEquals(listOf(1, 0, 2), Version.parse("v1.0.2"))
        assertEquals(emptyList<Int>(), Version.parse("nightly"))
    }

    @Test fun numbersCompareAsNumbers() {
        assertTrue(Version.newer("v0.10", "0.9"))
        assertFalse(Version.newer("v0.9", "0.10"))
        assertTrue(Version.newer("v1", "0.99.99"))
    }

    @Test fun theSameVersionIsNotNewer() {
        assertFalse(Version.newer("v0.7-b9", "0.7"))
        assertFalse(Version.newer("0.7.0", "0.7"))
    }

    @Test fun rubbishIsNeverNewer() {
        assertFalse(Version.newer("", "0.7"))
        assertFalse(Version.newer("nightly", "0.7"))
    }
}


class AckTest {
    @Test fun anAckRoundTripsAndNothingElseReadsAsOne() {
        assertEquals(12, Ack.decode(Ack.encode(12)))
        assertEquals(5_000_000_000L, Got.decode(Got.encode(5_000_000_000L)))
        assertNull(Ack.decode(Got.encode(3L)))
        assertEquals(77L, Got.at(Got.encode(3L, 77L)))
        assertNull(Ack.decode(Slot(0, 1, 5L).encode()))
        assertNull(Ack.decode(byteArrayOf()))
    }
}

/**
 * What a phone remembers across a restart: the batch, and who a fan queue was for. The format has to survive
 * names and file names with separators in them, because those are the values it carries.
 */
class TrayTest {

    @Test fun theBatchComesBackWhole() {
        val files = listOf(
            Tray.File("content://media/1", "report.pdf", 2_048L, "application/pdf"),
            Tray.File("content://media/2", "holiday.mov", 90_000_000L, "video/quicktime"),
        )
        val back = Tray.readFiles(Tray.files(files))
        assertEquals(2, back.size)
        assertEquals("report.pdf", back[0].name)
        assertEquals(2_048L, back[0].size)
        assertEquals("application/pdf", back[0].mime)
        assertEquals("content://media/2", back[1].uri)
    }

    @Test fun aFileNameCannotTurnOneRowIntoTwo() {
        val odd = Tray.File("content://x", "a|b%7C\nc.txt", 1L, "text/plain")
        val back = Tray.readFiles(Tray.files(listOf(odd)))
        assertEquals(1, back.size)
        assertEquals("a|b%7C\nc.txt", back[0].name)
    }

    @Test fun theQueueKeepsItsOrderColoursAndDoneFlags() {
        val items = listOf(
            Tray.Item("maya's pixel", 0xFF63D9B6.toInt(), true),
            Tray.Item("pixel 7 pro", 0xFFFF8A4C.toInt(), false),
        )
        val back = Tray.readQueue(Tray.queue(items))
        assertEquals(2, back.size)
        assertEquals("maya's pixel", back[0].name)
        assertEquals(0xFF63D9B6.toInt(), back[0].colour)
        assertTrue(back[0].done)
        assertEquals("pixel 7 pro", back[1].name)
        assertEquals(0xFFFF8A4C.toInt(), back[1].colour)
        assertFalse(back[1].done)
    }

    @Test fun nothingStoredReadsAsNothing() {
        assertTrue(Tray.readFiles(null).isEmpty())
        assertTrue(Tray.readQueue(null).isEmpty())
        assertTrue(Tray.readFiles("").isEmpty())
        assertTrue(Tray.readQueue("").isEmpty())
        assertTrue(Tray.readFiles("7\nnonsense").isEmpty())     // a version this build cannot read
        assertTrue(Tray.readQueue("1\nonly-one-field").isEmpty())
    }

    @Test fun anEmptyBatchWritesAVersionAndReadsBackEmpty() {
        assertTrue(Tray.readFiles(Tray.files(emptyList())).isEmpty())
        assertTrue(Tray.readQueue(Tray.queue(emptyList())).isEmpty())
    }

    @Test fun aMeasuredRunComesBackWhole() {
        val runs = mapOf("maya's pixel" to Tray.Run(90_000_000L, 4_000L))
        val back = Tray.readSpeeds(Tray.speeds(runs))
        assertEquals(90_000_000L, back["maya's pixel"]!!.bytes)
        assertEquals(4_000L, back["maya's pixel"]!!.ms)
        assertEquals(22_500.0, back["maya's pixel"]!!.rate, 0.001)
    }

    @Test fun nothingMeasuredReadsAsNothing() {
        assertTrue(Tray.readSpeeds(null).isEmpty())
        assertTrue(Tray.readSpeeds("").isEmpty())
        assertTrue(Tray.readSpeeds("9\nnonsense|1|1").isEmpty())     // a version this build cannot read
        assertTrue(Tray.readSpeeds("1\nname|not-a-number|5").isEmpty())
        assertTrue(Tray.readSpeeds(Tray.speeds(emptyMap())).isEmpty())
    }

    @Test fun theFastestPhoneIsServedFirst() {
        val speeds = mapOf(
            "quick" to Tray.Run(1_000_000L, 1_000L),
            "slow" to Tray.Run(1_000_000L, 20_000L),
        )
        assertEquals(listOf(2, 0, 1), Tray.rank(listOf("slow", "never", "quick"), speeds))
    }

    @Test fun aPhoneNeverMeasuredKeepsTheSweepOrderAtTheEnd() {
        val speeds = mapOf("quick" to Tray.Run(1_000_000L, 1_000L))
        assertEquals(listOf(2, 0, 1), Tray.rank(listOf("a", "b", "quick"), speeds))
        assertEquals(listOf(0, 1, 2), Tray.rank(listOf("a", "b", "c"), emptyMap()))
    }

    @Test fun aStalledPhoneIsMarkedSlowAndRankedLast() {
        // The mark skipTarget leaves: one byte in ten minutes, which any real run outranks.
        val stalled = Tray.Run(1L, 600_000L)
        val real = Tray.Run(1_000L, 1_000L)
        assertEquals(listOf(1, 0), Tray.rank(listOf("stalled", "real"), mapOf("stalled" to stalled, "real" to real)))
    }

    @Test fun rankingIgnoresCaseAndPaddingInTheName() {
        val speeds = mapOf("maya's pixel" to Tray.Run(2_000L, 1_000L))
        assertEquals(listOf(1, 0), Tray.rank(listOf("other", "  Maya's Pixel "), speeds))
    }

    @Test fun aTapIsConsentOnlyWhileFresh() {
        assertTrue(Consent.tapped(10_000, 5_000, 20_000))
        assertFalse(Consent.tapped(40_000, 5_000, 20_000))
        assertFalse(Consent.tapped(10_000, 0, 20_000))
    }

    @Test fun aBatchEndsOnItsLastFile() {
        assertFalse(Consent.lastOfBatch(0, 3))
        assertTrue(Consent.lastOfBatch(2, 3))
    }
}
