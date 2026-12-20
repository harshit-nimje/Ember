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

    @Test fun theTapCarriesExactly23Bytes() {
        assertEquals(1 + 6 + 16, Handshake.fresh().tapBytes().size)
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
        assertNull(Slot.decode("B1/2/9".toByteArray()))            // index past the count
        assertNull(Slot.decode("B2/2/9".toByteArray()))            // index equal to the count
        assertNull(Slot.decode("B0/0/9".toByteArray()))            // a batch of nothing
        assertNull(Slot.decode("Bx/1/9".toByteArray()))
        assertNull(Slot.decode("M0/1/9".toByteArray()))            // another message type
    }

    @Test fun aNegativeByteCountClamps() {
        assertEquals(0L, Slot.decode("B0/1/-5".toByteArray())!!.bytes)
    }
}
