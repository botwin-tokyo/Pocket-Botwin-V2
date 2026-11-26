package com.pocketbotwin.app

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import com.pocketbotwin.adapter.ring.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.health.RoomSleepRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.LocalTime
import java.util.UUID

data class SleepSyncState(val running:Boolean=false,val message:String="Ready for experimental direct sleep sync",val automatic:Boolean=false,val lastSuccess:Long?=null,val window:SleepWindow=SleepWindow())

/** Service-backed single-owner transfer. Raw bytes are durable before application success ACK.
 * No per-chunk transport ACK is invented: inspected runtime captures use application ACKs.
 */
class RingSleepSync(context:Context,private val observer:RingObserverController,private val sleep:RoomSleepRepository,private val analysis:SleepAnalysis,
    private val metricIngestor:RingMetricIngestor?=null,private val nextHeartRate:()->Long?={null}) {
    private val context=context.applicationContext
    private val prefs=this.context.getSharedPreferences("sleep_sync",Context.MODE_PRIVATE)
    private val directory=File(this.context.noBackupFilesDir,"sleep-history")
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutable=MutableStateFlow(SleepSyncState(message=if(prefs.getBoolean("inProgress",false))"Previous sleep sync interrupted; original packets retained. Retry manually." else "Ready for experimental direct sleep sync",automatic=prefs.getBoolean("automatic",false),lastSuccess=prefs.getLong("success",0).takeIf {it>0},window=readWindow()))
    val state=mutable.asStateFlow()
    private var job:Job?=null
    @Synchronized fun setAutomatic(enabled:Boolean) {
        check(prefs.edit().putBoolean("automatic",enabled).commit())
        mutable.value=mutable.value.copy(automatic=enabled)
    }
    private fun readWindow():SleepWindow = runCatching {
        SleepWindow(LocalTime.parse(prefs.getString("bedtime","21:00")),LocalTime.parse(prefs.getString("wake","04:00")))
    }.getOrDefault(SleepWindow())
    @Synchronized fun setWindow(window:SleepWindow) {
        check(prefs.edit().putString("bedtime",window.bedtime.toString()).putString("wake",window.wake.toString()).commit())
        mutable.value=mutable.value.copy(window=window)
    }
    /** Phone unlock is an awake cue, not a measured ring sleep stage. Retain it while BLE is busy. */
    @Synchronized fun awakeOpportunity() {
        prefs.edit().putLong("awakeCue", System.currentTimeMillis()).apply()
        morningOpportunity()
    }
    /** Only an opportunity while the user-started foreground service is active, never a sleep filter. */
    @Synchronized fun morningOpportunity() {
        val now=ZonedDateTime.now()
        if(!state.value.automatic || state.value.running || analysis.state.value.running || !observer.state.value.canMeasure || observer.requests.owner.value!=null)return
        // Leave the two-minute history budget clear of the next scheduled BPM slot.
        if(nextHeartRate()?.let {it-now.toInstant().toEpochMilli() in -120_000..125_000}==true)return
        val day=prefs.getString("retryDay",null)
        val count=prefs.getInt("retryCount",0)
        if(!SleepDownloadSchedule.mayAttempt(now,state.value.window,state.value.lastSuccess,day,count,prefs.getLong("retryAt",0), now.toInstant().toEpochMilli()-prefs.getLong("awakeCue",0) in 0..900_000))return
        val wakeDay=SleepDownloadSchedule.opportunity(now,state.value.window)!!.toLocalDate().toString()
        // A busy coordinator or failed transfer consumes a bounded retry, not the day's success.
        check(prefs.edit().putString("retryDay",wakeDay).putInt("retryCount",if(day==wakeDay)count+1 else 1)
            .putLong("retryAt",now.toInstant().toEpochMilli()).remove("awakeCue").commit())
        sync()
    }
    @Synchronized fun cancel(){job?.cancel()}
    /** Re-decode durable payloads without a ring request, ACK, or cursor advancement. */
    @Synchronized fun recoverSaved() {
        if(job?.isActive==true || analysis.state.value.running)return
        mutable.value=mutable.value.copy(running=true,message="Recovering saved downloads")
        job=scope.launch {
            var added=0;var failed=0;var processed=0
            try {
                withTimeout(120000) {
                    for(dir in directory.listFiles().orEmpty().filter{it.isDirectory}) {
                        ensureActive()
                        val journal=File(dir,"packets.bin")
                        if(!journal.isFile)continue
                        val device=java.io.DataInputStream(journal.inputStream().buffered()).use {
                            require(it.readUTF()=="PocketBotwin-history-v1")
                            it.readUTF().also{address->require(android.bluetooth.BluetoothAdapter.checkBluetoothAddress(address))}
                        }
                        for(file in dir.listFiles().orEmpty().filter{it.name.matches(Regex("[0-9a-f]{64}\\.bin"))}) {
                            ensureActive()
                            try {
                                require(file.length() in 2..4L*1024*1024)
                                val bytes=file.readBytes()
                                require(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}==file.nameWithoutExtension)
                                added+=persist(RingHistoryCodec.decode(bytes),device);processed++
                            }catch(c:CancellationException){throw c}catch(_:Exception){failed++}
                        }
                    }
                }
                mutable.value=mutable.value.copy(message="Replayed $processed saved batches for all metrics; $added new sleep summaries; $failed batches unreadable. Check metric processing details. Originals retained.")
                if(analysis.state.value.ready)analysis.analyze()
            }catch(c:CancellationException){mutable.value=mutable.value.copy(message="Recovery interrupted; saved results retained")}
            catch(e:Exception){mutable.value=mutable.value.copy(message="Recovery incomplete: ${e.message}")}
            finally{mutable.value=mutable.value.copy(running=false)}
        }
    }
    private suspend fun persist(batch:RingHistoryBatch,device:String):Int {
        metricIngestor?.ingest(batch,device)
        // Original transfer bytes remain archived; impossible device times are not sleep dates.
        val records=batch.summaries.filter {(it.first.end ?: Long.MAX_VALUE)<=System.currentTimeMillis()+300000}.map { (summary,bytes) ->
            val offset=requireNotNull(summary.offsetRaw){"Summary offset absent"}
            require(offset%1000==0){"Unsupported summary time offset"}
            val uuid=requireNotNull(summary.uuidHex).chunked(2).map{it.toInt(16).toByte()}.toByteArray()
            SleepRecord(SleepSource.DIRECT_RING,RingHistoryCodec.uuid(uuid),device,requireNotNull(summary.start),requireNotNull(summary.end),offset/1000,
                decoderVersion=SleepHistoryDecoder.VERSION,rawHex=bytes.joinToString(""){"%02x".format(it)})
        }
        analysis.capture(batch,device)
        return if(records.isNotEmpty())sleep.saveDirect(records).added else 0
    }
    @Synchronized fun sync():Job? {
        if(job?.isActive==true)return null
        mutable.value=mutable.value.copy(running=true,message="Waiting for direct connection ownership")
        job=scope.launch {
            var wake:PowerManager.WakeLock?=null
            try {
                check(prefs.edit().putBoolean("inProgress",true).commit())
                wake=context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PocketBotwin:SleepHistory").also{it.acquire(125000)}
                val acquired=observer.requests.exclusiveHistory {withTimeout(120000){transfer()}}
                if(acquired && analysis.state.value.ready)analysis.analyze()
                if(!acquired)mutable.value=mutable.value.copy(message="Heart-rate request in progress; retry sleep sync shortly")
            }catch(c:CancellationException) {
                mutable.value=mutable.value.copy(message=if(c is TimeoutCancellationException)"Sleep sync timed out; original packets retained. Retry manually." else "Sleep sync cancelled; original packets retained")
            }catch(e:Exception) {mutable.value=mutable.value.copy(message="Sleep sync incomplete: ${e.message}. Original packets retained.")}
            finally {prefs.edit().putBoolean("inProgress",false).commit();wake?.let{if(it.isHeld)it.release()};mutable.value=mutable.value.copy(running=false)}
        }
        return job
    }
    private suspend fun transfer() {
        val messages=Channel<ByteArray>(256)
        val receiver:(ByteArray)->Unit={bytes -> if(!messages.trySend(bytes).isSuccess)messages.close(IllegalStateException("History queue full"))}
        observer.attachHistory(receiver){messages.close(IllegalStateException("Ring disconnected"))}
        var archive:HistoryArchive?=null
        var completed=false
        try {
            archive=HistoryArchive(directory,observer.historyDevice())
            val requestSequence=observer.historySequence()
            val cursor=prefs.getLong("cursor",0)
            val now=RingHistoryCodec.wireTime(System.currentTimeMillis())
            suspend fun send(bytes:ByteArray,label:String) {archive.record(1,bytes);archive.sync();observer.writeHistory(bytes,label)}
            send(RingHistoryCodec.request(requestSequence,cursor),"Sleep history request $requestSequence")
            var requestedSync=false
            var batches=0;var saved=0;var rawRecords=0
            val assembler=SleepHistoryAssembler()
            while(true) {
                val value=withTimeout(30000){messages.receive()}
                archive.record(0,value)
                if(value.size<3 || value[0]!=10.toByte() || value[1]!=10.toByte())continue
                val payload=value.copyOfRange(2,value.size)
                val control=RingHistoryCodec.control(payload)
                if(control!=null) {
                    if(control.type==3)send(RingHistoryCodec.acceptRequest(control.sequence,cursor),"Sleep peer request response ${control.sequence}")
                    if(control.type==0x43 && control.sequence==requestSequence) {
                        check(control.success==true){"Ring rejected history request"}
                        if(!requestedSync) {
                            val start=if(cursor>0)cursor else control.cursor ?: 0
                            val sequence=observer.historySequence()
                            send(RingHistoryCodec.requestSync(sequence,cursor,start.coerceAtMost(now),now),"Sleep sync range $sequence")
                            requestedSync=true
                        }
                    }
                    if(control.type==0xc2)check(control.success==true){"Ring rejected sync range"}
                    continue
                }
                val complete=if((payload[0].toInt() and 63)==63)assembler.accept(payload,SystemClock.elapsedRealtime()) else payload.takeIf {(it[0].toInt() and 255)==0x82}
                if(complete==null)continue
                archive.payload(complete)
                val batch=RingHistoryCodec.decode(complete)
                val incoming=requireNotNull(batch.sequence){"History sequence missing"}
                batches++;check(batches<=64){"History batch limit reached"}
                saved+=persist(batch,observer.historyDevice())
                rawRecords+=batch.rawSleep.size
                // Full original message (including all non-sleep groups) and decoded summaries are durable.
                val acknowledgedCursor=batch.lastSyncSeconds ?: cursor
                send(RingHistoryCodec.acceptSync(incoming,acknowledgedCursor),"Sleep batch accepted $incoming")
                archive.note("accepted sequence=$incoming summaries=${batch.summaries.size} raw=${batch.rawSleep.size}")
                mutable.value=mutable.value.copy(message="Downloaded $batches batches; $saved sleep summaries; $rawRecords raw sleep records")
                if(batch.lastChunk==true) {
                    archive.note("complete")
                    val success=System.currentTimeMillis()
                    check(prefs.edit().putLong("cursor",acknowledgedCursor).putLong("success",success).commit())
                    mutable.value=mutable.value.copy(lastSuccess=success,message="Sync complete: $saved new sleep summaries, $rawRecords raw sleep records. Older history may already be on the phone.")
                    completed=true
                    return
                }
            }
        }finally {
            if(!completed)observer.recoverHistory(receiver)
            observer.detachHistory(receiver);messages.close();archive?.close()
        }
    }
}

