package com.pocketbotwin.adapter.spirometer.mir

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** Foreground-app-owned transport. No cloud, global Bluetooth reset, automatic Start or firmware operations. */
class MirSpirometer(context:Context):AutoCloseable {
    private val context=context.applicationContext
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val operations=Mutex();private val capture=Mutex()
    private val mutable=MutableStateFlow(MirState());val state:StateFlow<MirState> = mutable.asStateFlow()
    @Volatile private var session:MirGattSession?=null
    private var reader:Job?=null;private var idle:Job?=null;private var deadline:Job?=null
    private var features=CompletableDeferred<Boolean>()
    private var decoder:MirTrialDecoder?=null
    private var lastEmission=0L
    fun permitted()=if(Build.VERSION.SDK_INT>=31)listOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT).all {context.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED}
        else context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
    @SuppressLint("MissingPermission")
    private fun checkPermission() {
        require(permitted()){ "Allow Nearby devices to connect your spirometer" }
        require(context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled==true){"Turn Bluetooth on to connect the spirometer"}
    }
    private suspend fun <T> action(block:suspend ()->T):T=operations.withLock {
        try {
            try {checkPermission()}catch(e:Exception) {
                if(state.value.recording)withContext(NonCancellable){interruptCapture("Bluetooth or permission unavailable");closeSession();mutable.update {it.copy(status="Disconnected")}}
                throw e
            }
            mutable.update {it.copy(error=null)};block()
        }
        catch(e:CancellationException){throw e}
        catch(e:Exception){mutable.update {it.copy(error=e.message?:"Spirometer operation failed")};throw e}
    }
    @SuppressLint("MissingPermission")
    suspend fun scan():List<MirCandidate> = action {
        require(!state.value.recording){"Stop the current test before scanning"}
        val scanner=context.getSystemService(BluetoothManager::class.java).adapter.bluetoothLeScanner?:error("Bluetooth scanning unavailable")
        val found=ConcurrentHashMap<String,MirCandidate>();val failed=CompletableDeferred<Int>()
        val callback=object:ScanCallback() {
            override fun onScanFailed(code:Int){failed.complete(code)}
            override fun onScanResult(type:Int,result:ScanResult) {
                val name=result.scanRecord?.deviceName?:result.device.name?:return
                val candidate=MirCodec.candidate(result.device.address,name,result.rssi)?:return
                if(found.size<32||found.containsKey(candidate.address))found[candidate.address]=candidate
            }
        }
        mutable.update {it.copy(scanning=true,status="Finding nearby spirometers")}
        try {
            scanner.startScan(null,ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),callback)
            repeat(16){delay(500);if(failed.isCompleted)error("Spirometer scan failed (${failed.await()})")}
            found.values.sortedBy {it.name}.also {list->mutable.update {it.copy(candidates=list,status=if(list.isEmpty())"No Smart device found. Close its screen in MIR and try again." else "Choose your spirometer")}}
        }finally {runCatching {scanner.stopScan(callback)};mutable.update {it.copy(scanning=false)}}
    }
    suspend fun connect(candidate:MirCandidate)=action {
        require(!state.value.recording){"Stop the current test before changing devices"}
        require(MirCodec.candidate(candidate.address,candidate.name,candidate.rssi)==candidate){"Unsupported device advertisement"}
        closeSession();mutable.update {it.copy(device=null,status="Connecting to spirometer")}
        val owned=MirGattSession(context,candidate.address);session=owned;features=CompletableDeferred()
        var stage="Bluetooth connection and service discovery"
        try {
            owned.open()
            stage="device information"
            val step=owned.read(MirCodec.SERVICE,MirCodec.STEP).firstOrNull()?.toInt()?.and(255)?:error("Volume step unavailable")
            val software=owned.read(MirCodec.INFO_SERVICE,MirCodec.SOFTWARE).toString(Charsets.UTF_8).trim('\u0000',' ')
            val model=owned.read(MirCodec.INFO_SERVICE,MirCodec.MODEL).toString(Charsets.UTF_8).trim('\u0000',' ')
            val firmware=owned.read(MirCodec.INFO_SERVICE,MirCodec.FIRMWARE).toString(Charsets.UTF_8).trim('\u0000',' ')
            val battery=runCatching {owned.read(MirCodec.BATTERY_SERVICE,MirCodec.BATTERY).firstOrNull()?.toInt()?.and(255)?.takeIf {it in 0..100}}.getOrNull()
            require(model=="G1"&&software=="3.3"&&step in 1..255){"This model/software is outside the verified G1 / 3.3 profile"}
            reader=scope.launch {receive(owned,step)}
            stage="notification setup"
            owned.subscribe()
            stage="FVC Plus capability check"
            try {owned.command(MirCodec.queryFeatures())}
            catch(e:Exception) {
                if(e is CancellationException)throw e
                val reply=if(features.isCompleted)runCatching {"received(enabled=${features.await()})"}.getOrElse {"invalid"} else "not received"
                throw IllegalStateException("${e.message}; feature reply $reply; model=$model software=$software firmware=$firmware",e)
            }
            val enabled=withTimeout(5000){features.await()}
            mutable.update {it.copy(device=MirDevice(candidate.address,"SPIROBANK SMART",candidate.serial,model,firmware,software,battery,step,candidate.protocol,enabled),status=if(enabled)"Connected; ready for FVC Plus" else "Connected; FVC Plus is not enabled on this device",error=null)}
            armIdle()
        }catch(e:Exception){closeSession();mutable.update {it.copy(status="Disconnected",device=null)};if(e is TimeoutCancellationException)throw IllegalStateException("Timed out during $stage. Keep the spirometer nearby and reconnect.",e);throw e}
    }
    /** Turbine type must be explicitly selected by the caller, matching the installed turbine. */
    suspend fun start(turbine:MirTurbine)=action {
        require(!state.value.recording){"A test is already running"}
        val device=state.value.device?:error("Connect your spirometer first")
        require(device.fvcPlusEnabled){"FVC Plus is not enabled on this device"}
        val owned=session?.takeIf {it.alive}?:error("Reconnect the spirometer")
        idle?.cancel();idle=null
        capture.withLock {decoder=MirTrialDecoder(device.volumeStepMl,System.currentTimeMillis());lastEmission=0;mutable.update {it.copy(recording=true,captureAccepted=false,currentTrial=decoder!!.snapshot(),status="Starting FVC Plus")}}
        try {
            owned.command(MirCodec.startFvcPlus(turbine))
            mutable.update {it.copy(captureAccepted=true,status="Recording; follow the spirometer maneuver instructions")}
            deadline=scope.launch {delay(180_000);deadline=null;runCatching {stop()}}
        }catch(e:Exception){withContext(NonCancellable){withTimeoutOrNull(2500){runCatching {owned.command(MirCodec.stop())}};interruptCapture("Start outcome unknown; reconnect before another test");closeSession();mutable.update {it.copy(status="Disconnected")}};throw e}
    }
    suspend fun stop()=action {
        if(!state.value.recording)return@action
        deadline?.cancel();deadline=null
        try {
            val owned=session?.takeIf {it.alive}?:error("Spirometer disconnected")
            owned.command(MirCodec.stop())
            // Permit already-in-flight final result packets to arrive, without declaring completion on ACK.
            delay(350)
            interruptCapture("Stopped before a complete result arrived")
            mutable.update {it.copy(status="Test stopped; review the captured trial")};armIdle()
        }catch(e:Exception){withContext(NonCancellable){interruptCapture("Stop outcome unknown; captured data retained");closeSession();mutable.update {it.copy(status="Disconnected")}};throw e}
    }
    suspend fun disconnect()=operations.withLock {
        deadline?.cancel();deadline=null
        if(state.value.recording) {
            // An explicit disconnect is also a stop request. Do not retry an ambiguous stop.
            withContext(NonCancellable) {withTimeoutOrNull(2500){runCatching {session?.command(MirCodec.stop())}}}
            interruptCapture("Disconnected before a complete result arrived")
        }
        closeSession();mutable.update {it.copy(status="Disconnected",recording=false)}
    }
    private suspend fun receive(owned:MirGattSession,step:Int) {
        val setupAssembler=MirFrameAssembler {if(!features.isCompleted)features.completeExceptionally(IllegalStateException(it))}
        try {
            for((bytes,at) in owned.notifications) {
                if(session!==owned)break
                if(!features.isCompleted)setupAssembler.append(bytes).filter {(it[1].toInt() and 255)==0xb6}.forEach {features.complete(MirCodec.featureEnabled(it))}
                capture.withLock {
                    if(!state.value.recording)return@withLock
                    var current=decoder?:return@withLock
                    if(current.hasEnded) {
                        // A new valid live-data frame starts the next maneuver; no new Start command is sent.
                        val newManeuver=bytes.size==18&&MirCodec.valid(bytes)&&(bytes[1].toInt() and 255) in setOf(0x05,0x18)&&MirCodec.u16(bytes,2)!=65535
                        if(!newManeuver)return@withLock
                        current=MirTrialDecoder(step,at);decoder=current
                    }
                    current.consumeNotification(bytes,at)
                    if(current.hasEnded||at-lastEmission>=100) {
                        val trial=current.snapshot()
                        lastEmission=at
                        mutable.update {old->old.copy(currentTrial=trial,trials=if(trial.endedAt!=null)(old.trials.filterNot {it.id==trial.id}+trial).takeLast(50) else old.trials,status=if(trial.complete)"Trial received; review or perform another maneuver" else old.status)}
                    }
                }
            }
            if(session===owned)throw IllegalStateException("Spirometer connection closed")
        }catch(e:CancellationException){throw e}
        catch(e:Exception) {
            if(session===owned) {
                interruptCapture(e.message?:"Capture interrupted")
                owned.close();mutable.update {it.copy(status="Disconnected",error=e.message?:"Spirometer disconnected")}
                if(!features.isCompleted)features.completeExceptionally(e)
            }
        }
    }
    private suspend fun interruptCapture(reason:String)=capture.withLock {
        decoder?.let {d->d.interrupt(System.currentTimeMillis(),reason);val trial=d.snapshot();mutable.update {it.copy(recording=false,currentTrial=trial,trials=(it.trials.filterNot {old->old.id==trial.id}+trial).takeLast(50))}}
        mutable.update {it.copy(recording=false,captureAccepted=false)}
    }
    private fun armIdle(){idle?.cancel();idle=scope.launch {delay(120_000);idle=null;if(!state.value.recording)disconnect()}}
    private fun closeSession(){idle?.cancel();idle=null;val owned=session;session=null;reader?.cancel();reader=null;owned?.close()}
    /** Final owner disposal only. Use suspend disconnect() for normal UI navigation so partial capture is published. */
    override fun close(){deadline?.cancel();closeSession();scope.cancel()}
}
