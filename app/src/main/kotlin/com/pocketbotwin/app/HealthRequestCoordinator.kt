package com.pocketbotwin.app

import com.pocketbotwin.adapter.ring.DaytimeSchedule
import com.pocketbotwin.core.contracts.HealthCollectionRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

enum class HealthRequestKind { HEART_RATE, HISTORY }

/** Shared by manual and scheduled callers; no Android timing or BLE assumptions in this class. */
class HealthRequestCoordinator(
    private val store:HealthCollectionRepository,
    private val wall:()->Long,
    private val elapsed:()->Long,
    private val boot:String,
    private val ready:suspend ()->Boolean,
    private val offBody:()->Boolean,
    private val request:suspend (Long)->RingMeasurementOutcome,
    private val abort:()->Unit,
    private val acknowledged:()->Unit,
) {
    private val gate=Mutex()
    private val mutableOwner=MutableStateFlow<HealthRequestKind?>(null)
    val owner=mutableOwner.asStateFlow()
    private var lastStart:Long?=null
    private var lastSession=0L
    /** History uses the same owner; a competing HR slot records BUSY instead of overlapping. */
    suspend fun exclusiveHistory(block:suspend ()->Unit):Boolean {
        if(!gate.tryLock())return false
        mutableOwner.value=HealthRequestKind.HISTORY
        try {block();return true} finally {mutableOwner.value=null;gate.unlock()}
    }
    suspend fun perform(attempt:HealthAttempt) {
        if(!store.claimAttempt(attempt))return
        if(!gate.tryLock()) {
            store.finishAttempt(attempt.id,HealthAttemptOutcome.BUSY,wall(),"Another request is in progress")
            return
        }
        mutableOwner.value=HealthRequestKind.HEART_RATE
        try {
            // Recover the spacing guard across process restarts within the same boot.
            val previous=store.observeAttempts(1,Long.MAX_VALUE).first()
            lastStart=listOfNotNull(lastStart,previous.filter {it.bootId==boot}.mapNotNull {it.startedElapsed}.maxOrNull()).maxOrNull()
            lastSession=maxOf(lastSession,previous.mapNotNull {it.protocolSession}.maxOrNull() ?: 0)
            val outcome=withTimeoutOrNull(DaytimeSchedule.ATTEMPT_BUDGET_MS-2_000) {
                if(DaytimeSchedule.spacingRemaining(elapsed(),lastStart)>0)
                    return@withTimeoutOrNull RingMeasurementOutcome.Failure(HealthAttemptOutcome.BUSY,"Minimum five minutes between request starts")
                if(!ready())return@withTimeoutOrNull RingMeasurementOutcome.Failure(HealthAttemptOutcome.UNAVAILABLE,"Direct connection unavailable within slot budget")
                if(offBody())return@withTimeoutOrNull RingMeasurementOutcome.Failure(HealthAttemptOutcome.OFF_BODY,"Fresh ring report says off body")
                val session=maxOf(wall(),lastSession+1);lastSession=session
                if(!store.beginAttempt(attempt.id,session,wall(),elapsed()))
                    return@withTimeoutOrNull RingMeasurementOutcome.Failure(HealthAttemptOutcome.CANCELLED,"Run changed before request")
                currentCoroutineContext().ensureActive()
                lastStart=elapsed()
                request(session)
            } ?: RingMeasurementOutcome.Failure(HealthAttemptOutcome.TIMEOUT,"Two-minute slot budget exhausted")
            currentCoroutineContext().ensureActive()
            when(outcome) {
                is RingMeasurementOutcome.Result -> if(store.finishAttempt(attempt.id,HealthAttemptOutcome.SUCCESS,wall(),"Owned-session result saved",outcome.event))acknowledged()
                is RingMeasurementOutcome.Failure -> {
                    if(outcome.outcome==HealthAttemptOutcome.TIMEOUT)abort()
                    store.finishAttempt(attempt.id,outcome.outcome,wall(),outcome.reason)
                }
            }
        } catch(c:CancellationException) {
            abort()
            withContext(NonCancellable){store.finishAttempt(attempt.id,HealthAttemptOutcome.CANCELLED,wall(),"Cancelled by user or service; remote completion unknown")}
            throw c
        } catch(e:Exception) {
            abort()
            throw e // Storage failures must stop the schedule, never silently retry a write.
        } finally {mutableOwner.value=null;gate.unlock()}
    }
}
