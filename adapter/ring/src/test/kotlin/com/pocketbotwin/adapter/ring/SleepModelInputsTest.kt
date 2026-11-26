package com.pocketbotwin.adapter.ring

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SleepModelInputsTest {
    /** Private exports and model tables are supplied locally, never committed. */
    @Test fun matchesIndependentlyReplayedPrivateHistoryTensors() {
        val location = System.getenv("POCKET_SLEEP_MODEL_FIXTURES")
        assumeTrue("Set POCKET_SLEEP_MODEL_FIXTURES to the private prepared fixtures", !location.isNullOrBlank())
        val root = File(location!!)
        assertTrue("Fixture directory is missing", root.isDirectory)
        val quantiles = File(root, "quantiles_db6_vertical.txt").readLines().map(String::toDouble)
        val records = root.listFiles()!!.filter { File(it, "bins.tsv").isFile }
        assertEquals("Expected the four independently replayed histories", 4, records.size)
        var epochs = 0
        records.forEach { record ->
            val bins = File(record, "bins.tsv").readLines().map { line ->
                val fields = line.split('\t')
                RingSleepBin(fields[0].split(',').map(String::toLong), fields[1].split(';').filter(String::isNotEmpty).map { it.split(',').map(String::toInt) })
            }
            val times = File(record, "parameters.txt").readLines().map(String::toLong)
            val result = SleepModelInputs.prepare(bins, times[0], times[1], quantiles)
            result.tensors.forEachIndexed { input, actual ->
                val bytes = File(record, "input$input.f32").readBytes()
                assertEquals("Tensor $input size", bytes.size / 4, actual.size)
                val expected = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                actual.forEachIndexed { index, value ->
                    assertEquals("Tensor $input element $index raw bits", expected.get(index).toRawBits(), value.toRawBits())
                }
            }
            assertTrue(result.invalid > 0)
            assertEquals(0, result.zeros)
            assertTrue(result.padded > 0)
            epochs += bins.size
        }
        assertEquals(1340, epochs)
    }

    @Test fun rejectsMissingIntervalHistoryInsteadOfFabricatingStages() {
        val quantiles = List(12000) { (it / 12).toDouble() }
        val empty = RingSleepBin(List(8) { 0L }, emptyList())
        try {
            SleepModelInputs.prepare(listOf(empty, empty), 0, 60000, quantiles)
            fail("Missing intervals must not produce classifier inputs")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsUnorderedQuantileTables() {
        val quantiles = List(12000) { -(it / 12).toDouble() }
        val bin = RingSleepBin(List(8) { 0L }, listOf(listOf(1, 25, 1000)))
        try {
            SleepModelInputs.prepare(listOf(bin, bin), 0, 60000, quantiles)
            fail("A malformed model table must fail before inference")
        } catch (_: IllegalArgumentException) { }
    }
    @Test fun rejectsAllInvalidIntervalsEvenWhenFallbackCoordinatesExist() {
        val quantiles=List(12000){(it/12).toDouble()}
        val bin=RingSleepBin(List(8){0L},listOf(listOf(1,255,-1)))
        try {SleepModelInputs.prepare(listOf(bin,bin),0,60000,quantiles);fail("Fallback values must not masquerade as observed intervals")}
        catch(_:IllegalArgumentException){}
    }
}
