package com.pocketbotwin.adapter.ring

import org.junit.Assert.*
import org.junit.Test

class RingCaptureDecoderTest {
    private val provenance = RingCaptureProvenance("a".repeat(64), 758, "1710000000.000000", "00:11:22:33:44:55")
    private val packet = "0a0a04e00300198506023f270305031a1480099b009d509e01a040e201000000000087e803"
    private fun decode(hex: String) = RingCaptureDecoder.decodeIncoming(hex, provenance)

    @Test fun capturedResultPreservesValueAndUnknowns() {
        val sample = (decode(packet) as RingCaptureResult.Measurement).reading
        assertEquals(80, sample.beatsPerMinute)
        assertEquals(3, sample.sequence)
        assertEquals(123456L, sample.sessionId)
        assertEquals(1, sample.rawFlag)
        assertNull(sample.measurementTimeEpochMillis)
        assertEquals("signal_quality_unverified", sample.quality)
        assertEquals("accepted_if_current_session_matches", sample.appResultStatus)
        assertNull(sample.appSessionMatch)
        assertEquals(provenance, sample.provenance)
        assertEquals(packet, sample.rawPacketHex)
    }

    @Test fun acknowledgmentIsNotMeasurement() {
        // Same session, message=measurement and isSuccess=1; never turn ACK into HR.
        val ack = "0a0a44e0e427198506023f270305031a0f80079b009a01a040e2010000000000"
        assertEquals(RingCaptureResult.NotHeartRateResult, decode(ack))
    }

    @Test fun secondSyntheticResultIsDecoded() {
        val raw = "0a0a04e00400198506023f270305031a1480099b009d559e01a0479403000000000087e803"
        val sample = (decode(raw) as RingCaptureResult.Measurement).reading
        assertEquals(85, sample.beatsPerMinute)
        assertEquals(4, sample.sequence)
        assertEquals(234567L, sample.sessionId)
        assertEquals(1, sample.rawFlag)
        assertEquals(raw, sample.rawPacketHex)
    }

    @Test fun everyTruncationOfTargetIsRejectedOrUnrelated() {
        for (end in 0 until packet.length step 2)
            assertFalse("prefix $end", decode(packet.take(end)) is RingCaptureResult.Measurement)
    }

    @Test fun unknownFieldIsRejected() {
        assertTrue(decode(packet.replace("9d50", "ff50")) is RingCaptureResult.Rejected)
    }

    @Test fun repeatedFieldAndTrailingDataAreRejected() {
        assertTrue(decode(packet.replace("9e01", "9d01")) is RingCaptureResult.Rejected)
        assertTrue(decode(packet + "00") is RingCaptureResult.Rejected)
    }

    @Test fun unsignedValueAndSignedFlagStayDistinct() {
        val sample = (decode(packet.replace("9d50", "9dff").replace("9e01", "9eff")) as RingCaptureResult.Measurement).reading
        assertEquals(255, sample.beatsPerMinute)
        assertEquals(-1, sample.rawFlag)
        assertEquals("error_flag", sample.appResultStatus)
        assertNull(sample.appSessionMatch)
    }

    @Test fun zeroSequenceAndMalformedHexRejected() {
        assertTrue(decode(packet.replace("e00300", "e00000")) is RingCaptureResult.Rejected)
        assertTrue(decode("xx") is RingCaptureResult.Rejected)
        assertTrue(decode(packet + "0") is RingCaptureResult.Rejected)
    }

    @Test fun outgoingRequestIsNotAcceptedAsIncoming() {
        assertTrue(decode("0a0a04e0af001a80079b00a040e2010000000000") is RingCaptureResult.Rejected)
    }
}
