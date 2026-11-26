package com.pocketbotwin.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.pocketbotwin.adapter.scale.*
import com.pocketbotwin.core.contracts.BodyCompositionRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ScaleCandidate(val address:String,val name:String,val rssi:Int)
data class ScaleLiveState(val status:String="Scale disconnected",val busy:Boolean=false,val candidates:List<ScaleCandidate> = emptyList())
/** Owns only this scale connection. Never changes adapter state or any ring/spirometer session. */
@SuppressLint("MissingPermission")
class ScaleController(private val context:Context,private val store:BodyCompositionRepository) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutable=MutableStateFlow(ScaleLiveState());val state=mutable.asStateFlow()
    private var job:Job?=null;private var session:ScaleGattSession?=null;private var generation=0L
    fun permitted()=if(Build.VERSION.SDK_INT>=31)listOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT).all {context.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED} else context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
    private fun adapter()=context.getSystemService(BluetoothManager::class.java)?.adapter?.also {require(it.isEnabled){"Turn Bluetooth on to find your scale"}}?:error("Bluetooth unavailable")
    private val diagnosticLock=Any()
    private fun trace(text:String)=synchronized(diagnosticLock) {
        runCatching {val file=java.io.File(context.filesDir,"scale-last-attempt.txt");if(file.length()<131072)file.appendText("${System.currentTimeMillis()} $text\n")};Unit
    }
    fun message(text:String){trace(text);mutable.update {it.copy(status=text)}}
    fun stop(){trace("User stopped; last status: ${state.value.status}");generation++;job?.cancel();session?.close();session=null;mutable.update {it.copy(busy=false,candidates=emptyList(),status="Scale session stopped")};context.stopService(Intent(context,ScaleCaptureService::class.java))}
    private fun run(block:suspend ()->Unit) {
        if(job?.isActive==true)return
        val token=++generation
        synchronized(diagnosticLock){runCatching {java.io.File(context.filesDir,"scale-last-attempt.txt").writeText("")}}
        trace("Begin weigh-in")
        job=scope.launch {
            try {require(permitted()){"Allow Nearby devices to use your scale"};block()}
            catch(e:TimeoutCancellationException){message("Scale timed out. Wake it, close FitIndex and reconnect.")}
            catch(e:CancellationException){throw e}
            catch(e:Exception){message(e.message?:"Scale connection failed")}
            finally {if(token==generation){session?.close();session=null;mutable.update {it.copy(busy=false)};context.stopService(Intent(context,ScaleCaptureService::class.java))}}
        }
    }
    fun scan()=run {
        require(store.snapshot().profile!=null){"Create a profile first"}
        mutable.value=ScaleLiveState("Step onto the scale barefoot now and stay still. Waiting for it to wake...",true)
        context.startForegroundService(Intent(context,ScaleCaptureService::class.java))
        val remembered=store.snapshot().preferences.address
        val scanner=adapter().bluetoothLeScanner?:error("Bluetooth scanning unavailable")
        val found=ConcurrentHashMap<String,ScaleCandidate>();val failed=CompletableDeferred<Int>()
        val diagnosticAdvertisements=ConcurrentHashMap.newKeySet<String>()
        val callback=object:ScanCallback() {
            override fun onScanFailed(code:Int){failed.complete(code)}
            override fun onScanResult(type:Int,result:ScanResult) {
                val record=result.scanRecord?:return
                val name=record.deviceName?:result.device.name?:"QN-Scale"
                val data=record.getManufacturerSpecificData(0xffff)?:return
                // Actual target advertises FFE0 but uses FFF0 GATT; don't filter by GATT UUID.
                if(data.size>=2&&data[0].toInt()==8&&(data[1].toInt() and 255)==0xa1) {
                    val hex=data.joinToString(""){"%02x".format(it.toInt() and 255)}
                    if(diagnosticAdvertisements.size<32&&diagnosticAdvertisements.add(hex))trace("Scale advertisement: $hex")
                }
                if(!QnScaleSetup.matchesAdvertisement(0xffff,data,result.device.address))return
                if(found.size<16||found.containsKey(result.device.address))found[result.device.address]=ScaleCandidate(result.device.address,name,result.rssi)
            }
        }
        var selected:ScaleCandidate?=null
        try {
            scanner.startScan(null,ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),callback)
            val deadline=android.os.SystemClock.elapsedRealtime()+90_000
            while(android.os.SystemClock.elapsedRealtime()<deadline) {
                delay(150)
                if(failed.isCompleted)error("Scale scan failed (${failed.await()})")
                val candidates=found.values.toList()
                selected=if(remembered!=null)candidates.firstOrNull {it.address.equals(remembered,true)} else candidates.singleOrNull()
                if(selected!=null)break
                if(remembered==null&&candidates.size>1){mutable.value=ScaleLiveState("More than one scale found. Choose yours once.",false,candidates);return@run}
            }
        }finally {runCatching {scanner.stopScan(callback)}}
        selected?.let {openCapture(it)}?:message("The scale wasn't detected. Tap Weigh in and step on again; keep FitIndex closed.")
    }
    fun connect(candidate:ScaleCandidate)=run {
        require(state.value.candidates.any {it.address==candidate.address}){"Scan for your scale first"}
        openCapture(candidate)
    }
    private suspend fun openCapture(candidate:ScaleCandidate) {
        val snapshot=store.snapshot();val profile=snapshot.profile?:error("Choose a profile first")
        profile.validate();val age=profile.age(System.currentTimeMillis(),ZoneId.systemDefault())
        require(age in 18..80 && profile.heightCm in 50.0..240.0){"The supported composition profile requires age 18-80 and height 50-240 cm"}
        mutable.update {it.copy(busy=true,candidates=emptyList(),status="Scale found. Stay on it and keep still while it connects.")}
        context.startForegroundService(Intent(context,ScaleCaptureService::class.java))
        val owned=ScaleGattSession(context,candidate.address);session=owned
        trace("Opening GATT")
        owned.open();trace("GATT services discovered")
        owned.subscribe();trace("Notifications subscribed")
        capture(owned,candidate,profile,snapshot.preferences)
    }
    private suspend fun capture(owned:ScaleGattSession,candidate:ScaleCandidate,profile:BiometricProfile,prefs:ScalePreferences) {
        val frames=ArrayDeque<String>()
        fun retain(bytes:ByteArray){if(frames.size==256)frames.removeFirst();val hex=bytes.joinToString(""){"%02x".format(it.toInt() and 255)};frames.addLast(hex);trace("RX $hex")}
        val (hello,helloAt)=withTimeout(10_000){owned.notifications.receive()};retain(hello)
        require(QnScaleSetup.qualifiesHello(hello,candidate.address)){"Scale firmware/identity differs from the verified device; no setup command sent"}
        val protocol=ScaleProtocolSession(ScaleProtocolConfig(ScaleProtocolFamily.MAIN))
        val identity=protocol.accept(hello,helloAt) as? ScaleProtocolEvent.Hello?:error("Invalid scale greeting")
        val id=identity.deviceId
        val inbox=QnStartupInbox(candidate.address,id)
        suspend fun awaitReply(reply:QnStartupInbox.Reply)=withTimeout(8000) {
            while(true) {
                val (bytes,at)=owned.notifications.receive();retain(bytes)
                if(inbox.accept(reply,bytes,at))break
            }
        }
        val unit=if(prefs.pounds)QnScaleSetup.Unit.POUND else QnScaleSetup.Unit.KILOGRAM
        val sex=if(profile.sex=="male")QnScaleSetup.ProfileSex.SDK_SEX_1 else QnScaleSetup.ProfileSex.SDK_OTHER_SEX
        owned.command(QnScaleSetup.profile(id,unit,profile.heightCm.toInt(),profile.age(helloAt,ZoneId.systemDefault()),sex))
        awaitReply(QnStartupInbox.Reply.PROFILE)
        owned.command(QnScaleSetup.time(id,System.currentTimeMillis(),QnScaleSetup.TimeOrigin.LEGACY_EAST_EIGHT))
        awaitReply(QnStartupInbox.Reply.CLOCK)
        store.preferences(store.snapshot().preferences.copy(address=candidate.address))
        message("Connected. Stay still on the scale while weight and body composition are measured.")
        withTimeout(120_000) {
            while(true) {
                val queued=inbox.poll()
                val (bytes,at)=if(queued!=null)queued.bytes to queued.at else owned.notifications.receive().also {retain(it.first)}
                when(val event=protocol.accept(bytes,at)) {
                    is ScaleProtocolEvent.Weight->{
                        if(!event.complete) {
                            val mass=bodyDisplayValue(BodyMetric.WEIGHT,event.kilograms,prefs.pounds)
                            message("Measuring: %.1f %s. Keep still until saved.".format(mass,if(prefs.pounds)"lb" else "kg"))
                        } else {
                            val observation=ScaleObservation(UUID.randomUUID().toString(),candidate.address,"ES-26M-B (V2.0)",at,System.currentTimeMillis(),ZoneId.systemDefault().id,event.kilograms,true,
                                buildMap {event.rawResistance50?.let {put("raw50",it.toDouble())};event.rawResistance500?.let {put("raw500",it.toDouble())}},frames.toList(),"qn-08a1-main-v1")
                            val result=calculate(observation,profile,event)
                            trace("Saving completed result")
                            store.save(result)
                            trace("Result committed")
                            message(result.status+" You can step off now.")
                            // ACK only after durable storage; never delete scale history.
                            runCatching {owned.command(ScaleFrameCodec.acknowledgment(id,0x10))}
                            delay(250)
                            break
                        }
                    }
                    is ScaleProtocolEvent.Rejected->error("Scale packet rejected: ${event.reason}. No incomplete result saved.")
                    else->Unit
                }
            }
        }
    }
    private fun calculate(observation:ScaleObservation,profile:BiometricProfile,event:ScaleProtocolEvent.Weight):BodyMeasurement {
        if(event.resistance50==null) {
            return basicBodyMeasurement(observation,profile).copy(status="Weight and BMI saved. Full composition was unavailable; check barefoot contact and remain still next time.")
        }
        return try {
            // Empirical binding: exact 08a1/hello signature and captured profile reproduced all reference metrics
            // with native method 5. Catalogue and additional physical profiles remain separately unqualified.
            val calculated=FitIndexCalculator.measurement(observation,profile,FitIndexCalculator.Method.SINGLE_FREQUENCY_V2,requireNotNull(event.resistance50))
            val age=calculated.values.getValue(BodyMetric.METABOLIC_AGE)
            val presentation=FitIndexPresentation.metabolicAge(age.value.toInt(),newBodyAgeLogic=false)
            calculated.copy(values=calculated.values+(BodyMetric.METABOLIC_AGE to age.copy(value=presentation.value.toDouble(),algorithm=age.algorithm+"/"+presentation.algorithm,qualification=presentation.qualification)),status="Complete weigh-in saved locally. Composition values are estimates from the reference-matched method 5; metabolic age uses the native result.")
        } catch(e:IllegalArgumentException) {
            basicBodyMeasurement(observation,profile).copy(status="Weight and BMI saved. Composition inputs were outside the validated calculation range.")
        }
    }
}
