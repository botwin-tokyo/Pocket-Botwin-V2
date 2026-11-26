package com.pocketbotwin.adapter.ring

import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RingMetricDecoderTest {
    @Test fun privateOvernightReplayProducesMetricsWithoutAcks() {
        val path = System.getenv("POCKETBOTWIN_OVERNIGHT_CAPTURE")
        assumeTrue("Private captures are not committed", path != null)
        val batch = RingHistoryCodec.decode(File(requireNotNull(path)).readBytes())
        val results = batch.records.map { RingMetricDecoder.decode(it.feature, it.body) }
        println("Private replay metric counts: " + results.flatMap { it.records }.groupingBy { it.feature }.eachCount())
        println("Private replay issue counts: " + results.flatMap { it.issues }.groupingBy { it }.eachCount())
        println("Private replay value ranges: " + results.flatMap { it.records }.flatMap { it.values }.groupBy { it.name }.mapValues { (_, v) -> "${v.minOf { it.value }}..${v.maxOf { it.value }}" })
        assertTrue(results.flatMap { it.records }.isNotEmpty())
        assertEquals(results, batch.records.map { RingMetricDecoder.decode(it.feature, it.body) })
        assertTrue(results.flatMap { it.records }.flatMap { it.values }.all { it.value.isFinite() })
    }
    private fun le(n: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
    private fun f(n: Float) = le(n.toRawBits())
    private fun header() = byteArrayOf(1) + le(100) + byteArrayOf(2) + le(220) + byteArrayOf(3) + le(-14400000)
    private fun block(tag: Int, body: ByteArray) = byteArrayOf(tag.toByte()) + le(body.size) + body

    @Test fun respirationPreservesEveryBinAndOffsetWithExperimentalUnit() {
        val body = header() + block(0x10, f(14.5f) + le(100) + le(159) + f(15f) + le(160) + le(219))
        val result = RingMetricDecoder.decode(0x95, body)
        assertTrue(result.issues.isEmpty()); assertEquals(2, result.records.size)
        assertEquals(-14400, result.records.first().offsetSeconds)
        assertEquals(14.5, result.records.first().values.single().value, 0.0)
        assertTrue(result.records.first().values.single().qualified)
        assertEquals("breaths/min", result.records.first().values.single().unit)
        assertEquals("experimental_ring_bin", result.records.first().values.single().statistic)
        assertEquals(60000L, result.records[1].startTimeMillis - result.records[0].startTimeMillis)
    }
    @Test fun hrvRejectsNonFiniteWhilePreservingSiblingField() {
        val result = RingMetricDecoder.decode(0x96, header() + block(0x10, f(Float.NaN) + f(42f) + le(100) + le(159)))
        assertEquals("rmssd", result.records.single().values.single().name)
        assertEquals("ms", result.records.single().values.single().unit)
        assertTrue(result.records.single().values.single().qualified)
        assertTrue(result.issues.any { it.contains("sdnn") })
    }
    @Test fun nonpositivePhysiologicalBinsRemainDiagnostic() {
        val result = RingMetricDecoder.decode(0x96, header() + block(0x10, f(0f) + f(-1f) + le(100) + le(159)))
        assertEquals(listOf(0.0, -1.0), result.records.single().values.map { it.value })
        assertTrue(result.records.single().values.none { it.qualified })
    }
    @Test fun scalarStressQualifiesOnlyEstablishedScoreDomainWithoutClamping() {
        for(score in listOf(0, 76, 100, 101, 255)) {
            val result = RingMetricDecoder.decode(0x13, header() + byteArrayOf(0x60, score.toByte()))
            val record = result.records.single()
            val v = record.values.single()
            assertEquals(score.toDouble(), v.value, 0.0)
            assertEquals(score <= 100, v.qualified)
            assertEquals("record_summary", v.statistic)
            assertEquals(1L, record.flags["algorithm"])
        }
    }
    @Test fun stressReadsAllSixByteBinsAndRetainsQualityFlags() {
        // Bins before start metadata intentionally ensure field ordering doesn't change timestamps.
        val body = block(0x62, byteArrayOf(0, 20, 25, 15, 1, 2, 1, 30, 35, 25, 3, 4)) + header()
        val result = RingMetricDecoder.decode(0x13, body)
        assertEquals(2, result.records.size)
        assertEquals(3L, result.records[1].flags["flag"])
        assertEquals(4L, result.records[1].flags["level"])
        assertEquals(59000L, result.records[0].endTimeMillis - result.records[0].startTimeMillis)
        assertTrue(result.records.flatMap { it.values }.none { it.qualified })
    }
    @Test fun malformedLengthsUnknownTagsAndDuplicatesAreAtomic() {
        val good = header() + block(0x10, f(15f) + le(100) + le(159))
        val bad = listOf(good.copyOf(good.size - 1), good + byteArrayOf(0x7f), good + byteArrayOf(1) + le(100), header() + block(0x10, ByteArray(13)))
        bad.forEach { val result = RingMetricDecoder.decode(0x95, it); assertTrue(result.records.isEmpty()); assertTrue(result.issues.isNotEmpty()) }
    }
    @Test fun temperatureSentinelsDoNotBecomeZeroAndAuxiliaryHrIsSeparate() {
        val temp = le(100) + le(159) + le(-1) + f(24f)
        val hr = le(100) + le(159) + byteArrayOf(72, 0x20, 3)
        val result = RingMetricDecoder.decode(0xe1, header() + block(0xa5, temp) + block(0xa6, hr))
        assertEquals(2, result.records.size)
        assertEquals("ambient_temperature", result.records[0].values.single().name)
        val reading = result.records[1].values.first()
        assertEquals("heart_rate", reading.name); assertEquals("bpm", reading.unit); assertTrue(reading.qualified)
    }
    @Test fun stepsRemainRecordCountsAndMissingTimeIsRejected() {
        val values = byteArrayOf(0x10) + le(120) + byteArrayOf(0x14) + le(20) + byteArrayOf(0x15) + le(100)
        val result = RingMetricDecoder.decode(7, header() + values)
        assertEquals(listOf(120.0, 20.0, 100.0), result.records.single().values.map { it.value })
        assertTrue(result.records.single().values.all { it.unit == "count" && it.statistic == "record_count" })
        assertTrue(RingMetricDecoder.decode(7, values).records.isEmpty())
    }
    @Test fun sentinelTimesAndInvalidOffsetsDoNotProduceRecords() {
        val bins = block(0x10, f(15f) + le(-1) + le(159))
        assertTrue(RingMetricDecoder.decode(0x95, header() + bins).records.isEmpty())
        val badOffset = byteArrayOf(3) + le(1) + bins
        assertTrue(RingMetricDecoder.decode(0x95, badOffset).records.isEmpty())
        assertTrue(RingMetricDecoder.decode(0xe2, header()).issues.single().contains("Unsupported"))
    }
    @Test fun negativeAmbientTemperatureIsNotAnIntegerSentinel() {
        val result = RingMetricDecoder.decode(0xe1, header() + block(0xa5, le(100) + le(159) + f(32f) + f(-1f)))
        assertEquals(-1.0, result.records.single().values.last().value, 0.0)
    }
    @Test fun archivedHeartRateBinsPreserveMinMaxAndRejectMissingBpm() {
        val result = RingMetricDecoder.decode(0x0a, header() + block(0x24, byteArrayOf(0, 72, 70, 74, 1, 0, 0, 0)))
        assertEquals(1, result.records.size)
        assertEquals(listOf(72.0, 70.0, 74.0), result.records.single().values.map { it.value })
        assertTrue(result.records.single().values.all { it.qualified && it.unit == "bpm" })
        assertTrue(RingMetricDecoder.decode(0x0a, header() + block(0x24, ByteArray(304))).records.isEmpty())
    }
}
