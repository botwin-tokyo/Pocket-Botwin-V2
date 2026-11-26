package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.contracts.HealthCollectionRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Test
import org.junit.Assert.*

/** Exercises real scheduling/cancellation on Android with no radio or user database. */
class HealthScheduleLifecycleTest {
    @Test fun processRecoveryPreservesNextSlotWithinSameBoot()=runBlocking {
        withContext(Dispatchers.Main) {
            val context=ApplicationProvider.getApplicationContext<android.content.Context>()
            val store=Store();val alarm=Alarm();var elapsed=0L;var wall=1000000L
            val transport=object:HealthRingTransport {
                override val state=MutableStateFlow(RingObserverState(active=true))
                override val requests=HealthRequestCoordinator(store,{wall},{elapsed},"fixture",{false},{false},{error("no request")},{},{})
                override fun start(exactAddress:String,requestedSource:HeartRateSource){state.value=state.value.copy(active=true)}
                override fun stop(reason:String){state.value=state.value.copy(active=false)}
            }
            val first=HealthScheduleController(context,store,transport,alarm,{wall},{elapsed})
            first.start("fixture",15);yield();alarm.callback!!();yield()
            val old=first.state.value.run!!
            first.serviceEnded();withTimeout(3000){first.state.first {!it.owned}}
            elapsed=300000;wall=1300000
            val recovered=HealthScheduleController(context,store,transport,alarm,{wall},{elapsed})
            try {
                recovered.start("fixture",15,restoreCadence=true);yield() // Migration without a saved run-id.
                assertEquals(1900000L,recovered.state.value.nextAt)
                assertEquals(old.anchorElapsed,recovered.state.value.run!!.anchorElapsed)
                assertEquals(old.nextIndex,recovered.state.value.run!!.nextIndex)
                assertEquals(1,store.attempts.size)
            }finally {recovered.stop()}
        }
    }
    @Test fun reconnectAndServiceMaintenancePreserveCadenceAndPauseRevokesRecovery()=runBlocking {
        withContext(Dispatchers.Main) {
            val context=ApplicationProvider.getApplicationContext<android.content.Context>()
            val desired=RingCollectionIntent(context)
            desired.enable("fixture",15)
            val store=Store();val alarm=Alarm();var starts=0
            val transport=object:HealthRingTransport {
                override val state=MutableStateFlow(RingObserverState(active=false))
                override val requests=HealthRequestCoordinator(store,{1000000},{0},"fixture",{false},{false},{error("no request")},{},{})
                override fun start(exactAddress:String,requestedSource:HeartRateSource){starts++;state.value=state.value.copy(active=true)}
                override fun stop(reason:String){state.value=state.value.copy(active=false)}
            }
            val schedule=HealthScheduleController(context,store,transport,alarm,{1000000},{0})
            try {
                schedule.start("fixture",15);yield()
                val before=schedule.state.value.run!!
                schedule.maintain();yield();assertEquals(1,starts)
                schedule.reconnect()
                withTimeout(3000){while(starts<2)delay(10)}
                assertEquals(before.anchorElapsed,schedule.state.value.run!!.anchorElapsed)
                assertEquals(before.generation,schedule.state.value.run!!.generation)
                schedule.pause()
                withTimeout(3000){schedule.state.first {it.run?.state==HealthRunState.PAUSED && !it.working}}
                assertFalse(RingCollectionIntent(context).enabled)
                schedule.maintain();yield();assertEquals(2,starts)
            }finally {schedule.stop()}
        }
    }
    @Test fun depletedRingKeepsScheduleAndRecoversWithoutManualResume()=runBlocking {
        withContext(Dispatchers.Main) {
            val store=Store();val alarm=Alarm();var elapsed=0L;var wall=1000000L;var available=false
            val transport=object:HealthRingTransport {
                override val state=MutableStateFlow(RingObserverState(active=true,canMeasure=true))
                override val requests=HealthRequestCoordinator(store,{wall},{elapsed},"fixture",{available},{false},{session ->
                    RingMeasurementOutcome.Result(HealthEvent("s/$session","s",session,wall,0,HeartRateSource.INDEPENDENT_RING,"heart_rate","fixture",bpm=72,protocolSession=session))
                },{}, {})
                override fun start(exactAddress:String,requestedSource:HeartRateSource){}
                override fun stop(reason:String){}
            }
            val schedule=HealthScheduleController(ApplicationProvider.getApplicationContext(),store,transport,alarm,{wall},{elapsed})
            try {
                schedule.start("fixture",15)
                repeat(24) {
                    alarm.callback!!();yield()
                    assertEquals(HealthRunState.ACTIVE,schedule.state.value.run!!.state)
                    elapsed+=900000;wall+=900000
                }
                assertEquals(24,store.attempts.values.count {it.outcome==HealthAttemptOutcome.UNAVAILABLE})
                available=true;alarm.callback!!();yield()
                assertEquals(1,store.attempts.values.count {it.outcome==HealthAttemptOutcome.SUCCESS})
            } finally {schedule.stop()}
        }
    }
    private class Store:HealthCollectionRepository {
        val runs=mutableMapOf<String,HealthRun>();val attempts=mutableMapOf<String,HealthAttempt>()
        override suspend fun saveRun(run:HealthRun){runs[run.id]=run}
        override suspend fun getRun(id:String)=runs[id]
        override suspend fun getAttempt(id:String)=attempts[id]
        override fun observeRuns()=flowOf(runs.values.toList())
        override fun observeAttempts(start:Long,end:Long)=flowOf(attempts.values.toList())
        override suspend fun claimAttempt(attempt:HealthAttempt):Boolean {
            if(attempts.containsKey(attempt.id))return false
            if(attempt.runId!=null && runs[attempt.runId]?.state!=HealthRunState.ACTIVE)return false
            attempts[attempt.id]=attempt;return true
        }
        override suspend fun beginAttempt(id:String,session:Long,wall:Long,elapsed:Long):Boolean {
            val a=attempts.getValue(id)
            if(a.terminal || (a.runId!=null && runs[a.runId]?.state!=HealthRunState.ACTIVE))return false
            attempts[id]=a.copy(outcome=HealthAttemptOutcome.REQUESTING,startedAt=wall,startedElapsed=elapsed,protocolSession=session);return true
        }
        override suspend fun finishAttempt(id:String,outcome:HealthAttemptOutcome,wall:Long,reason:String,reading:HealthEvent?):Boolean {
            val a=attempts.getValue(id);if(a.terminal)return false
            attempts[id]=a.copy(outcome=outcome,completedAt=wall,reason=reason,readingId=reading?.id);return true
        }
    }
    private class Alarm:HealthWakeScheduler {
        var callback:(()->Unit)?=null
        override fun schedule(token:String,dueElapsed:Long,awakeFallback:Boolean,callback:()->Unit){this.callback=callback}
        override fun cancel(){callback=null}
    }
    @Test fun pauseCancelsRequestAndStaleAlarmCannotSendAfterResumeOrStop()=runBlocking {
        withContext(Dispatchers.Main) {
            val store=Store();val alarm=Alarm();var elapsed=0L;var wall=1000L;var sends=0
            var hold=CompletableDeferred<Unit>()
            val transport=object:HealthRingTransport {
                override val state=MutableStateFlow(RingObserverState(active=true,canMeasure=true))
                override val requests=HealthRequestCoordinator(store,{wall},{elapsed},"fixture",{true},{false},{session ->
                    sends++;hold.await()
                    RingMeasurementOutcome.Result(HealthEvent("s/$session","s",session,wall,0,HeartRateSource.INDEPENDENT_RING,"heart_rate","fixture",bpm=72,protocolSession=session))
                },{}, {})
                override fun start(exactAddress:String,requestedSource:HeartRateSource){state.value=state.value.copy(active=true)}
                override fun stop(reason:String){state.value=state.value.copy(active=false)}
            }
            val schedule=HealthScheduleController(ApplicationProvider.getApplicationContext(),store,transport,alarm,{wall},{elapsed})
            try {
                schedule.start("fixture",15)
                val old=alarm.callback!!;old();yield()
                assertEquals(1,sends)
                old();yield();assertEquals(1,sends) // Duplicate delivery while request is held.
                schedule.pause()
                withTimeout(3000){schedule.state.first {it.run?.state==HealthRunState.PAUSED && !it.working}}
                assertEquals(HealthAttemptOutcome.CANCELLED,store.attempts.values.single().outcome)
                hold.complete(Unit);old();yield();assertEquals(1,sends)
                elapsed=900_000;wall=901_000;hold=CompletableDeferred(Unit)
                val ownership=mutableListOf<Boolean>()
                val watcher=launch(Dispatchers.Unconfined){schedule.state.collect {ownership.add(it.owned)}}
                schedule.resume();yield()
                watcher.cancel()
                assertFalse("Resume must never tell the service that its owner ended",ownership.contains(false))
                assertEquals(1L,schedule.state.value.run!!.generation)
                old();yield();assertEquals(1,sends)
                alarm.callback!!();yield();assertEquals(2,sends)
                val future=alarm.callback!!
                schedule.stop()
                withTimeout(3000){schedule.state.first {!it.owned}}
                future();yield();assertEquals(2,sends)
                assertEquals(HealthRunState.STOPPED,store.runs.values.single().state)
            } finally {schedule.stop()}
        }
    }
    @Test fun lateWakeRecordsMissesWithoutCatchUpAndWallClockDoesNotDriveCadence()=runBlocking {
        withContext(Dispatchers.Main) {
            val store=Store();val alarm=Alarm();var elapsed=0L;var wall=1_000_000L;var sends=0
            val transport=object:HealthRingTransport {
                override val state=MutableStateFlow(RingObserverState(active=true,canMeasure=true))
                override val requests=HealthRequestCoordinator(store,{wall},{elapsed},"fixture",{true},{false},{
                    sends++;RingMeasurementOutcome.Failure(HealthAttemptOutcome.REJECTED,"fixture rejection")
                },{}, {})
                override fun start(exactAddress:String,requestedSource:HeartRateSource){}
                override fun stop(reason:String){}
            }
            val schedule=HealthScheduleController(ApplicationProvider.getApplicationContext(),store,transport,alarm,{wall},{elapsed})
            try {
                schedule.start("fixture",15)
                elapsed=3_700_000;wall=500_000 // Wall rollback does not trigger four physical requests.
                alarm.callback!!();yield()
                assertEquals(1,sends)
                assertEquals(4,store.attempts.values.count {it.outcome==HealthAttemptOutcome.MISSED})
                assertEquals(5L,schedule.state.value.run!!.nextIndex)
                assertEquals(1_300_000L,schedule.state.value.nextAt)
            } finally {schedule.stop()}
        }
    }
}
