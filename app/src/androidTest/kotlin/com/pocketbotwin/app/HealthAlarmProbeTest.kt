package com.pocketbotwin.app

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.Assert.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Host can force idle after probe-start.json appears; this test never requests a sensor. */
class HealthAlarmProbeTest {
    @Test fun scheduledWakeReachesExistingOwner() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val clock=HealthAlarmClock(context)
        val latch=CountDownLatch(1)
        val due=SystemClock.elapsedRealtime()+30_000
        File(context.noBackupFilesDir,"alarm-probe-start.json").writeText("{\"dueElapsed\":$due}")
        try {
            clock.schedule("probe-$due",due,awakeFallback=false){
                File(context.noBackupFilesDir,"alarm-probe-result.json").writeText("{\"dueElapsed\":$due,\"deliveredElapsed\":${SystemClock.elapsedRealtime()}}")
                latch.countDown()
            }
            assertTrue("Alarm not delivered in 120s; timing remains unqualified",latch.await(120,TimeUnit.SECONDS))
            assertTrue(SystemClock.elapsedRealtime()>=due)
        } finally {clock.cancel()}
    }
}
