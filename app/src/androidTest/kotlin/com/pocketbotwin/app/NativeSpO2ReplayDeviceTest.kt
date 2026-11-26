package com.pocketbotwin.app

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Private real fixtures are provisioned separately; no personal history or proprietary library in Git. */
class NativeSpO2ReplayDeviceTest {
    @Test fun replayPrivateRingHistoryIsDeterministicAndBounded() {
        assumeTrue("Private native pack requires ARM64", Build.SUPPORTED_ABIS.contains("arm64-v8a"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.noBackupFilesDir, "native-health-fixtures")
        val fixtures = directory.listFiles()?.filter { it.extension == "e2" }.orEmpty()
        assertTrue("Provision private real E2 body fixtures before this qualification test", fixtures.isNotEmpty())
        var validSamples = 0
        fixtures.forEach { fixture ->
            val first = NativeHealthAlgorithms.processSpO2(context, fixture.readBytes())
            val second = NativeHealthAlgorithms.processSpO2(context, fixture.readBytes())
            assertEquals(first, second)
            assertEquals(first.native.seconds.count { it.second > 0 }, first.validSecondCount)
            if (first.validSecondCount > 0) {
                val positives = first.native.seconds.map { it.second }.filter { it > 0 }
                assertEquals(positives.sum() / positives.size, first.meanPercent)
                assertEquals(positives.minOrNull(), first.minPercent)
                assertEquals(positives.maxOrNull(), first.maxPercent)
                assertTrue(first.minPercent!! <= first.meanPercent!! && first.meanPercent!! <= first.maxPercent!!)
            } else {
                assertNull(first.meanPercent)
                assertNull(first.minPercent)
                assertNull(first.maxPercent)
            }
            validSamples += first.validSecondCount
        }
        assertTrue("Fixtures must exercise native valid outputs, not only missing values", validSamples > 0)
    }
}
