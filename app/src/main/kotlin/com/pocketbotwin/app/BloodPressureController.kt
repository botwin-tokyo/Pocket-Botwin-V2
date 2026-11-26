package com.pocketbotwin.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.pocketbotwin.adapter.ihealth.Kn550LtProtocol as Protocol
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.security.SecureRandom
import java.time.*
import java.util.concurrent.ConcurrentHashMap

data class BloodPressureCandidate(val address:String,val rssi:Int)
data class BloodPressureState(val busy:Boolean=false,val message:String="Ready to sync your iHealth Track Pro",val candidates:List<BloodPressureCandidate> = emptyList())
@SuppressLint("MissingPermission")
class BloodPressureController(private val context:Context,val store:BloodPressureStore) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutable=MutableStateFlow(BloodPressureState());val state=mutable.asStateFlow()
    private var job:Job?=null
    @Volatile private var owned:BloodPressureGattSession?=null
    fun permitted()=if(Build.VERSION.SDK_INT>=31)listOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT).all {context.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED} else context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
    private fun message(text:String){mutable.update {it.copy(message=text)}}
    fun stop(){job?.cancel();owned?.close();mutable.update {it.copy(busy=false,message="Sync stopped. Saved readings are preserved.")};context.stopService(Intent(context,BloodPressureSyncService::class.java))}
    @Synchronized fun sync(candidate:BloodPressureCandidate?=null) {
        if(job?.isCompleted==false)return
        if(!permitted()){message("Allow Nearby devices to sync your monitor");return}
        if(candidate!=null && candidate !in state.value.candidates){message("Scan for the monitor first");return}
        try {context.startForegroundService(Intent(context,BloodPressureSyncService::class.java))}
        catch(_:Exception){message("Keep PocketBotwin visible and try syncing again");return}
        mutable.value=BloodPressureState(true,"Press the list/memory button on the monitor. No new measurement is needed.")
        job=scope.launch {
            try {
                val selected=candidate?:discover()?:return@launch
                withTimeout(120_000){capture(selected.address)}
            }catch(e:TimeoutCancellationException){message("Monitor timed out. Saved readings remain available. Press its memory button and retry.")}
            catch(e:CancellationException){throw e}
            catch(e:Exception){message(e.message?:"Monitor sync failed; saved readings are preserved")}
            finally {owned?.close();owned=null;mutable.update {it.copy(busy=false)};context.stopService(Intent(context,BloodPressureSyncService::class.java))}
        }
    }
    private suspend fun discover():BloodPressureCandidate? {
        val adapter=context.getSystemService(BluetoothManager::class.java)?.adapter?:error("Bluetooth unavailable")
        check(adapter.isEnabled){"Turn Bluetooth on, then sync your monitor"}
        val scanner=adapter.bluetoothLeScanner?:error("Bluetooth scanner unavailable")
        val found=ConcurrentHashMap<String,BloodPressureCandidate>();val failure=CompletableDeferred<Int>()
        val remembered=store.snapshot().address
        val callback=object:ScanCallback() {
            override fun onScanFailed(errorCode:Int){failure.complete(errorCode)}
            override fun onScanResult(callbackType:Int,result:ScanResult) {
                val record=result.scanRecord?:return
                if(record.deviceName!="KN-550LT" && record.serviceUuids.orEmpty().none {it.uuid.toString()==Protocol.SERVICE})return
                if(found.size<16 || found.containsKey(result.device.address))found[result.device.address]=BloodPressureCandidate(result.device.address,result.rssi)
            }
        }
        try {
            val filters=buildList {
                add(ScanFilter.Builder().setDeviceName("KN-550LT").build())
                add(ScanFilter.Builder().setServiceUuid(android.os.ParcelUuid.fromString(Protocol.SERVICE)).build())
                remembered?.let {add(ScanFilter.Builder().setDeviceAddress(it).build())}
            }
            scanner.startScan(filters,ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),callback)
            val until=android.os.SystemClock.elapsedRealtime()+90_000
            var firstSeen:Long?=null
            while(android.os.SystemClock.elapsedRealtime()<until) {
                delay(150)
                if(failure.isCompleted)error("Bluetooth scan failed (${failure.await()})")
                val candidates=found.values.toList()
                if(remembered!=null)candidates.firstOrNull {it.address==remembered}?.let {return it}
                if(candidates.isNotEmpty() && firstSeen==null)firstSeen=android.os.SystemClock.elapsedRealtime()
                if(firstSeen!=null && android.os.SystemClock.elapsedRealtime()-firstSeen>=1500) {
                    if(remembered==null && candidates.size==1)return candidates.single()
                    mutable.value=BloodPressureState(false,"Choose your KN-550LT monitor",candidates.sortedByDescending {it.rssi});return null
                }
            }
            message("Monitor not found. Press its list/memory button, then tap Sync monitor.");return null
        }finally{runCatching {scanner.stopScan(callback)}}
    }
    private suspend fun capture(address:String) {
        message("Connecting to your blood-pressure monitor")
        val link=BloodPressureGattSession(context,address);owned=link
        link.open()
        val model=link.read("0000180a-0000-1000-8000-00805f9b34fb","00002a24-0000-1000-8000-00805f9b34fb").toString(Charsets.US_ASCII).trim('\u0000',' ')
        require(model=="KN-550LT"){"This monitor model is not supported"}
        link.subscribe()
        val decoder=Protocol.Decoder();val queued=ArrayDeque<Protocol.Response>();var sequence=0
        suspend fun send(command:Int,payload:ByteArray=byteArrayOf()) {
            link.command(Protocol.frame(command,payload,sequence));sequence=(sequence+2) and 255
        }
        suspend fun receive(vararg expected:Int):ByteArray=withTimeout(15_000) {
            while(true) {
                if(queued.isEmpty()) {
                    val (bytes,_)=link.notifications.receive()
                    queued.addAll(decoder.feed(bytes))
                }
                while(queued.isNotEmpty()) {
                    val reply=queued.removeFirst()
                    if(reply.command==0xfe)error("Monitor authentication failed")
                    if(reply.command==0x38)error("Monitor reported an error; saved readings are preserved")
                    if(reply.command in expected)return@withTimeout reply.payload
                }
            }
            @Suppress("UNREACHABLE_CODE") error("No response")
        }
        val r1=ByteArray(16).also {SecureRandom().nextBytes(it)}.map { (it.toInt() and 127).toByte() }.toByteArray()
        send(0xfa,r1);val challenge=receive(0xfb)
        send(0xfc,Protocol.challengeResponse(r1,challenge));receive(0xfd)
        suspend fun history():List<Protocol.Reading> {
            send(0x40,byteArrayOf(1,0,0));val count=receive(0x40)
            require(count.size>=3){"Invalid monitor history count"}
            val total=(count[1].toInt() and 255)+((count[2].toInt() and 255) shl 8)
            require(total<=240){"Monitor history exceeds the supported limit"}
            val bytes=java.io.ByteArrayOutputStream()
            if(total>0)for(page in 0..240) {
                send(0x4a,byteArrayOf(1,0,0));val data=receive(0x4a)
                require(data.size>=2){"Invalid monitor history response"}
                bytes.write(data,2,data.size-2)
                require(bytes.size()<=total*11){"Monitor history count changed; retry sync"}
                if(data[1].toInt()==0)break
            }
            require(bytes.size()==total*11){"Incomplete monitor history; clock left unchanged"}
            // Atomic snapshot survives a later clock-write/readback failure.
            val file=android.util.AtomicFile(File(context.noBackupFilesDir,"blood-pressure-last-history.bin"))
            val out=file.startWrite();try{out.write(bytes.toByteArray());file.finishWrite(out)}catch(e:Exception){file.failWrite(out);throw e}
            return Protocol.decodeHistory(bytes.toByteArray())
        }
        send(0x62);val oldTime=receive(0x62)
        val oldClock=Protocol.decodeClockResponse(oldTime)
        val zone=ZoneId.systemDefault();val beforeNow=LocalDateTime.now(zone)
        val trusted=oldClock?.let {kotlin.math.abs(Duration.between(it,beforeNow).seconds)<=120}?:false
        message("Saving readings from monitor memory")
        val before=history()
        store.save(address,before,System.currentTimeMillis(),trusted)
        message("Updating and verifying the monitor clock")
        val target=LocalDateTime.now(zone).withNano(0)
        send(0x21,Protocol.timePayload(target));receive(0x21)
        send(0x62);val clockResponse=receive(0x62)
        File(context.noBackupFilesDir,"blood-pressure-clock-readback.bin").writeBytes(clockResponse)
        val clock=requireNotNull(Protocol.decodeClockResponse(clockResponse)){"Monitor returned an invalid clock"}
        require(kotlin.math.abs(Duration.between(clock,LocalDateTime.now(zone)).seconds)<=5){"Readings saved, but the monitor clock could not be verified. Retry sync."}
        store.clockVerified(address,clock,System.currentTimeMillis())
        val after=history();store.save(address,after,System.currentTimeMillis(),true,before)
        val uncertain=store.snapshot().readings.count {it.measuredAt==null}
        message("${after.size} saved reading${if(after.size==1) "" else "s"} synced. Monitor clock verified."+if(uncertain>0)" $uncertain older reading${if(uncertain==1) " needs" else "s need"} a confirmed date." else "")
    }
}
