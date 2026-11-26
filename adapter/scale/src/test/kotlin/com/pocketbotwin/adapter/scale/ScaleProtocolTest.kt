package com.pocketbotwin.adapter.scale

import org.junit.Assert.*
import org.junit.Test

class ScaleProtocolTest {
    private fun main() = ScaleProtocolSession(ScaleProtocolConfig(ScaleProtocolFamily.MAIN, 100))
    private fun weight(phase: Int, r50: Int = 500, r500: Int = 550) = ScaleFrameCodec.encode(
        0x10, 1, 0x1b, 0x77, phase, r50 shr 8, r50 and 255, r500 shr 8, r500 and 255)

    @Test fun checksumLengthAndUnsignedBytes() {
        val frame = ScaleFrameCodec.encode(0xff, 255, 254)
        assertArrayEquals(byteArrayOf(-1, 5, -1, -2, 1), frame)
        assertNull(ScaleFrameCodec.validationError(frame))
        assertNotNull(ScaleFrameCodec.validationError(frame.copyOf().also { it[1] = 4 }))
        assertNotNull(ScaleFrameCodec.validationError(frame.copyOf().also { it[4] = 0 }))
        assertNotNull(ScaleFrameCodec.validationError(byteArrayOf()))
        assertArrayEquals(byteArrayOf(31, 5, 1, 16, 53), ScaleFrameCodec.acknowledgment(1, 16))
    }

    @Test fun helloNegotiatesPrecisionAndMissingPrecisionRejects() {
        val session = ScaleProtocolSession(ScaleProtocolConfig(ScaleProtocolFamily.MAIN))
        assertTrue(session.accept(weight(0), 1000) is ScaleProtocolEvent.Rejected)
        val helloPayload = IntArray(12).also { it[0] = 7; it[8] = 1 }
        val hello = session.accept(ScaleFrameCodec.encode(0x12, *helloPayload), 1000) as ScaleProtocolEvent.Hello
        assertEquals(100, hello.weightDivisor)
        assertEquals(7, hello.deviceId)
        val result = session.accept(weight(0), 1000) as ScaleProtocolEvent.Weight
        assertEquals(70.31, result.kilograms, 0.00001)
        assertEquals(7031, result.rawWeight)
        assertFalse(result.stable)
    }

    @Test fun stableQualityAndDedupHaveExplicitMeasurementBoundary() {
        val session = main()
        session.accept(weight(0), 1000)
        val stable = session.accept(weight(1), 5500) as ScaleProtocolEvent.Weight
        assertTrue(stable.complete)
        assertTrue(stable.compositionTimingSatisfied)
        assertEquals(500, stable.resistance50)
        assertEquals(550, stable.resistance500)
        assertEquals(ScaleProtocolEvent.Duplicate, session.accept(weight(1), 5600))
        session.beginMeasurement()
        val next = session.accept(weight(1), 6000) as ScaleProtocolEvent.Weight
        assertFalse(next.compositionTimingSatisfied)
    }

    @Test fun categoryOneRequiresStableThenCompletion() {
        val session = ScaleProtocolSession(ScaleProtocolConfig(ScaleProtocolFamily.CATEGORY_1, 100))
        assertTrue(session.accept(weight(2), 1000) is ScaleProtocolEvent.Rejected)
        val stable = session.accept(weight(1), 1000) as ScaleProtocolEvent.Weight
        assertFalse(stable.complete)
        assertEquals(stable.resistance50, stable.resistance500)
        assertEquals(ScaleProtocolEvent.Duplicate, session.accept(weight(1), 1001))
        val complete = session.accept(weight(2), 1200) as ScaleProtocolEvent.Weight
        assertTrue(complete.complete)
        assertEquals(500, complete.resistance500)
    }

    @Test fun unqualifiedTransformAndMissingImpedanceAreRejected() {
        val session = ScaleProtocolSession(ScaleProtocolConfig(ScaleProtocolFamily.MAIN, 100,
            ScaleImpedanceEncoding.UNSUPPORTED_DEVICE_TRANSFORM))
        assertTrue(session.accept(weight(1), 1000) is ScaleProtocolEvent.Rejected)
        assertTrue(main().accept(ScaleFrameCodec.encode(0x10, 1, 0x1b, 0x77, 1), 1000) is ScaleProtocolEvent.Rejected)
        val invalid = main().accept(weight(1, 60000, 0), 1000) as ScaleProtocolEvent.Weight
        assertNull(invalid.resistance50)
        assertEquals(60000, invalid.rawResistance50)
        assertNull(invalid.resistance500)
    }

    @Test fun historyRequiresEpochPreservesTimeAndDeduplicates() {
        val frame = ScaleFrameCodec.encode(0x23, 1, 1, 1, 42, 0, 0, 0, 0x1b, 0x77, 1, 244, 2, 38)
        assertTrue(main().accept(frame, 100000) is ScaleProtocolEvent.Rejected)
        val session = ScaleProtocolSession(ScaleProtocolConfig(ScaleProtocolFamily.MAIN, 100, historyEpochSeconds = 0))
        val history = session.accept(frame, 100000) as ScaleProtocolEvent.History
        assertEquals(42000L, history.measuredAtMillis)
        assertEquals(42L, history.rawTimestamp)
        assertEquals(70.31, history.kilograms, 0.00001)
        assertEquals(1, history.recordIndex)
        assertEquals(ScaleProtocolEvent.Duplicate, session.accept(frame, 100000))
        assertTrue(ScaleProtocolSession(ScaleProtocolConfig(ScaleProtocolFamily.MAIN, 100, historyEpochSeconds = Long.MAX_VALUE))
            .accept(frame, 100000) is ScaleProtocolEvent.Rejected)
    }

    @Test fun arbitraryTruncatedAndMalformedFramesNeverThrow() {
        val session = main()
        val random = java.util.Random(834)
        repeat(2000) {
            val bytes = ByteArray(random.nextInt(260)).also(random::nextBytes)
            session.accept(bytes, 100000)
        }
        for (opcode in listOf(0x10, 0x12, 0x23)) for (length in 0..30) {
            session.accept(ScaleFrameCodec.encode(opcode, *IntArray(length)), 100000)
        }
    }
}
