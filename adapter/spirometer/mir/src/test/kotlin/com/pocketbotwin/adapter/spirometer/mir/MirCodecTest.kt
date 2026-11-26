package com.pocketbotwin.adapter.spirometer.mir

import org.junit.Assert.*
import org.junit.Test

class MirCodecTest {
    @Test fun commandGoldenVectorsAndTurbineSelection() {
        assertEquals("00B6000000000000000000000000000000B6",MirCodec.hex(MirCodec.queryFeatures()))
        assertEquals("0018FFFF0100000000000000000019000030",MirCodec.hex(MirCodec.startFvcPlus(MirTurbine.REUSABLE)))
        assertEquals("0018FFFF0100000000000000000019010031",MirCodec.hex(MirCodec.startFvcPlus(MirTurbine.DISPOSABLE)))
        assertEquals("001BFFFF010000000000000000000000001A",MirCodec.hex(MirCodec.stop()))
    }
    @Test fun modelAdvertisementDoesNotTreatOxiOrOtherFamiliesAsG1() {
        val candidate=MirCodec.candidate("fixture","SM-005TEST001",-55)!!
        assertEquals("TEST001",candidate.serial);assertEquals("5",candidate.protocol)
        assertNull(MirCodec.candidate("fixture","SE-007TEST001",-55))
        assertNull(MirCodec.candidate("fixture","SM-005",-55))
        assertNull(MirCodec.candidate("fixture","Some spirometer",-55))
    }
    @Test fun capabilityGateHonorsDisabledAndInvalidFeatureWords() {
        assertTrue(MirCodec.featureEnabled(frame(0xb6,words=mapOf(7 to 1))))
        assertFalse(MirCodec.featureEnabled(frame(0xb6,words=mapOf(7 to 0))))
        assertFalse(MirCodec.featureEnabled(frame(0xb6,words=mapOf(7 to 0x8001))))
        assertThrows(IllegalArgumentException::class.java){MirCodec.featureEnabled(ByteArray(18))}
    }
    @Test fun fragmentedAndCoalescedFramesAreReassembledAndCorruptionReported() {
        val faults=mutableListOf<String>();val assembler=MirFrameAssembler(faults::add)
        val first=frame(0x31);val second=frame(0x32)
        assertTrue(assembler.append(first.copyOfRange(0,7)).isEmpty())
        val frames=assembler.append(first.copyOfRange(7,18)+second)
        assertEquals(2,frames.size);assertArrayEquals(first,frames[0]);assertArrayEquals(second,frames[1]);assertTrue(faults.isEmpty())
        assembler.append(byteArrayOf(1,2,3)+first);assertTrue(faults.isNotEmpty())
        assembler.append(byteArrayOf(7));assembler.finish();assertTrue(faults.any {it.contains("Truncated")})
    }
    @Test fun resultScalingIsDeviceReportedAndTerminalRequired() {
        val decoder=MirTrialDecoder(30,1000,"test")
        decoder.acceptNotification(frame(0x18,seq=1,length=6,words=mapOf(5 to 120,7 to 220,9 to -150)),1010)
        decoder.acceptNotification(frame(0x31,words=mapOf(5 to 480,7 to 310,9 to 800,11 to 170,13 to 240,15 to 950)),1020)
        decoder.acceptNotification(frame(0x32,words=mapOf(5 to 646,7 to 470)),1030)
        assertFalse(decoder.snapshot().complete)
        val result=decoder.acceptNotification(frame(0xd3,seq=65535,length=4,words=mapOf(5 to 100,7 to 200)),1040)
        assertTrue(result.complete);assertEquals(4.8,result.metrics.getValue("fvc"),0.00001)
        assertEquals(480.0,result.metrics.getValue("pef"),0.00001)
        assertEquals(64.6,result.metrics.getValue("fev1_fvc"),0.00001)
        assertEquals(2.4,result.metrics.getValue("fef2575"),0.00001)
        assertEquals(0.1,result.volumeTime.first().x,0.00001)
        assertTrue(result.flowVolume.any {it.y<0});assertEquals(4,result.rawPackets.size)
        decoder.interrupt(1050,"stop");assertTrue(decoder.snapshot().complete)
    }
    @Test fun duplicatesDoNotDoubleSamplesAndGapsNeverBecomeCompletedCurves() {
        val decoder=MirTrialDecoder(30,1000,"test")
        val sample=frame(0x18,seq=1,length=2,words=mapOf(5 to 100))
        decoder.acceptNotification(sample,1010);decoder.acceptNotification(sample,1020)
        assertEquals(1,decoder.snapshot().flowVolume.size);assertEquals(2,decoder.snapshot().rawPackets.size)
        decoder.acceptNotification(frame(0x18,seq=3,length=2,words=mapOf(5 to 200)),1030)
        decoder.acceptNotification(frame(0x31),1040);decoder.acceptNotification(frame(0x32),1050)
        val result=decoder.acceptNotification(frame(0xd3,seq=65535),1060)
        assertFalse(result.complete);assertTrue(result.flowVolume.isEmpty());assertTrue(result.warnings.any {it.contains("Missing")})
    }
    @Test fun invalidLengthAndPrematureStopRemainPartial() {
        val decoder=MirTrialDecoder(30,1000,"test")
        decoder.acceptNotification(frame(0x18,length=13),1010)
        decoder.interrupt(1020,"User stopped")
        assertFalse(decoder.snapshot().complete);assertTrue(decoder.snapshot().warnings.any {it.contains("payload length")})
        assertEquals(1020L,decoder.snapshot().endedAt)
    }
    private fun frame(op:Int,seq:Int=0,length:Int=0,words:Map<Int,Int> = emptyMap()):ByteArray=ByteArray(18).also {b->
        b[1]=op.toByte();b[2]=(seq shr 8).toByte();b[3]=seq.toByte();b[4]=length.toByte()
        words.forEach {(offset,value)->b[offset]=(value shr 8).toByte();b[offset+1]=value.toByte()}
        b[17]=MirCodec.checksum(b).toByte()
    }
}
