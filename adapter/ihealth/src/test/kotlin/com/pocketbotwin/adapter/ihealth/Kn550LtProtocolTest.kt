package com.pocketbotwin.adapter.ihealth

import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class Kn550LtProtocolTest {
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun rejected(block: () -> Unit) {
        try { block(); fail("Expected rejection") } catch (_: IllegalArgumentException) { }
    }
    private fun response(command: Int, payload: ByteArray): ByteArray {
        val prefix = byteArrayOf(0xa0.toByte(), (payload.size + 4).toByte(), 0, 5, 0xa1.toByte(), command.toByte()) + payload
        return prefix + byteArrayOf((prefix.drop(2).sumOf { it.toInt() and 255 } and 255).toByte())
    }

    @Test fun historyCountFrameMatchesObservedFraming() {
        assertArrayEquals(hex("b0070000a140010000e2"), Kn550LtProtocol.frame(0x40, byteArrayOf(1, 0, 0), 0))
        assertArrayEquals(hex("b0040002a16205"), Kn550LtProtocol.frame(0x62, sequence = 2))
    }
    @Test fun forbidsMeasurementEraseAndMalformedClockCommands() {
        for (command in listOf(0x47, 0x41, 0x20, 0xff)) rejected { Kn550LtProtocol.frame(command, sequence = 0) }
        rejected { Kn550LtProtocol.frame(0x40, byteArrayOf(2,0,0), 0) }
        rejected { Kn550LtProtocol.frame(0x21, ByteArray(6), 0) }
        rejected { Kn550LtProtocol.frame(0xfa, ByteArray(15), 0) }
        rejected { Kn550LtProtocol.frame(0x62, sequence = 256) }
    }
    @Test fun fragmentedAndCoalescedNotificationsHaveOneResultEach() {
        val count = hex("a0080005a14001010000e8")
        val clock = response(0x62, hex("1a0b190b1e2a"))
        val decoder = Kn550LtProtocol.Decoder()
        assertTrue(decoder.feed(count.copyOfRange(0, 1)).isEmpty())
        assertTrue(decoder.feed(count.copyOfRange(1, 7)).isEmpty())
        val results = decoder.feed(count.copyOfRange(7, count.size) + clock)
        assertEquals(listOf(0x40, 0x62), results.map { it.command })
        assertEquals(1, Kn550LtProtocol.memoryCount(results[0].payload))
        assertEquals(LocalDateTime.of(2026, 11, 25, 11, 30, 42), Kn550LtProtocol.decodeTime(results[1].payload))
        decoder.requireComplete()
    }
    @Test fun checksumsTruncationAndWrongDeviceFailClosed() {
        val decoder = Kn550LtProtocol.Decoder()
        val good = response(0x40, byteArrayOf(1, 1, 0, 0))
        val bad = good.copyOf().also { it[it.lastIndex] = 0 }
        rejected { decoder.feed(bad) }
        assertEquals(1, decoder.feed(good).size)
        rejected { decoder.feed(byteArrayOf(0xa0.toByte(), 1)) }
        decoder.feed(good.copyOfRange(0, 5))
        rejected { decoder.requireComplete() }
        decoder.reset()
        val other = good.copyOf().also { it[4] = 0xa2.toByte() }
        rejected { decoder.feed(other) }
        rejected { decoder.feed(ByteArray(8193)) }
    }
    @Test fun syntheticReadingPreservesUnsignedValuesAndFlags() {
        // Synthetic reading, not the owner's measurement: 118/77, pulse 73.
        val reading = Kn550LtProtocol.decodeHistory(hex("1a0b190b1e2a294d4900b1")).single()
        assertEquals(118, reading.systolicMmHg)
        assertEquals(77, reading.diastolicMmHg)
        assertEquals(73, reading.pulseBpm)
        assertEquals(1, reading.timeFlag)
        assertTrue(reading.bodyMovement); assertTrue(reading.cuffLoose); assertTrue(reading.irregularHeartbeat)
        assertEquals("2026-11-25 11:30:42", reading.rawTimestamp)
        assertEquals(LocalDateTime.of(2026,11,25,11,30,42), reading.deviceDateTime)
        val high = Kn550LtProtocol.decodeHistory(hex("1a0b190b1e2a8281820000")).single()
        assertEquals(259, high.systolicMmHg); assertEquals(129, high.diastolicMmHg); assertEquals(130, high.pulseBpm)
    }
    @Test fun invalidCalendarDateIsPreservedWithoutInventingTime() {
        val reading = Kn550LtProtocol.decodeHistory(hex("1a021f0b1e2a294d490001")).single()
        assertNull(reading.deviceDateTime)
        assertEquals("2026-02-31 11:30:42", reading.rawTimestamp)
        assertEquals("1a021f0b1e2a294d490001", reading.rawHex)
        rejected { Kn550LtProtocol.decodeHistory(ByteArray(12)) }
        rejected { Kn550LtProtocol.decodeHistory(ByteArray(11 * 241)) }
        rejected { Kn550LtProtocol.memoryCount(byteArrayOf(1)) }
        rejected { Kn550LtProtocol.memoryCount(byteArrayOf(1, 0xff.toByte(), 0xff.toByte())) }
    }
    @Test fun clockBytesRoundTripAndDoNotCarryTimezoneAssumptions() {
        val now = LocalDateTime.of(2026,11,25,11,59,58)
        assertArrayEquals(hex("1a0b190b3b3a"), Kn550LtProtocol.timePayload(now))
        assertEquals(now, Kn550LtProtocol.decodeTime(Kn550LtProtocol.timePayload(now)))
        assertEquals(now, Kn550LtProtocol.decodeClockResponse(Kn550LtProtocol.timePayload(now)+byteArrayOf(1)))
        assertNull(Kn550LtProtocol.decodeClockResponse(byteArrayOf(1,2,3)))
        assertNull(Kn550LtProtocol.decodeClockResponse(hex("1a021f0b1e2a00")))
        rejected { Kn550LtProtocol.timePayload(now.withYear(1999)) }
        rejected { Kn550LtProtocol.timePayload(now.withYear(2100)) }
    }
    @Test fun xxteaMatchesIndependentSyntheticVectorAndTruncatesKey() {
        val plain = ByteArray(16) { it.toByte() }
        val key = ByteArray(16) { it.toByte() }
        val cipher = hex("d572d0055ed1b40fd0bc84d2f84e0f6ff86ae2f7")
        assertArrayEquals(cipher, Xxtea.encrypt(plain, key))
        assertArrayEquals(plain, Xxtea.decrypt(cipher, key + byteArrayOf(9, 8, 7, 6)))
        rejected { Xxtea.decrypt(byteArrayOf(1,2,3), key) }
    }
    @Test fun modelHandshakeValidatesSyntheticProofBeforeResponding() {
        val challenge = hex("202122232425262728292a2b2c2d2e2f242c24a343dea2c5fdfcf0155276d9f2758021f0404142434445464748494a4b4c4d4e4f")
        val r1 = ByteArray(16) { it.toByte() }
        assertArrayEquals(hex("3f1cb058529207e57c254d1938dfe814b971fc90"), Kn550LtProtocol.challengeResponse(r1, challenge))
        rejected { Kn550LtProtocol.challengeResponse(ByteArray(16), challenge) }
        rejected { Kn550LtProtocol.challengeResponse(r1, challenge.copyOf(51)) }
    }
}
