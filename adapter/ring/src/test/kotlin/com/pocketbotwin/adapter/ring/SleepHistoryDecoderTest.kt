package com.pocketbotwin.adapter.ring

import org.junit.Test
import org.junit.Assert.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SleepHistoryDecoderTest {
    private fun chunk(flag:Int,number:Int,body:ByteArray)=ByteBuffer.allocate(6+body.size).order(ByteOrder.LITTLE_ENDIAN).put(0x3f).put((8+flag).toByte()).putInt(number).put(body).array()
    @Test fun reassemblesAndRejectsMissingOrDuplicateChunks() {
        val a=SleepHistoryAssembler()
        assertNull(a.accept(chunk(0,0,byteArrayOf(1,2)),0))
        assertArrayEquals(byteArrayOf(1,2,3),a.accept(chunk(2,1,byteArrayOf(3)),10))
        assertNull(a.accept(chunk(0,0,byteArrayOf(1)),20))
        try {a.accept(chunk(2,2,byteArrayOf(3)),21);fail()}catch(_:IllegalArgumentException){}
        try {a.accept(chunk(2,1,byteArrayOf(3)),22);fail()}catch(_:IllegalArgumentException){}
    }
    @Test fun timeoutAndQuotaReleaseAssembly() {
        val a=SleepHistoryAssembler(maxBytes=2,timeoutMillis=5)
        a.accept(chunk(0,0,byteArrayOf(1)),0)
        try{a.accept(chunk(2,1,byteArrayOf(2)),6);fail()}catch(_:IllegalArgumentException){}
        a.accept(chunk(0,0,byteArrayOf(1)),10)
        try{a.accept(chunk(2,1,byteArrayOf(2,3)),11);fail()}catch(_:IllegalArgumentException){}
        assertNull(a.accept(chunk(0,0,byteArrayOf(1)),20))
    }
    @Test fun unsigned1990TimestampAndRawOffsetPreserved() {
        val data=ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN).put(1).putInt(1).put(3).putInt(-18000).put(0x57).putInt(30).put(0x51).put(0xff.toByte()).array()
        val r=SleepHistoryDecoder.summary(data)
        assertEquals(631152001000L,r.start);assertEquals(-18000,r.offsetRaw);assertEquals(30000L,r.latencyMillis);assertEquals(-1,r.hasSleepData)
        for(bad in listOf(byteArrayOf(1,0),byteArrayOf(0x7f))) {
            try{SleepHistoryDecoder.summary(bad);fail()}catch(_:IllegalArgumentException){}
        }
    }
}
