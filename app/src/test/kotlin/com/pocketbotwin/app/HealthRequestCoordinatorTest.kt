package com.pocketbotwin.app

import com.pocketbotwin.core.contracts.HealthCollectionRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Test
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class HealthRequestCoordinatorTest {
    private class Store:HealthCollectionRepository {
        val attempts=mutableMapOf<String,HealthAttempt>()
        val readings=mutableListOf<HealthEvent>()
        override suspend fun saveRun(run:HealthRun) {}
        override suspend fun getRun(id:String):HealthRun?=null
        override suspend fun getAttempt(id:String)=attempts[id]
        override fun observeAttempts(start:Long,end:Long)=flowOf(attempts.values.toList())
        override fun observeRuns():Flow<List<HealthRun>> = flowOf(emptyList())
        override suspend fun claimAttempt(attempt:HealthAttempt):Boolean {
            if(attempts.containsKey(attempt.id))return false
            attempts[attempt.id]=attempt;return true
        }
        override suspend fun beginAttempt(id:String,session:Long,wall:Long,elapsed:Long):Boolean {
            val a=attempts.getValue(id);check(a.outcome==HealthAttemptOutcome.PENDING)
            attempts[id]=a.copy(outcome=HealthAttemptOutcome.REQUESTING,protocolSession=session,startedAt=wall,startedElapsed=elapsed);return true
        }
        override suspend fun finishAttempt(id:String,outcome:HealthAttemptOutcome,wall:Long,reason:String,reading:HealthEvent?):Boolean {
            val a=attempts.getValue(id);if(a.terminal)return false
            attempts[id]=a.copy(outcome=outcome,completedAt=wall,reason=reason,readingId=reading?.id)
            reading?.let {readings.add(it)};return true
        }
    }
    private fun attempt(id:String)=HealthAttempt(id,dueAt=1000,dueElapsed=0,bootId="b",origin="manual")
    @Test fun concurrentAndDuplicateCallsSendOnceAndPersistBeforeAcknowledging()=runTest {
        val store=Store();val reply=CompletableDeferred<Unit>();var sends=0;var acknowledgements=0
        val coordinator=HealthRequestCoordinator(store,{1000+testScheduler.currentTime},{testScheduler.currentTime},"b",{true},{false},{session ->
            sends++;assertEquals(HealthAttemptOutcome.REQUESTING,store.attempts.getValue("a").outcome)
            reply.await()
            RingMeasurementOutcome.Result(HealthEvent("s/0","s",0,1001,0,HeartRateSource.INDEPENDENT_RING,"heart_rate","fixture",bpm=72,protocolSession=session))
        },{}, {assertEquals(1,store.readings.size);acknowledgements++})
        val first=launch {coordinator.perform(attempt("a"))};runCurrent()
        assertEquals(HealthRequestKind.HEART_RATE,coordinator.owner.value)
        coordinator.perform(attempt("a"));coordinator.perform(attempt("b"))
        assertEquals(1,sends);assertEquals(HealthAttemptOutcome.BUSY,store.attempts.getValue("b").outcome)
        reply.complete(Unit);first.join()
        assertNull(coordinator.owner.value)
        assertEquals(1,acknowledgements)
        coordinator.perform(attempt("c"));assertEquals(1,sends)
        assertEquals(HealthAttemptOutcome.BUSY,store.attempts.getValue("c").outcome)
    }
    @Test fun historyOwnerExcludesHeartRateAndReleasesAfterCancellation()=runTest {
        val store=Store();var sent=0
        val coordinator=HealthRequestCoordinator(store,{1000},{testScheduler.currentTime},"b",{true},{false},{sent++;RingMeasurementOutcome.Failure(HealthAttemptOutcome.REJECTED,"fixture")},{},{})
        val history=launch {coordinator.exclusiveHistory {awaitCancellation()}}
        runCurrent();coordinator.perform(attempt("during"))
        assertEquals(HealthRequestKind.HISTORY,coordinator.owner.value)
        assertEquals(0,sent);assertEquals(HealthAttemptOutcome.BUSY,store.attempts.getValue("during").outcome)
        history.cancelAndJoin();assertNull(coordinator.owner.value);coordinator.perform(attempt("after"))
        assertEquals(1,sent)
    }
    @Test fun cancelledRequestCannotSaveALateReading()=runTest {
        val store=Store();var aborted=0
        val coordinator=HealthRequestCoordinator(store,{1000},{testScheduler.currentTime},"b",{true},{false},{awaitCancellation()}, {aborted++},{fail("unexpected acknowledgement")})
        val job=launch {coordinator.perform(attempt("a"))};runCurrent();job.cancelAndJoin()
        assertEquals(HealthAttemptOutcome.CANCELLED,store.attempts.getValue("a").outcome)
        assertEquals(1,aborted);assertTrue(store.readings.isEmpty())
    }
    @Test fun unavailableConnectionHasABoundedBudgetAndOffBodySendsNothing()=runTest {
        val store=Store();var aborted=0
        val c=HealthRequestCoordinator(store,{1000},{testScheduler.currentTime},"b",{delay(200_000);true},{false},{error("must not send")},{aborted++},{})
        c.perform(attempt("a"))
        assertEquals(118_000,testScheduler.currentTime)
        assertEquals(HealthAttemptOutcome.TIMEOUT,store.attempts.getValue("a").outcome)
        assertEquals(1,aborted)
        val off=HealthRequestCoordinator(store,{1000},{testScheduler.currentTime},"b",{true},{true},{error("must not send")},{},{})
        off.perform(attempt("b"));assertEquals(HealthAttemptOutcome.OFF_BODY,store.attempts.getValue("b").outcome)
    }
}
