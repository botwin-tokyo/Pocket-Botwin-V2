package com.pocketbotwin.app
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
class HealthServerScheduleTest {
    @Test fun newerDayPreservesOutstandingDayAndKeepsCurrentDayWork() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthScheduleTest")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val manager=WorkManager.getInstance(context)
        val name=HealthServerSchedule.dayWork("2000-01-01")
        val old=androidx.work.OneTimeWorkRequestBuilder<HealthServerSyncWorker>().setInitialDelay(1,TimeUnit.DAYS)
            .addTag("health-day-2000-01-01").build()
        manager.enqueueUniqueWork(name,androidx.work.ExistingWorkPolicy.REPLACE,old).result.get(10,TimeUnit.SECONDS)
        HealthServerSchedule.enqueueAutomatic(context)
        val replaced=manager.getWorkInfoById(old.id).get(10,TimeUnit.SECONDS)
        assertEquals(androidx.work.WorkInfo.State.ENQUEUED,replaced!!.state)
        val day=com.pocketbotwin.adapter.healthserver.HealthExportDay.previous()
        val current=androidx.work.OneTimeWorkRequestBuilder<HealthServerSyncWorker>().setInitialDelay(1,TimeUnit.DAYS)
            .addTag("health-day-$day").build()
        manager.enqueueUniqueWork(HealthServerSchedule.dayWork(day),androidx.work.ExistingWorkPolicy.REPLACE,current).result.get(10,TimeUnit.SECONDS)
        HealthServerSchedule.enqueueAutomatic(context)
        assertEquals(androidx.work.WorkInfo.State.ENQUEUED,manager.getWorkInfoById(current.id).get(10,TimeUnit.SECONDS)!!.state)
        manager.cancelUniqueWork(HealthServerSchedule.dayWork(day)).result.get(10,TimeUnit.SECONDS)
        manager.cancelUniqueWork(name).result.get(10,TimeUnit.SECONDS)
    }
    @Test fun schedulePersistsAndDisableRetainsManualWork() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthScheduleTest")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val manager=WorkManager.getInstance(context)
        HealthServerOutbox(context).use {q ->
            val previous=q.setting("automatic")?:"false"
            try {
                HealthServerSchedule.enable(context,true)
                val due=q.setting("nextMidnight")!!.toLong()
                assertTrue(due>System.currentTimeMillis())
                assertTrue(manager.getWorkInfosForUniqueWork(HealthServerSchedule.TIMER).get(10,TimeUnit.SECONDS).isNotEmpty())
                q.setting("nextMidnight",(System.currentTimeMillis()-1000).toString())
                HealthServerSchedule.reconcile(context)
                assertTrue(q.setting("lastScheduledBoundary")!!.toLong()<System.currentTimeMillis())
                assertTrue(manager.getWorkInfosByTag(HealthServerSchedule.AUTOMATIC_DRAIN).get(10,TimeUnit.SECONDS).isNotEmpty())
                HealthServerSyncWork.continueBackfill(context,false)
                HealthServerSchedule.enable(context,false)
                assertEquals("false",q.setting("automatic"))
                assertTrue(manager.getWorkInfosForUniqueWork(HealthServerSyncWork.IMMEDIATE).get(10,TimeUnit.SECONDS).none {it.state==androidx.work.WorkInfo.State.CANCELLED})
            }finally {HealthServerSchedule.enable(context,previous=="true")}
        }
    }
}
