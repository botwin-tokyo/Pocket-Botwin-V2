package com.pocketbotwin.adapter.ring

import org.junit.Assert.*
import org.junit.Test

class IndependentRingProtocolTest {
    // Synthetic handshake fixture.
    private val phone = AlphaHandshakeConfiguration(1, 36, 0, 498, 980, 10,
        "SAMSUNG", "", "", "", "", "", "")
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun rejected(block: () -> Unit) { assertThrows(IllegalArgumentException::class.java, block) }

    @Test fun phoneHandshakeMatchesCapturedPublicLayout() {
        val expected = hex("a700010101012400f201d4030a") + "SAMSUNG".toByteArray(Charsets.US_ASCII) + ByteArray(147)
        assertArrayEquals(expected, IndependentRingProtocol.buildHandshake(phone))
        val parsed = IndependentRingProtocol.parseHandshake(expected)
        assertEquals(498, parsed.mtuSize)
        assertEquals(980, parsed.apduSize)
        assertEquals("SAMSUNG", parsed.manufacturer.textBeforeNull())
        assertEquals(0, parsed.authenticationCode)
        assertArrayEquals(expected, IndependentRingProtocol.encodeHandshake(parsed))
    }

    @Test fun fixedWidthOffsetsAreIndependentAndBounded() {
        val input = phone.copy(manufacturer = "M".repeat(32), friendlyName = "F".repeat(32),
            bluetoothAddressField = "B".repeat(6), deviceIdentifier = "D".repeat(16),
            productId = "P".repeat(16), peerId = "E".repeat(36), modelNumber = "N".repeat(16))
        val packet = IndependentRingProtocol.buildHandshake(input)
        for ((range, character) in listOf(13..44 to 'M', 45..76 to 'F', 77..82 to 'B',
            83..98 to 'D', 99..114 to 'P', 115..150 to 'E', 151..166 to 'N'))
            assertTrue(packet.sliceArray(range).all { it == character.code.toByte() })
    }

    @Test fun parserPreservesNonzeroPaddingAndUnsignedFields() {
        val packet = IndependentRingProtocol.buildHandshake(phone.copy(softwareVersion = 242, authenticationCode = 255, mtuSize = 65535))
        packet[21] = 0x7f // After SAMSUNG and its first NUL; observed ring can retain unrelated padding.
        val parsed = IndependentRingProtocol.parseHandshake(packet)
        assertEquals("SAMSUNG", parsed.manufacturer.textBeforeNull())
        assertEquals(242, parsed.softwareVersion)
        assertEquals(255, parsed.authenticationCode)
        assertEquals(65535, parsed.mtuSize)
        assertArrayEquals(packet, IndependentRingProtocol.encodeHandshake(parsed))
        parsed.manufacturer.bytes()[0] = 0 // Returned arrays do not mutate retained evidence.
        assertEquals("SAMSUNG", parsed.manufacturer.textBeforeNull())
    }

    @Test fun rejectsTruncationExtraBytesLengthMismatchAndVersion() {
        val packet = IndependentRingProtocol.buildHandshake(phone)
        for (length in 0 until 167) rejected { IndependentRingProtocol.parseHandshake(packet.copyOf(length)) }
        rejected { IndependentRingProtocol.parseHandshake(packet + 0) }
        rejected { IndependentRingProtocol.parseHandshake(packet.copyOf().also { it[0] = 0 }) }
        for (position in 2..4) rejected { IndependentRingProtocol.parseHandshake(packet.copyOf().also { it[position] = 2 }) }
    }

    @Test fun rejectsInvalidConfigurationWithoutSilentlyTruncating() {
        for (input in listOf(phone.copy(softwareVersion = 256), phone.copy(authenticationCode = -1),
            phone.copy(mtuSize = 65536), phone.copy(apduSize = -1), phone.copy(peerId = "x".repeat(37)),
            phone.copy(friendlyName = "name\u0000hidden"), phone.copy(modelNumber = "\u00e9")))
            rejected { IndependentRingProtocol.buildHandshake(input) }
        val parsed = IndependentRingProtocol.parseHandshake(IndependentRingProtocol.buildHandshake(phone))
        rejected { IndependentRingProtocol.encodeHandshake(parsed.copy(peerId = AlphaFixedField(ByteArray(35)))) }
    }

    @Test fun measurementMatchesObservedRequestWithoutIncomingHeaderOrLength() {
        assertArrayEquals(hex("0a0a04e0af001a80079b00a040e2010000000000"),
            IndependentRingProtocol.encodeHeartRateMeasurement(175, 123456L))
    }

    @Test fun stopUsesOnlyStaticStopSelectorWithSameSessionEncoding() {
        assertArrayEquals(hex("0a0a04e0ffff1a800a9b00a00100000000000000"),
            IndependentRingProtocol.encodeHeartRateStop(65535, 1))
    }

    @Test fun requestRejectsSequenceWrapAndNonpositiveSessions() {
        for (sequence in listOf(-1, 0, 65536)) rejected { IndependentRingProtocol.encodeHeartRateMeasurement(sequence, 1) }
        for (session in listOf(-1L, 0L)) rejected { IndependentRingProtocol.encodeHeartRateStop(1, session) }
        assertEquals(20, IndependentRingProtocol.encodeHeartRateMeasurement(1, Long.MAX_VALUE).size)
    }
}
