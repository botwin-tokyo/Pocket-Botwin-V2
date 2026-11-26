package com.pocketbotwin.adapter.ring

import org.junit.Assert.*
import org.junit.Test

class RingRecoveryProtocolTest {
    private fun bytes(hex:String)=hex.chunked(2).map {it.toInt(16).toByte()}.toByteArray()
    @Test fun chargingAndUnknownCaseAreNotInvented() {
        val report=RingStatusDecoder.battery(bytes("0b0b020601056407ff08ff"))!!
        assertEquals(100,report.percent);assertEquals(true,report.charging)
        assertNull(report.casePercent);assertNull(report.caseCharging)
        assertNull(RingStatusDecoder.battery(bytes("0b0b020601056407ff08")))
        assertNull(RingStatusDecoder.battery(bytes("0b0b0205010564")))
    }
    @Test fun firstWatchInfoFieldIsFirmware() {
        assertEquals("Q50XWWU2AZA4",RingStatusDecoder.firmware(bytes("010141010c5135305857575532415a413402")))
        assertNull(RingStatusDecoder.firmware(bytes("010141010c51")))
    }
    @Test fun negativeAcknowledgmentIsNotASilentTimeoutOrBpm() {
        val result=RingCaptureDecoder.decodePacket("0a0a44e03f011985060249270305031a1080079a00a0ead66858a101000087e803")
        assertTrue(result is RingPacketResult.Acknowledgment)
        val ack=result as RingPacketResult.Acknowledgment
        assertFalse(ack.accepted);assertEquals(1000,ack.protocolVersion);assertEquals(1792484628202L,ack.session)
    }
    @Test fun initializationHasExplicitClockAndSignedZoneWithoutTrailingBytes() {
        val expected=bytes("010183014f000200030a31373932343834363238040140380501")
        assertArrayEquals(expected,RingSetupProtocol.initialize(1792484628202L,-14400,true))
    }
    @Test fun initializationMatchesSamsungCapturedFrame558ByteForByte() {
        assertArrayEquals(bytes("010183014f000200030a31373932303538343033040140380501"),
            RingSetupProtocol.initialize(1792058403000L,-14400,true))
    }
}
