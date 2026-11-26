package com.pocketbotwin.app

import android.app.NotificationManager
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.BreathReminder
import com.pocketbotwin.feature.breathing.BreathingStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BreathRemindersTest {
    @Test fun reminderCanDeliverSnoozeAndSkipWithoutStartingCapture()=runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")).use {it.readBytes()}
        val store=BreathingStore(context);val scheduler=BreathReminders(context,store)
        val id="test-${UUID.randomUUID()}";val notificationId=("breathing:$id").hashCode()
        val manager=context.getSystemService(NotificationManager::class.java)
        suspend fun awaitNotice(present:Boolean) = withTimeout(5000) {
            while(manager.activeNotifications.any {it.id==notificationId}!=present)delay(50)
        }
        val rule=BreathReminder(id,9,0,skipAfterTest=false)
        try {
            store.reminder(rule);scheduler.refresh();scheduler.receive(id,"deliver")
            awaitNotice(true)
            scheduler.receive(id,"snooze")
            awaitNotice(false)
            scheduler.receive(id,"snoozed")
            awaitNotice(true)
            scheduler.receive(id,"skip")
            awaitNotice(false)
            assertEquals(LocalDate.now().toString(),store.reminders.value.single {it.id==id}.skippedDate)
            scheduler.receive(id,"deliver")
            assertFalse(manager.activeNotifications.any {it.id==notificationId})
            assertTrue(scheduler.deliveryStatus().contains("enabled"))
            @Suppress("DEPRECATION")
            val running=context.getSystemService(android.app.ActivityManager::class.java).getRunningServices(100)
            assertFalse(running.any {it.service.className==BreathCaptureService::class.java.name})
        } finally {
            store.deleteReminder(id);scheduler.refresh();manager.cancel(notificationId)
            context.getSharedPreferences("breathing_reminders",Context.MODE_PRIVATE).edit().remove("delivered:$id").apply()
        }
    }
}
