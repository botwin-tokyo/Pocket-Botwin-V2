package com.pocketbotwin.app
import android.content.Context
import android.content.Intent
import com.pocketbotwin.adapter.spirometer.mir.*
import com.pocketbotwin.feature.breathing.BreathingStore
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class BreathingController(private val context:Context) {
    val openSession=MutableStateFlow<String?>(null)
    val store=BreathingStore(context);val transport=MirSpirometer(context)
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val saving=Mutex();private var sessionId:String?=null;private var at=0L
    private val mutable=MutableStateFlow("");val notice=mutable.asStateFlow()
    private var lastSaved=0L
    private var autoStoppedTrial:String?=null
    init {scope.launch {runCatching {store.load()}.onFailure {mutable.value="Breathing storage unavailable; existing data retained"}}
        scope.launch {transport.state.collect {state->
            if(sessionId!=null&&(System.currentTimeMillis()-lastSaved>1200||!state.recording))runCatching {checkpoint()}.onFailure {mutable.value="Capture could not be saved: ${it.message}"}
            if(!state.recording)context.stopService(Intent(context,BreathCaptureService::class.java))
            val complete=state.currentTrial?.takeIf {it.complete}
            if(state.recording&&state.captureAccepted&&complete!=null&&autoStoppedTrial!=complete.id) {
                autoStoppedTrial=complete.id
                action {stop()}
            }
        }}
    }
    fun action(block:suspend ()->Unit){scope.launch {try {block()}catch(e:TimeoutCancellationException){mutable.value="Spirometer timed out. Wake the device and reconnect before starting a test."}catch(e:CancellationException){throw e}catch(e:Exception){mutable.value=e.message?:"Operation failed"}}}
    suspend fun start(turbine:MirTurbine,newSession:Boolean) {
        if(newSession||sessionId==null){sessionId=UUID.randomUUID().toString();at=System.currentTimeMillis()}
        context.startForegroundService(Intent(context,BreathCaptureService::class.java))
        try {transport.start(turbine);mutable.value="Recording. Stop whenever needed; saved results retain quality and source."}
        catch(e:Exception){context.stopService(Intent(context,BreathCaptureService::class.java));throw e}
    }
    suspend fun stop(){try {transport.stop();checkpoint();mutable.value=if(transport.state.value.currentTrial?.complete==true)"Test saved. Open your result to review charts and add notes." else "Stopped. Partial data saved; this is not a complete test."}finally {context.stopService(Intent(context,BreathCaptureService::class.java))}}
    fun reviewLatest(){sessionId?.let {openSession.value=it}}
    suspend fun checkpoint()=saving.withLock {
        val id=sessionId?:return@withLock;val state=transport.state.value
        val all=(state.trials+listOfNotNull(state.currentTrial)).distinctBy {it.id}.filter {it.startedAt>=at}
        if(all.isEmpty())return@withLock
        val old=store.get(id);val trials=all.map(::breathTrial)
        store.saveCapture(BreathSession(id,at,title=old?.title?:"Spirometer session",source="MIR_BLE",device=state.device?.let {"${it.name} ${it.model}"}.orEmpty(),firmware=state.device?.firmware.orEmpty(),trials=trials,notes=old?.notes.orEmpty(),tags=old?.tags.orEmpty(),status=if(state.recording||trials.none {it.complete})"INTERRUPTED" else "SAVED",updatedAt=System.currentTimeMillis()))
        lastSaved=System.currentTimeMillis()
    }
    fun setNotice(message:String){mutable.value=message}
}
fun breathTrial(t:MirTrial)=BreathTrial(t.id,t.startedAt,t.metrics,t.flowVolume.map {BreathPoint(it.x,it.y)},t.volumeTime.map {BreathPoint(it.x,it.y)},"Device quality code: ${t.qualityCode?:"unavailable"}; not clinically classified",t.complete,t.warnings+listOf(t.curveProvenance),t.rawPackets.map {"${it.receivedAt}:${it.hex}"})
