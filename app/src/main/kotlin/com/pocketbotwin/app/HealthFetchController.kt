package com.pocketbotwin.app

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable data class FetchMetricResult(val name:String,val status:String,val value:String?=null,val measuredAt:Long?=null,val detail:String="",val identity:String?=null,val kind:String?=null)
@Serializable data class HealthFetchState(val id:String="",val running:Boolean=false,val startedAt:Long=0,val completedAt:Long?=null,val message:String="Measure BPM and sync available ring history",val results:List<FetchMetricResult> = emptyList())
internal fun fetchHeartRateAttempt(id:String,wall:Long,elapsed:Long,boot:String)=HealthAttempt("$id/bpm",dueAt=wall,dueElapsed=elapsed,bootId=boot,origin="manual")

/** Reuses the existing collector and request mutex. No new Bluetooth client or sampling loop. */
class HealthFetchController(context:Context,private val root:AppCompositionRoot) {
    private val context=context.applicationContext
    private val prefs=this.context.getSharedPreferences("health_fetch",Context.MODE_PRIVATE)
    private val json=Json {encodeDefaults=true;ignoreUnknownKeys=true}
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutable=MutableStateFlow(runCatching {json.decodeFromString<HealthFetchState>(prefs.getString("state",null) ?: "{}")}.getOrDefault(HealthFetchState()).let {
        if(it.running)it.copy(running=false,message="Previous fetch interrupted. Saved readings retained.",results=it.results.map {r->if(r.status=="Pending" || r.status=="Measuring")r.copy(status="Interrupted") else r}) else it
    })
    val state=mutable.asStateFlow()
    private var job:Job?=null
    private fun save(value:HealthFetchState) {
        // Persist outcomes/references, not a second measurement store that could survive deletion.
        val referenceOnly=value.copy(results=value.results.map {it.copy(value=null)})
        check(prefs.edit().putString("state",json.encodeToString(referenceOnly)).commit()) {"Could not save fetch status"};mutable.value=value
    }
    private fun result(value:FetchMetricResult) {save(state.value.copy(results=state.value.results.filterNot {it.name==value.name}+value))}
    @Synchronized fun cancel() {job?.cancel()}
    @Synchronized fun start() {
        if(job?.isActive==true)return
        val started=System.currentTimeMillis()
        save(HealthFetchState(UUID.randomUUID().toString(),true,started,message="Preparing direct connection",results=ringHealthCapabilities.map {
            FetchMetricResult(it.metric,if(it.acquisition==MetricAcquisition.UNSUPPORTED) "Unsupported by ring" else "Pending")
        }))
        job=scope.launch {
            var wake:PowerManager.WakeLock?=null
            var history:Job?=null
            try {
                wake=context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PocketBotwin:FetchReadings").also {it.acquire(310000)}
                withTimeout(300000) {
                    val ready=withTimeoutOrNull(70000) {root.ringObserver.state.first {it.canMeasure}.canMeasure} ?: false
                    if(!ready) {
                        result(FetchMetricResult("Heart rate","Unavailable",detail="Direct connection not ready. Open Manage to resume collection."))
                        save(state.value.copy(message="No live connection; showing available saved history"))
                    } else {
                        result(FetchMetricResult("Heart rate","Measuring"))
                        val attempt=fetchHeartRateAttempt(state.value.id,System.currentTimeMillis(),SystemClock.elapsedRealtime(),workoutBoot(context))
                        root.ringObserver.requests.perform(attempt)
                        val saved=root.health.getAttempt(attempt.id)
                        val reading=saved?.readingId?.let {id->root.health.observeDay(started,System.currentTimeMillis()+1,1000).first().samples.firstOrNull {it.id==id}}
                        result(FetchMetricResult("Heart rate",saved?.outcome?.name?.lowercase()?.replace('_',' ') ?: "Unavailable",
                            reading?.bpm?.let {"$it bpm"},reading?.receivedAt,saved?.reason ?: "No attempt result",reading?.id,"live_bpm"))
                        save(state.value.copy(message="Downloading stored ring readings"))
                        val previous=root.sleepSync.state.value.lastSuccess
                        history=root.sleepSync.sync()
                        if(history==null) save(state.value.copy(message="Another history operation is active; showing saved readings"))
                        else {
                            history.join()
                            save(state.value.copy(message=if(root.sleepSync.state.value.lastSuccess!=previous) "History download finished; checking available results" else root.sleepSync.state.value.message))
                        }
                    }
                    val names=mapOf("Blood oxygen" to "oxygen_saturation","Skin temperature" to "skin_temperature_processed","HRV" to "rmssd","Respiration" to "respiration_rate","Stress" to "stress_score")
                    val now=System.currentTimeMillis()
                    for((name,kind) in names) {
                        val range=root.health.metrics.observeMetricKind(kind,now-62L*86400000,now+1).first()
                        val latest=range.observations.filter {it.qualified}.maxByOrNull {it.end}
                        result(if(latest==null)FetchMetricResult(name,"No valid history",detail="No qualified reading in the last 62 days. Ring history shows processing receipts.")
                            else FetchMetricResult(name,"History", "%.2f %s".format(latest.value,latest.unit ?: ""),latest.end,"Experimental · ${latest.device} · ${latest.statistic} · ${latest.decoderVersion}",latest.identity,kind))
                    }
                    result(FetchMetricResult("Sleep & activity","Sync outcome",detail=state.value.message))
                    save(state.value.copy(running=false,completedAt=System.currentTimeMillis(),message="Fetch finished. History timestamps are measurement times, not download times."))
                }
            } catch(c:CancellationException) {
                withContext(NonCancellable) {
                    history?.cancelAndJoin()
                    save(state.value.copy(running=false,completedAt=System.currentTimeMillis(),message="Fetch cancelled or timed out; saved results retained",results=state.value.results.map {if(it.status in listOf("Pending","Measuring"))it.copy(status="Interrupted") else it}))
                }
            } catch(e:Exception) {
                mutable.value=state.value.copy(running=false,completedAt=System.currentTimeMillis(),message="Fetch incomplete: ${e.message}",results=state.value.results.map {if(it.status in listOf("Pending","Measuring"))it.copy(status="Failed",detail=e.message ?: "Fetch failed") else it})
                runCatching {save(state.value)}
            } finally {wake?.let {if(it.isHeld)it.release()}}
        }
    }
}
