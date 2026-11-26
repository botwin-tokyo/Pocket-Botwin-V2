package com.pocketbotwin.adapter.ring

import org.junit.Test
import org.junit.Assert.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RingMetricEnvelopeTest {
    @Test fun preservesOpaqueBodiesForOfflineDecoders() {
        val payload=ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
            .put(0x82.toByte()).put(1).put(0xe2.toByte()).put(0).putInt(5).put(byteArrayOf(1,2,3,4,5)).array()
        val batch=RingHistoryCodec.decode(payload)
        assertEquals(0xe2,batch.records.single().feature)
        assertArrayEquals(byteArrayOf(1,2,3,4,5),batch.records.single().body)
        assertTrue(batch.summaries.isEmpty())
        assertTrue(batch.rawSleep.isEmpty())
    }
    @Test fun malformedEnvelopeNeverBecomesAnAcknowledgableBatch() {
        val payload=byteArrayOf(0x82.toByte(),1,0xe1.toByte(),0,2,0,0,0,1)
        try {RingHistoryCodec.decode(payload);fail("truncation accepted")}catch(_:IllegalArgumentException){}
    }
}
