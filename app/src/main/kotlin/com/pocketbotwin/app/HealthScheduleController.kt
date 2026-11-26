package com.pocketbotwin.app

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import com.pocketbotwin.adapter.ring.DaytimeSchedule
import com.pocketbotwin.core.contracts.HealthCollectionRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID

data class HealthScheduleState(val owned:Boolean=false,val run:HealthRun?=null,val working:Boolean=false,val status:String="Daytime collection stopped",val nextAt:Long?=null)

/** Main-thread owner. Cancellation invalidates wake callbacks before touching persistence. */
class HealthScheduleController(context:Context,private val store:HealthCollectionRepository,private val observer:HealthRingTransport,
    private val alarm:HealthWakeScheduler=HealthAlarmClock(context),
    private val wall:()->Long=System::currentTimeMillis,private val elapsed:()->Long=SystemClock::elapsedRealtime,
) {
    private val context=context.applicationContext
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val mutable=MutableStateFlow(HealthScheduleState())
    val state=mutable.asStateFlow()
    private var epoch=0L
    private var job:Job?=null
    private var manual:Job?=null
    private val leases=mutableSetOf<PowerManager.WakeLock>()
    private var address=""
    private val boot=Settings.Global.getInt(context.contentResolver,Settings.Global.BOOT_COUNT,-1).toString()
    init {scope.launch {observer.state.collect {ring ->
        if(mutable.value.owned && ring.status.startsWith("Storage stopped"))fail(IllegalStateException(ring.status))
    }}}
    fun start(address:String,minutes:Int,resumeId:String?=null,restoreCadence:Boolean=false) {
        check(!mutable.value.owned)
        begin(address,minutes,resumeId,restoreCadence)
    }
    private fun begin(address:String,minutes:Int,resumeId:String?,restoreCadence:Boolean=false) {
        require(minutes in listOf(15,30,60))
        this.address=address
        val token=++epoch
        mutable.value=HealthScheduleState(owned=true,working=true,status="Starting daytime collection")
        job=scope.launch {
            try {
                val old=resumeId?.let {store.getRun(it)} ?: if(restoreCadence)
                    store.observeRuns().first().filter {it.state in listOf(HealthRunState.ACTIVE,HealthRunState.INTERRUPTED)}
                        .maxByOrNull {it.updatedAt} else null
                val now=wall()
                val run=if(restoreCadence && old!=null && old.bootId==boot && old.intervalMinutes==minutes)
                    old.copy(generation=old.generation+1,state=HealthRunState.ACTIVE,reason="",updatedAt=now)
                else HealthRun(old?.id ?: UUID.randomUUID().toString(),old?.startedAt ?: now,minutes,
                    (old?.generation ?: -1)+1,now,elapsed(),boot,updatedAt=now)
                mutable.value=mutable.value.copy(run=run)
                store.saveRun(run);ensureActive()
                if(RingCollectionIntent(context).enabled)RingCollectionIntent(context).bindRun(run.id)
                mutable.value=HealthScheduleState(true,run,status="Daytime collection active",nextAt=now)
                connect()
                arm(token,run.anchorElapsed+run.nextIndex*run.intervalMinutes*60_000L)
            } catch(c:CancellationException){throw c} catch(e:Exception){fail(e)}
        }
    }
    fun pause(){RingCollectionIntent(context).disable();end(paused=true)}
    fun stop(){RingCollectionIntent(context).disable();end(paused=false)}
    fun serviceEnded()=end(paused=false,interrupted=true)
    private fun end(paused:Boolean,interrupted:Boolean=false) {
        val before=mutable.value
        if(!before.owned)return
        ++epoch;alarm.cancel()
        val previous=job;val priorManual=manual;previous?.cancel();priorManual?.cancel()
        observer.stop(if(paused)"Paused by user" else "Stopped by user")
        mutable.value=before.copy(working=true,status=if(paused)"Pausing" else "Stopping",nextAt=null)
        job=scope.launch {
            try {
                previous?.join();priorManual?.join();release()
                val run=before.run?.copy(state=if(paused)HealthRunState.PAUSED else if(interrupted)HealthRunState.INTERRUPTED else HealthRunState.STOPPED,
                    updatedAt=wall(),reason=if(paused)"Paused by user" else if(interrupted)"Service interrupted; recovery follows saved collection preference" else "Stopped by user")
                if(run!=null)store.saveRun(run)
                mutable.value=HealthScheduleState(paused,run,status=if(paused)"Paused; resume when ready" else "Daytime collection stopped")
            } catch(e:Exception){fail(e)}
        }
    }
    fun resume() {
        val before=mutable.value
        if(!before.owned || before.working || before.run?.state!=HealthRunState.PAUSED)return
        val run=requireNotNull(before.run)
        RingCollectionIntent(context).enable(address,run.intervalMinutes)
        begin(address,run.intervalMinutes,run.id)
    }
    /** Reset transport only; keep the cadence and the single request owner. */
    fun reconnect() {
        if(!mutable.value.owned || mutable.value.working || manual?.isActive==true)return
        if(mutable.value.run?.state==HealthRunState.PAUSED){resume();return}
        manual=scope.launch {
            try {
                observer.stop("Reconnecting at your request")
                withTimeout(15_000){observer.state.first {!it.active}}
                delay(1000) // Let Android release the old GATT registration before reopening.
                connect()
            } catch(c:CancellationException){throw c}catch(e:Exception){fail(e)}
        }
    }
    /** Service heartbeat repairs a delayed alarm and restores a closed transport between slots. */
    fun maintain() {
        val s=mutable.value
        if(!s.owned || s.working || s.run?.state!=HealthRunState.ACTIVE || manual?.isActive==true)return
        if(s.nextAt!=null && wall()>s.nextAt+120_000) {
            arm(epoch,elapsed())
        }
        if(!observer.state.value.active) {
            manual=scope.launch {try {connect()}catch(c:CancellationException){throw c}catch(e:Exception){fail(e)}}
        }
    }
    fun measureOnce() {
        if(!mutable.value.owned || mutable.value.working || mutable.value.run?.state!=HealthRunState.ACTIVE || manual?.isActive==true)return
        manual=scope.launch {
            try {
                val held=acquire()
                try {
                connect()
                observer.requests.perform(HealthAttempt(UUID.randomUUID().toString(),dueAt=wall(),dueElapsed=elapsed(),bootId=boot,origin="manual"))
                } finally {release(held)}
            } catch(c:CancellationException){throw c} catch(e:Exception){fail(e)}
        }
    }
    private fun arm(token:Long,due:Long) {
        if(token!=epoch || mutable.value.run?.state!=HealthRunState.ACTIVE)return
        mutable.value=mutable.value.copy(nextAt=wall()+(due-elapsed()).coerceAtLeast(0),working=false)
        var delivered=false
        alarm.schedule("$token/$due",due) {
            if(token==epoch && !delivered) {
                delivered=true
                val held=acquire() // Acquire before returning from BroadcastReceiver.onReceive.
                job=scope.launch {try {tick(token)}catch(c:CancellationException){throw c}catch(e:Exception){fail(e)}finally{release(held)}}
            }
        }
    }
    private suspend fun connect() {
        if(observer.state.value.status.startsWith("Storage stopped"))error(observer.state.value.status)
        if(observer.state.value.status.startsWith("Stopping"))withTimeout(12_000){observer.state.first {!it.active}}
        if(!observer.state.value.active)observer.start(address,HeartRateSource.INDEPENDENT_RING)
    }
    private suspend fun tick(token:Long) {
        var run=mutable.value.run ?: return
        if(token!=epoch || run.state!=HealthRunState.ACTIVE)return
        if(run.bootId!=boot)error("Phone restarted; resume required")
        val interval=run.intervalMinutes*60_000L
        val due=DaytimeSchedule.due(run.anchorElapsed,interval,run.nextIndex,elapsed())
        if(due==null){arm(token,run.anchorElapsed+run.nextIndex*interval);return}
        mutable.value=mutable.value.copy(working=true,status="Collecting scheduled reading",nextAt=null)
        fun attempt(index:Long)=HealthAttempt("${run.id}/${run.generation}/$index",run.id,run.generation,index,run.anchorAt+index*interval,run.anchorElapsed+index*interval,boot)
        for(index in due.missed) {
            currentCoroutineContext().ensureActive()
            val missed=attempt(index)
            if(store.claimAttempt(missed))store.finishAttempt(missed.id,HealthAttemptOutcome.MISSED,wall(),"Wake delivered after a newer slot became due")
        }
        val current=attempt(due.newest)
        run=run.copy(nextIndex=due.newest+1,updatedAt=wall())
        store.saveRun(run);currentCoroutineContext().ensureActive()
        mutable.value=mutable.value.copy(run=run)
        connect()
        observer.requests.perform(current)
        currentCoroutineContext().ensureActive()
        if(token!=epoch)return
        val result=store.getAttempt(current.id)
        run=run.copy(updatedAt=wall())
        store.saveRun(run)
        currentCoroutineContext().ensureActive()
        mutable.value=mutable.value.copy(run=run)
        mutable.value=mutable.value.copy(working=false,status="Last slot: ${result?.outcome?.name?.lowercase() ?: "already recorded"}${result?.reason?.let {" - $it"} ?: ""}")
        // A sensor refusal is an honest gap, not revocation of continuous collection.
        arm(token,due.nextElapsed)
    }
    private fun acquire():PowerManager.WakeLock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PocketBotwin:HealthAttempt")
        .also {it.setReferenceCounted(false);it.acquire(120_000);leases.add(it)}
    private fun release(held:PowerManager.WakeLock){if(held.isHeld)held.release();leases.remove(held)}
    private fun release(){leases.toList().forEach(::release)}
    private fun fail(e:Exception) {
        ++epoch;alarm.cancel();job?.cancel();manual?.cancel();release();observer.stop("Daytime collection stopped: ${e.message}")
        val run=mutable.value.run?.copy(state=HealthRunState.INTERRUPTED,reason=(e.message ?: "Failure").take(1000),updatedAt=wall())
        mutable.value=HealthScheduleState(run=run,status="Resume required: ${e.message}")
        if(run!=null)scope.launch {try {store.saveRun(run)}catch(_:Exception){/* Original storage error remains visible. */}}
    }
}
