package com.pocketbotwin.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Assert.*

class PhoneStepsControllerTest {
    @Test fun replayFailurePauseAndResumeKeepCountsAndSubscriptionIdentity()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        android.os.ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.ACTIVITY_RECOGNITION")).use {it.readBytes()}
        val name="steps-controller-test-${System.nanoTime()}.db"
        val store=PhoneStepsStore(context,name)
        val provider=object:PhoneStepsProvider {
            var subscriptions=0;var unsubscriptions=0;var count=100L;var fail=false;var failStop=false
            override fun available()=true
            override suspend fun subscribe(){subscriptions++}
            override suspend fun unsubscribe(){if(failStop)error("Fixture pause failure");unsubscriptions++}
            override suspend fun read(start:Long,end:Long):List<StepInterval> {
                if(fail)error("Fixture service failure")
                return listOf(StepInterval(start,end,count))
            }
        }
        val controller=PhoneStepsController(context,store,provider)
        try {
            controller.enable();assertTrue(controller.state.value.settings.subscribed)
            val original=controller.state.value.settings.session
            delay(10);controller.refresh();assertEquals(1,provider.subscriptions)
            assertEquals(100L,phoneStepTotal(store.days()))
            PhoneStepsController(context,store,provider).refresh();assertEquals(1,provider.subscriptions)
            provider.count=120;controller.refresh();assertEquals(120L,phoneStepTotal(store.days()))
            provider.fail=true;assertTrue(controller.refresh());assertEquals(120L,phoneStepTotal(store.days()))
            provider.fail=false;provider.failStop=true;assertTrue(controller.pause());assertFalse(controller.state.value.settings.enabled)
            assertTrue(controller.state.value.settings.stopPending)
            provider.failStop=false;controller.refresh()
            assertFalse(controller.state.value.settings.stopPending);assertEquals(1,provider.unsubscriptions)
            provider.count=10;delay(10);controller.enable();delay(10);controller.refresh()
            assertNotEquals(original,controller.state.value.settings.session)
            assertEquals(2,provider.subscriptions);assertEquals(130L,phoneStepTotal(store.days()))
            controller.pause()
        } finally {PhoneStepsWorker.cancel(context);store.close();context.deleteDatabase(name)}
        Unit
    }
}
