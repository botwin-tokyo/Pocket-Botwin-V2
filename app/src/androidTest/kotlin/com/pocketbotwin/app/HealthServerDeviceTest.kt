package com.pocketbotwin.app

import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.adapter.healthserver.HealthServerClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class HealthServerDeviceTest {
    @Test fun recoverDailySyncNow() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthRecoverDaily")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        HealthServerOutbox(context).use {assertEquals("true",it.setting("automatic"))}
        HealthServerSchedule.enqueueAutomatic(context)
    }
    @Test fun enableMidnightWithoutReplacingHistory() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthEnableMidnight")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        HealthServerOutbox(context).use {q->
            val scope=q.setting("syncDay");val authorization=q.setting("historyAuthorized")
            HealthServerSchedule.enable(context,true)
            assertEquals("true",q.setting("automatic"))
            assertEquals(scope,q.setting("syncDay"));assertEquals(authorization,q.setting("historyAuthorized"))
            assertTrue(q.setting("nextMidnight")!!.toLong()>System.currentTimeMillis())
            val work=androidx.work.WorkManager.getInstance(context).getWorkInfosForUniqueWork(HealthServerSchedule.TIMER).get(10,java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(work.any {!it.state.isFinished})
        }
    }
    @Test fun enqueueOwnerAuthorizedAllHistory() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthAllHistory")=="owner-authorized")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val manager=androidx.work.WorkManager.getInstance(context)
        for(name in listOf(HealthServerSyncWork.IMMEDIATE,HealthServerSchedule.AUTOMATIC_DRAIN))
            manager.cancelUniqueWork(name).result.get(10,java.util.concurrent.TimeUnit.SECONDS)
        HealthServerOutbox(context).use {q->
            q.discardUploads();q.setting("historyAuthorized","true");q.setting("syncDay","all-history")
            q.setting("message","Owner-authorized full historical sync queued")
        }
        HealthServerSyncWork.enqueue(context,allHistory=true)
    }
    @Test fun purgeUploadsWithoutSending() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthPurge")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val manager=androidx.work.WorkManager.getInstance(context)
        val names=listOf(HealthServerSyncWork.IMMEDIATE,HealthServerSchedule.AUTOMATIC_DRAIN,HealthServerSchedule.TIMER,HealthServerSchedule.RECOVERY)
        names.forEach {manager.cancelUniqueWork(it).result.get(10,java.util.concurrent.TimeUnit.SECONDS)}
        HealthServerOutbox(context).use {q->
            q.setting("automatic","false");q.discardUploads()
            assertFalse(q.hasDirty());assertEquals(0,q.summary().pending)
            for(table in listOf("batches","items"))q.readableDatabase.rawQuery("SELECT COUNT(*) FROM $table",null).use {it.moveToFirst();assertEquals(0,it.getInt(0))}
            q.readableDatabase.rawQuery("SELECT COUNT(*) FROM records WHERE LENGTH(payload)>0",null).use {it.moveToFirst();assertEquals(0,it.getInt(0))}
        }
        names.forEach {name->assertTrue(manager.getWorkInfosForUniqueWork(name).get(10,java.util.concurrent.TimeUnit.SECONDS).all {it.state.isFinished})}
    }
    @Test fun enqueueManualOnly()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthEnqueue")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        (context.applicationContext as PocketApplication).root.healthServerSync.requestManual()
    }
    @Test fun enqueueExplicitResubmission()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthResend")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        HealthServerOutbox(context).use {it.resendQuarantined()}
        HealthServerSyncWork.enqueue(context)
    }
    @Test fun cancelCurrentHealthRetries() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthCancel")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val manager=androidx.work.WorkManager.getInstance(context)
        for(name in listOf(HealthServerSyncWork.IMMEDIATE,HealthServerSchedule.AUTOMATIC_DRAIN))
            manager.cancelUniqueWork(name).result.get(10,java.util.concurrent.TimeUnit.SECONDS)
        HealthServerOutbox(context).use {it.setting("message","Queued retries cancelled; manual sync is available")}
        File(context.noBackupFilesDir,"health-server-paused").delete()
    }
    @Test fun manualActionSendsSavedRecords()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthManual")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val controller=(context.applicationContext as PocketApplication).root.healthServerSync
        controller.requestManual()
        // Keep the instrumented process alive while WorkManager runs the exact UI action.
        kotlinx.coroutines.withTimeout(240_000) {
            do {
                kotlinx.coroutines.delay(2000)
                val state=controller.state.value
                if(state.lastAttempt>0 && !state.busy && (state.quarantined+state.accepted+state.rejected>0 || state.message.startsWith("No new")))break
            }while(true)
        }
        assertTrue(controller.state.value.configured)
    }
    @Test fun configurePrivateConnection()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthSetup")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val file=File(context.filesDir,"health-server-setup-private.json")
        try {
            require(file.length() in 1..32768)
            val root=(context.applicationContext as PocketApplication).root
            root.healthServerSync.configure(file.readText())
            root.healthServerSync.refresh()
            assertTrue(root.healthServerSync.state.value.configured)
        } finally {file.delete()}
    }
    @Test fun savedConnectionSurvivesRestart()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthVerify")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=(context.applicationContext as PocketApplication).root
        val connection=HealthServerSettings(context,root.secrets).read()
        assertNotNull(connection)
        val config=HealthServerClient(connection!!,root.secrets).config()
        assertEquals(connection.deviceId,config.device_id)
        root.healthServerSync.refresh()
        assertTrue(root.healthServerSync.state.value.configured)
    }
    @Test fun exerciseMissedMidnightThroughRealWorker() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("healthCatchup")=="true")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        HealthServerOutbox(context).use {q ->
            assertEquals("true",q.setting("automatic"))
            q.setting("nextMidnight",(System.currentTimeMillis()-1000).toString())
            HealthServerSchedule.reconcile(context)
            assertTrue(q.setting("lastScheduledBoundary")!!.toLong()<System.currentTimeMillis())
            assertTrue(q.setting("nextMidnight")!!.toLong()>System.currentTimeMillis())
        }
    }
}
