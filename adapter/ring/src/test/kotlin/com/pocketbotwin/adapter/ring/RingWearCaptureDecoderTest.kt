package com.pocketbotwin.adapter.ring

import org.junit.Assert.*
import org.junit.Test

class RingWearCaptureDecoderTest {
    private val provenance = RingCaptureProvenance("b".repeat(64), 1, "1710000000.000000", "00:11:22:33:44:55")
    private fun decode(hex: String) = RingWearCaptureDecoder.decodeIncoming(hex, provenance)

    @Test fun observedStatesPreserveProvenanceAndUnknownTime() {
        for ((hex, expected) in listOf("0b0b343700" to false, "0b0b343701" to true)) {
            val state = (decode(hex) as RingWearCaptureResult.Report).state
            assertEquals(expected, state.isWorn)
            assertEquals(provenance, state.provenance)
            assertEquals(hex, state.rawPacketHex)
            assertNull(state.measurementTimeEpochMillis)
            assertEquals("uncorrected_capture_clock", state.clockStatus)
        }
    }

    @Test fun unknownByteDoesNotBecomeNotWorn() {
        val state = (decode("0b0b3437ff") as RingWearCaptureResult.Report).state
        assertNull(state.isWorn)
        assertEquals(255, state.rawState)
    }

    @Test fun exactShapeRequired() {
        for (raw in listOf("0b0b34", "0b0b3437", "0b0b343601", "0b0b34370100", "0b0b34370x"))
            assertTrue(raw, decode(raw) is RingWearCaptureResult.Rejected)
    }

    @Test fun unrelatedPacketIsNotWearState() {
        assertEquals(RingWearCaptureResult.NotWearState, decode("0a0a04"))
    }
}
