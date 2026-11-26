package com.pocketbotwin.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class SpO2HistoryBodyTest {
    private fun fixture(): ByteArray = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN)
        .put(1).putInt(100).put(2).putInt(110).put(0x25).putShort(31301)
        .put(0xad.toByte()).putInt(13)
        .putInt(112).putShort(2).put(98).put(95).put(97).put(94)
        // Three extra bytes make the declared block invalid, useful for malformed-length tests.
        .put(0).put(0).put(0).array()

    @Test fun readsExactPackedChannelsAndDoesNotTrimToSummaryEnd() {
        val body = fixture().copyOf(28).also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(14, 10) }
        val decoded = SpO2HistoryBody.decode(body)
        assertEquals(31301, decoded.tag)
        assertEquals(listOf(SpO2ChannelSample(631152111000L, 98, 95), SpO2ChannelSample(631152112000L, 97, 94)), decoded.channels)
        assertTrue(decoded.channels.last().timeMillis > decoded.end)
    }

    @Test fun truncatedUnknownAndDuplicateFieldsFailClosed() {
        assertThrows(IllegalArgumentException::class.java) { SpO2HistoryBody.decode(fixture()) }
        assertThrows(IllegalArgumentException::class.java) { SpO2HistoryBody.decode(byteArrayOf(0x77)) }
        val header = ByteBuffer.allocate(15).order(ByteOrder.LITTLE_ENDIAN).put(1).putInt(100).put(1).putInt(100).put(2).putInt(110).array()
        assertThrows(IllegalArgumentException::class.java) { SpO2HistoryBody.decode(header) }
    }
}
