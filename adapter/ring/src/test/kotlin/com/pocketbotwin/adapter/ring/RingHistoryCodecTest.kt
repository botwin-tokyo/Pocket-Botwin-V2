package com.pocketbotwin.adapter.ring

import org.junit.Test
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File

class RingHistoryCodecTest {
    @Test fun automaticExerciseEnvelopeIsRetainedWithoutInventingMetrics() {
        val body=byteArrayOf(1,2,3,4)
        val batch=byteArrayOf(0x82.toByte(),2,0x0c,0)+le(body.size)+body+byteArrayOf(5,2,7,1)
        val decoded=RingHistoryCodec.decode(batch)
        assertEquals(0x0c,decoded.records.single().feature)
        assertArrayEquals(body,decoded.records.single().body)
        assertTrue(decoded.lastChunk==true)
        try {RingHistoryCodec.decode(batch.copyOf(batch.size-1));fail("truncation accepted")}catch(_:IllegalArgumentException){}
    }
    @Test fun oxygenAndTemperatureRecordsDoNotHideFollowingGroups() {
        val batch=byteArrayOf(0x82.toByte(),3,0xe2.toByte(),1)+le(3)+byteArrayOf(7,8,9,0)+le(1)+byteArrayOf(4,0xe1.toByte(),0)+le(2)+byteArrayOf(5,6,5,2,7,1)
        val decoded=RingHistoryCodec.decode(batch)
        assertEquals(listOf(0xe2,0xe1,5),decoded.features);assertEquals(true,decoded.lastChunk)
        for(n in listOf(1,3,6))try{RingHistoryCodec.decode(batch.copyOf(batch.size-n));fail("Truncated record accepted")}catch(_:IllegalArgumentException){}
        val excessive=byteArrayOf(0x82.toByte(),1,0xe2.toByte(),0)+le(Int.MAX_VALUE)
        try{RingHistoryCodec.decode(excessive);fail("Unbounded oxygen record accepted")}catch(_:IllegalArgumentException){}
    }
    @Test fun privateOvernightCaptureRetainsBothSleepRecords() {
        val path=System.getenv("POCKETBOTWIN_OVERNIGHT_CAPTURE")
        assumeTrue("Private overnight capture is not committed",path!=null)
        val decoded=RingHistoryCodec.decode(File(requireNotNull(path)).readBytes())
        assertEquals(2,decoded.summaries.size);assertEquals(2,decoded.rawSleep.size)
        assertTrue(decoded.features.contains(0xe2));assertEquals(true,decoded.lastChunk)
        val ids=decoded.summaries.map{RingHistoryCodec.uuid(it.first.uuidHex!!.chunked(2).map{it.toInt(16).toByte()}.toByteArray())}.toSet()
        assertEquals(ids,decoded.rawSleep.map{it.sleepId}.toSet())
        assertTrue(decoded.rawSleep.all{it.version==2 && it.bins.isNotEmpty()})
    }
    private fun le(n:Int)=ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
    @Test fun requestUsesObservedDeviceInfoShapeAndIncomingAckSequence() {
        val request=RingHistoryCodec.request(0x1234,1)
        assertEquals("0a0a03e03412051901000200000304330401000000050000000006000000000701",hex(request))
        val ack=RingHistoryCodec.acceptSync(0xabcd,2)
        assertTrue(hex(ack).startsWith("0a0a4203e0cdab04020101"))
        val peer=RingHistoryCodec.control(RingHistoryCodec.acceptRequest(7,3).copyOfRange(2,37))!!
        assertEquals(7,peer.sequence);assertEquals(true,peer.success);assertEquals(3L,peer.cursor)
    }
    @Test fun summariesAndRawIntervalsRemainStructurallyBounded() {
        val summary=byteArrayOf(1)+le(1)+byteArrayOf(2)+le(1801)+byteArrayOf(3)+le(-14400000)+
            byteArrayOf(5)+le(1801)+byteArrayOf(0x50)+le(java.lang.Float.floatToIntBits(90f))+
            byteArrayOf(0x51,1,0x57)+le(0)+byteArrayOf(0x58)+le(0)+byteArrayOf(0x59)+le(0)+byteArrayOf(0x75)+ByteArray(16)
        val batch=byteArrayOf(0x82.toByte(),2,0xe0.toByte(),9,0,0x10,0)+summary
        val result=RingHistoryCodec.decode(batch)
        assertEquals(9,result.sequence);assertEquals(1,result.summaries.size);assertEquals(-14400000,result.summaries.single().first.offsetRaw)
        val bins=le(-1)+byteArrayOf(1,255.toByte(),255.toByte(),255.toByte())
        val raw=byteArrayOf(0x53)+ByteArray(16)+byteArrayOf(0x75)+ByteArray(16)+byteArrayOf(0xad.toByte(),1)+le(bins.size)+bins
        val decoded=RingHistoryCodec.rawSleep(raw)
        assertEquals(4294967295L,decoded.bins.single().motion.single())
        assertEquals(listOf(1,255,-1),decoded.bins.single().intervals.single())
        assertEquals("00000000-0000-0000-0000-000000000000",decoded.sleepId)
        try{RingHistoryCodec.rawSleep(raw.copyOf(raw.size-1));fail()}catch(_:IllegalArgumentException){}
        try{RingHistoryCodec.decode(batch+byteArrayOf(0));fail()}catch(_:IllegalArgumentException){}
    }
    @Test fun privateRealCaptureReplayWhenSupplied() {
        val path=System.getenv("POCKETBOTWIN_HISTORY_FIXTURES")
        assumeTrue("Private captures are optional and never committed",path!=null)
        val files=File(requireNotNull(path)).listFiles()!!.filter{it.extension=="bin"}
        assertEquals(9,files.size)
        files.forEach {val batch=RingHistoryCodec.decode(it.readBytes());assertNotNull(batch.sequence);assertTrue(batch.summaries.isEmpty());assertTrue(batch.rawSleep.isEmpty());assertEquals(true,batch.lastChunk)}
    }
}
