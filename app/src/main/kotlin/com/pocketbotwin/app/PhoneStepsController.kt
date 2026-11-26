package com.pocketbotwin.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.*
import java.util.UUID

class PhoneStepsController(private val context:Context,
    private val store:PhoneStepsStore=PhoneStepsStore(context),
    private val provider:PhoneStepsProvider=LocalPhoneStepsProvider(context),
) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutex=Mutex()
    private val ready=CompletableDeferred<Unit>()
    private val mutable=MutableStateFlow(PhoneStepsState())
    val state:StateFlow<PhoneStepsState> = mutable.asStateFlow()
    init {scope.launch {
        try {publish();if(state.value.settings.enabled || state.value.settings.stopPending)PhoneStepsWorker.schedule(context);ready.complete(Unit)}
        catch(e:Exception){mutable.update {it.copy(message="Step storage is unavailable. Existing history was kept.")};ready.completeExceptionally(e)}
    }}
    fun startRecording() {scope.launch {enable()}}
    fun finishPause() {scope.launch {refresh()}}
    fun stopRecording() {scope.launch {pause()}}
    fun changeGoal(goal:Int) {scope.launch {setGoal(goal)}}
    fun permissionGranted()=ContextCompat.checkSelfPermission(context,Manifest.permission.ACTIVITY_RECOGNITION)==PackageManager.PERMISSION_GRANTED
    private fun publish(message:String?=null) {
        val settings=store.settings();val days=store.days()
        mutable.update {it.copy(settings=settings,days=days,lastSync=days.maxOfOrNull {d->d.updatedAt} ?: 0,
            message=message ?: if(settings.enabled)"Phone recording enabled" else if(settings.stopPending)"Finishing pause..." else "Phone steps paused")}
    }
    private suspend fun action(block:suspend ()->Boolean):Boolean=withContext(Dispatchers.IO) {
        try {ready.await();mutex.withLock {
            mutable.update {it.copy(busy=true)}
            try {block()}
            catch(e:TimeoutCancellationException){publish("Step service timed out. Saved history is unchanged; retry queued.");true}
            catch(c:CancellationException){throw c}
            catch(_:SecurityException){publish("Allow Physical activity to resume phone steps.");false}
            catch(_:Exception){publish("Could not update phone steps. Saved history is kept; tap Refresh to retry.");true}
            finally {mutable.update {it.copy(busy=false)}}
        }} catch(c:CancellationException){throw c}catch(_:Exception){false}
    }
    suspend fun enable():Boolean=action {
        if(!permissionGranted()){publish("Allow Physical activity to enable phone steps.");return@action false}
        if(!provider.available()){publish("Update or enable Google Play services to use phone steps.");return@action false}
        var s=store.settings()
        if(s.stopPending){provider.unsubscribe();s=s.copy(stopPending=false);store.updateSettings(s)}
        if(!s.enabled) {
            s=s.copy(enabled=true,session=UUID.randomUUID().toString(),startedAt=System.currentTimeMillis(),
                stoppedAt=0,subscribed=false,zone=ZoneId.systemDefault().id)
            store.updateSettings(s)
        }
        PhoneStepsWorker.schedule(context)
        collectLocked()
    }
    suspend fun refresh():Boolean=action {collectLocked()}
    private suspend fun collectLocked():Boolean {
        var s=store.settings()
        if(s.stopPending) {
            provider.unsubscribe();store.updateSettings(s.copy(stopPending=false));PhoneStepsWorker.cancel(context)
            publish("Phone steps paused. Saved history is kept.");return false
        }
        if(!s.enabled){publish();return false}
        if(!permissionGranted()){publish("Physical activity permission is off. Saved history is kept.");return false}
        if(!provider.available()){publish("Google Play services is unavailable. Saved history is kept.");return true}
        if(!s.subscribed){provider.subscribe();s=s.copy(subscribed=true);store.updateSettings(s)}
        val now=System.currentTimeMillis();val zone=ZoneId.of(s.zone)
        val today=Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val began=Instant.ofEpochMilli(s.startedAt).atZone(zone).toLocalDate()
        val last=store.days().filter {it.session==s.session}.maxOfOrNull {it.updatedAt}
        val earliest=maxOf(began,today.minusDays(9),last?.let {Instant.ofEpochMilli(it).atZone(zone).toLocalDate().minusDays(1)} ?: began)
        val snapshots=mutableListOf<PhoneStepDay>()
        var date=earliest
        while(!date.isAfter(today)) {
            val a=maxOf(s.startedAt,date.atStartOfDay(zone).toInstant().toEpochMilli())
            val z=minOf(now,date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
            if(z>a) {
                val day=PhoneStepDay(s.session,date.toString(),s.zone,a,z,provider.read(a,z),now)
                validateStepDay(day);snapshots+=day
            }
            date=date.plusDays(1)
        }
        store.replaceDays(snapshots)
        publish("Phone steps updated - carry your phone to count")
        return false
    }
    suspend fun pause():Boolean=action {
        val s=store.settings()
        // Pull the latest available steps before ending the provider subscription.
        var savedFinal=true
        if(s.enabled && s.subscribed && permissionGranted()) {
            try {collectLocked()}
            catch(_:TimeoutCancellationException){savedFinal=false}
            catch(c:CancellationException){throw c}
            catch(_:Exception){savedFinal=false}
        }
        // Persist the stop intent before the external unsubscribe; a worker retries interrupted stops.
        store.updateSettings(s.copy(enabled=false,stopPending=s.subscribed || s.enabled,stoppedAt=System.currentTimeMillis()))
        PhoneStepsWorker.schedule(context)
        val retry=collectLocked()
        if(!savedFinal && !retry)publish("Paused. The final refresh failed; history is saved through the last successful update.")
        retry
    }
    suspend fun setGoal(goal:Int):Boolean=action {
        require(goal in 100..100000);store.updateSettings(store.settings().copy(goal=goal));publish();false
    }
}
