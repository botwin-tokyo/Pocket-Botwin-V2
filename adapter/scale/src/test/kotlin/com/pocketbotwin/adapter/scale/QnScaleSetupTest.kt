package com.pocketbotwin.adapter.scale

import org.junit.Assert.*
import org.junit.Test

class QnScaleSetupTest {
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun qualificationRequiresIdentityFlagsAndChecksum() {
        val hello = ScaleFrameCodec.encode(0x12, 255, 6, 5, 4, 3, 2, 1, 3, 3, 5, 0, 0, 5, 7)
        assertTrue(QnScaleSetup.qualifiesHello(hello, "01:02:03:04:05:06"))
        assertFalse(QnScaleSetup.qualifiesHello(hello, "01:02:03:04:05:07"))
        assertFalse(QnScaleSetup.qualifiesHello(hello, "invalid"))
        assertFalse(QnScaleSetup.qualifiesHello(hello.copyOf().also { it[10] = 0 }, "01:02:03:04:05:06"))
        assertTrue(QnScaleSetup.isProfileAcknowledgment(ScaleFrameCodec.encode(0x14, 255, 0, 0, 1, 0, 0, 0, 0), 255))
        assertTrue(QnScaleSetup.isProfileAcknowledgment(ScaleFrameCodec.encode(0x14, 255, 0, 0, 0, 0, 0, 0, 0), 255))
        assertFalse(QnScaleSetup.isProfileAcknowledgment(ScaleFrameCodec.encode(0x14, 254, 0, 0, 0, 0, 0, 0, 0), 255))
        for(count in 0..255) {
            val changed=ScaleFrameCodec.encode(0x12,255,6,5,4,3,2,1,3,3,5,0,count,5,7)
            assertTrue(QnScaleSetup.qualifiesHello(changed,"01:02:03:04:05:06"))
        }
    }

    @Test fun advertisementStatusChangeDoesNotHideTheSameScale() {
        val address="01:02:03:04:05:06"
        for(status in listOf(0,1,2,255)) {
            val data=byteArrayOf(8,0xa1.toByte(),0,0,status.toByte(),6,5,4,3,2,1)
            assertTrue(QnScaleSetup.matchesAdvertisement(0xffff,data,address))
            assertFalse(QnScaleSetup.matchesAdvertisement(0xffff,data,"01:02:03:04:05:07"))
            assertFalse(QnScaleSetup.matchesAdvertisement(0xffff,data.copyOf().also {it[1]=0xa2.toByte()},address))
            assertFalse(QnScaleSetup.matchesAdvertisement(0x1234,data,address))
        }
    }

    @Test fun syntheticProfileIsParameterizedAndChecksummed() {
        assertArrayEquals(hex("1309070110b4200109"), QnScaleSetup.profile(7,
            QnScaleSetup.Unit.KILOGRAM, 180, 32, QnScaleSetup.ProfileSex.SDK_OTHER_SEX))
    }

    @Test fun timeUsesExplicitEpochAndLittleEndian() {
        val frame = QnScaleSetup.time(7, (946656000L + 0x12345678) * 1000, QnScaleSetup.TimeOrigin.LEGACY_EAST_EIGHT)
        assertArrayEquals(hex("2008077856341243"), frame)
        assertTrue(QnScaleSetup.isTimeAcknowledgment(hex("210407012d"), 7))
        assertFalse(QnScaleSetup.isTimeAcknowledgment(hex("210407012c"), 7))
        assertFalse(QnScaleSetup.isTimeAcknowledgment(hex("210407012d"), 8))
    }

    @Test fun syntheticObservedLayoutReplaysMeasurementPhases() {
        val session = ScaleProtocolSession(ScaleProtocolConfig(ScaleProtocolFamily.MAIN))
        // Same observed flags/layout, synthetic identity and measurement values.
        val hello = ScaleFrameCodec.encode(0x12, 7, 1, 2, 3, 4, 5, 6, 3, 3, 5, 0, 0, 5, 7)
        assertEquals(100, (session.accept(hello, 0) as ScaleProtocolEvent.Hello).weightDivisor)
        fun weight(phase: Int) = ScaleFrameCodec.encode(0x10, 7, 0x1b, 0x58, phase, 1, 244, 1, 234)
        session.accept(weight(0), 0)
        val measuring = session.accept(weight(17), 3000) as ScaleProtocolEvent.Weight
        assertFalse(measuring.complete)
        val stable = session.accept(weight(1), 5000) as ScaleProtocolEvent.Weight
        assertEquals(70.0, stable.kilograms, 0.001)
        assertEquals(500, stable.resistance50)
        assertEquals(490, stable.resistance500)
        assertTrue(stable.compositionTimingSatisfied)
        assertTrue(stable.complete)
    }
}
