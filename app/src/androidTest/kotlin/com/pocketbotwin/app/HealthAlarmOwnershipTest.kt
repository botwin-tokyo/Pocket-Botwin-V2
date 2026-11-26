package com.pocketbotwin.app

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.Assert.*

class HealthAlarmOwnershipTest {
    @Test fun replacedCancelledAndDuplicateCallbacksCannotWakeTheOwner() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val clock=HealthAlarmClock(instrumentation.targetContext)
            var calls=0
            try {
                clock.schedule("old",SystemClock.elapsedRealtime()+600_000){calls+=100}
                clock.schedule("new",SystemClock.elapsedRealtime()+600_000){calls++}
                HealthAlarmClock.dispatch("old");assertEquals(0,calls)
                HealthAlarmClock.dispatch("new");HealthAlarmClock.dispatch("new")
                assertEquals(1,calls)
                clock.schedule("cancelled",SystemClock.elapsedRealtime()+600_000){calls++}
                clock.cancel();HealthAlarmClock.dispatch("cancelled")
                assertEquals(1,calls)
            } finally {clock.cancel()}
        }
    }
}