/** App-private immutable originals. Each acknowledged payload is fsynced; no automatic raw deletion. */
private class HistoryArchive(root:File,source:String) {
    private val dir=File(root,UUID.randomUUID().toString())
    private var bytes=0L
    private var packets=0
    private val file:FileOutputStream
    private val stream:DataOutputStream
    init {
        root.mkdirs()
        require(root.walkTopDown().filter{it.isFile}.sumOf{it.length()}<64L*1024*1024){"Sleep raw storage full; export and clear before retrying"}
        check(dir.mkdir())
        file=FileOutputStream(File(dir,"packets.bin"));stream=DataOutputStream(file)
        stream.writeUTF("PocketBotwin-history-v1");stream.writeUTF(source);stream.writeLong(System.currentTimeMillis());sync()
    }
    fun record(direction:Int,payload:ByteArray) {
        require(payload.size<=512 && ++packets<=32768 && bytes+payload.size<=16L*1024*1024){"History capture bound reached"}
        stream.writeByte(direction);stream.writeLong(System.currentTimeMillis());stream.writeInt(payload.size);stream.write(payload);bytes+=payload.size
    }
    fun sync(){stream.flush();file.fd.sync()}
    fun payload(payload:ByteArray) {
        sync()
        val hash=MessageDigest.getInstance("SHA-256").digest(payload).joinToString(""){"%02x".format(it)}
        val target=File(dir,"$hash.bin")
        if(!target.exists())FileOutputStream(target).use{it.write(payload);it.fd.sync()}
    }
    fun note(text:String){FileOutputStream(File(dir,"status.txt"),true).use{it.write((System.currentTimeMillis().toString()+" "+text+"\n").toByteArray());it.fd.sync()}}
    fun close(){try{sync()}finally{stream.close()}}
}
