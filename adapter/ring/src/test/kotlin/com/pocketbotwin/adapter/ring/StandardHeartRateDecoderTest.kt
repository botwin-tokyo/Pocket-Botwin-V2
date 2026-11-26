package com.pocketbotwin.adapter.ring

import org.junit.Assert.*
import org.junit.Test

class StandardHeartRateDecoderTest {
    @Test fun unsigned8AndContact() {val v=StandardHeartRateDecoder.decode(byteArrayOf(6,200.toByte()));assertEquals(200,v.bpm);assertEquals(true,v.contact);assertTrue(v.conformant)}
    @Test fun sixteenEnergyAndRr() {val v=StandardHeartRateDecoder.decode(byteArrayOf(25,44,1,10,0,0,4));assertEquals(300,v.bpm);assertEquals(10,v.energyKj);assertEquals(listOf(1024),v.rrTicks);assertTrue(v.conformant)}
    @Test fun unexplainedTrailingBytesAreNotRr() {val v=StandardHeartRateDecoder.decode(byteArrayOf(6,74,0,0,0,0));assertFalse(v.conformant);assertEquals("00000000",v.trailingHex);assertTrue(v.rrTicks.isEmpty())}
    @Test fun truncationIsRejected() {listOf(byteArrayOf(),byteArrayOf(1,20),byteArrayOf(16,70),byteArrayOf(16,70,1)).forEach {assertFalse(StandardHeartRateDecoder.decode(it).conformant)}}
    @Test fun unsupportedFlagsAndZeroAreRejected() {listOf(byteArrayOf(32,70),byteArrayOf(2,70),byteArrayOf(0,0)).forEach {assertFalse(StandardHeartRateDecoder.decode(it).conformant)}}
    @Test fun retryBudgetIsBoundedAndCanReset() {val b=RingRetryBudget();assertEquals(listOf(2000L,5000L,15000L,30000L,60000L),List(5){b.nextDelayMillis()});assertNull(b.nextDelayMillis());b.stable();assertEquals(2000L,b.nextDelayMillis())}
}
