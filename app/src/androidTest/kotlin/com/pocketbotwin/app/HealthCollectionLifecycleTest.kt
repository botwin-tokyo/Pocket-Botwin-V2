package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.contracts.HealthRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

/** No radio connection: repository initialization is held until Stop or fails before connect. */
class HealthCollectionLifecycleTest {
    private class Store(val fail:Boolean=false):HealthRepository {
        val entered=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        val events=java.util.concurrent.CopyOnWriteArrayList<HealthEvent>()
        override suspend fun initialize(){entered.complete(Unit);release.await();if(fail)throw java.io.IOException("Synthetic storage failure")}
        override suspend fun append(event:HealthEvent):Boolean {events+=event;return true}
        override fun observeDay(startInclusive:Long,endExclusive:Long,limit:Int)=flowOf(HealthDay())
        override suspend fun importObserver(bytes:ByteArray)=error("unused")
        override suspend fun importArchive(bytes:ByteArray)=error("unused")
        override suspend fun export(startInclusive:Long,endExclusive:Long,csv:Boolean,zoneId:String,write:(String)->Unit)=Unit
        override suspend fun deleteSamples(startInclusive:Long,endExclusive:Long)=0
        override suspend fun trimRaw(now:Long)=Unit
    }
    private fun permission() {val i=InstrumentationRegistry.getInstrumentation(); i.uiAutomation.grantRuntimePermission(i.targetContext.packageName,"android.permission.BLUETOOTH_CONNECT")}
    @Test fun stopDuringInitializationDrainsAndClosesSession()= runBlocking {
        permission(); val store=Store();val controller=RingObserverController(ApplicationProvider.getApplicationContext(),store)
        controller.start("02:00:00:00:00:01")
        withTimeout(3000){store.entered.await()}
        controller.stop();store.release.complete(Unit)
        withTimeout(3000){controller.state.first {!it.active}}
        assertEquals(listOf("session_start","session_end"),store.events.map {it.kind})
        assertEquals("Stopped by user",controller.state.value.status)
        assertEquals(0L,controller.state.value.saved)
    }
    @Test fun storageFailureCannotClaimCollectionOrSavedReadings()= runBlocking {
        permission();val store=Store(true);val controller=RingObserverController(ApplicationProvider.getApplicationContext(),store)
        controller.start("02:00:00:00:00:01");store.release.complete(Unit)
        withTimeout(3000){controller.state.first {!it.active}}
        assertTrue(controller.state.value.status.startsWith("Storage stopped"))
        assertTrue(store.events.isEmpty())
    }
    @Test fun permissionOrServiceRejectionRemainsVisibleBeforeStart() {
        val controller=RingObserverController(ApplicationProvider.getApplicationContext(),Store())
        controller.stop("Notifications disabled; collection was not started")
        assertFalse(controller.state.value.active)
        assertEquals("Notifications disabled; collection was not started",controller.state.value.status)
    }
}
