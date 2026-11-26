package com.pocketbotwin.app

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Requires privately provisioned real object-temperature arrays: float32 little-endian, no header. */
class NativeTemperatureReplayDeviceTest {
    @Test fun replayPrivateTemperatureSessionsIsDeterministic() {
        assumeTrue(Build.SUPPORTED_ABIS.contains("arm64-v8a"))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val fixtures=File(context.noBackupFilesDir,"native-health-fixtures").listFiles().orEmpty().filter { it.extension=="temperature" }
        assertTrue("Provision real .temperature fixtures",fixtures.isNotEmpty())
        var valid=0
        fixtures.forEach { fixture ->
            require(fixture.length() in 4..6000 && fixture.length()%4==0L)
            val buffer=ByteBuffer.wrap(fixture.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            val values=FloatArray(buffer.remaining()/4){buffer.float}
            val first=NativeTemperatureProcessor.process(context,values)
            val second=NativeTemperatureProcessor.process(context,values)
            assertEquals(values.size,first.samples.size)
            assertEquals(first.samples,second.samples)
            assertEquals(first.session.n,second.session.n)
            assertEquals(first.session.t_m1,second.session.t_m1,0f)
            assertEquals(first.session.t_m2,second.session.t_m2,0f)
            assertTrue(first.session.n in 0..values.size)
            assertTrue(first.samples.filterNotNull().all { it.isFinite() })
            valid+=first.samples.count { it!=null }
        }
        assertTrue("Real fixtures must produce valid processed samples",valid>0)
    }
    @Test fun realE1BodiesProduceValidatedAlignedObservations() {
        assumeTrue(Build.SUPPORTED_ABIS.contains("arm64-v8a"))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val fixtures=File(context.noBackupFilesDir,"native-health-fixtures").listFiles().orEmpty().filter { it.extension=="e1" }
        assertTrue("Provision original real .e1 body fixtures",fixtures.isNotEmpty())
        fixtures.forEach { fixture ->
            val body=fixture.readBytes()
            val decoded=com.pocketbotwin.adapter.ring.RingMetricDecoder.decode(0xe1,body)
            assertEquals(listOf("Missing/invalid bin time or values"),decoded.issues)
            val qualifiedRecords=NativeTemperatureMetrics.decodeRecords(body)
            val bins=decoded.records.filter { bin -> bin.values.any { it.name=="skin_temperature" } }
            assertTrue(bins.isNotEmpty())
            val digest=java.security.MessageDigest.getInstance("SHA-256").digest(body).joinToString(""){"%02x".format(it)}
            val observations=NativeTemperatureMetrics.observations(context,qualifiedRecords,digest,"private-ring-fixture")
            assertTrue("Real E1 body must produce chartable processed outputs",observations.isNotEmpty())
            val processed=NativeTemperatureProcessor.process(context,bins.map { bin -> bin.values.single { it.name=="skin_temperature" }.value.toFloat() }.toFloatArray())
            val expected=bins.mapIndexedNotNull { index,bin -> processed.samples[index]?.takeIf { it in 10f..50f }?.let { value -> Triple(bin.startTimeMillis,bin.endTimeMillis,value.toDouble()) } }
            assertEquals(expected,observations.map { Triple(it.start,it.end,it.value) })
            observations.forEach { observation ->
                observation.validate()
                assertEquals("skin_temperature_processed",observation.kind)
                assertEquals("C",observation.unit)
                assertEquals(digest,observation.rawDigest)
                assertEquals(NativeTemperatureProcessor.ALGORITHM,observation.decoderVersion)
                assertTrue(observation.qualification.contains("Experimental"))
            }
            val unknownTracking=decoded.records.map { it.copy(flags=it.flags-"tracked_by") }
            try {
                NativeTemperatureMetrics.observations(context,unknownTracking,digest,"private-ring-fixture")
                fail("Unknown tracking mode must not reach the native processor")
            } catch (_:IllegalArgumentException) { }
        }
    }
}
