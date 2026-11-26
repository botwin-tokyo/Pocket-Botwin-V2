package com.pocketbotwin.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.pocketbotwin.adapter.ring.*
import com.pocketbotwin.core.contracts.HealthRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class RingObserverState(val status: String = "Stopped", val active: Boolean = false, val recent: List<String> = emptyList(), val saved: Long = 0, val source: HeartRateSource? = null, val canMeasure: Boolean = false,
    val battery:Int?=null,val charging:Boolean?=null,val caseBattery:Int?=null,val firmware:String?=null,
    val worn:Boolean?=null,val statusAt:Long?=null,val lastPacketAt:Long?=null)

/** Callbacks enqueue; only the IO worker acknowledges durable records. */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class RingObserverController(context: Context, private val repository: HealthRepository):HealthRingTransport {
    private val context = context.applicationContext
    private val legacyJournal = File(this.context.noBackupFilesDir, "ring-observer.jsonl")
    private val mutable = MutableStateFlow(RingObserverState())
    override val state = mutable.asStateFlow()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handler = Handler(Looper.getMainLooper())
    private var client: BluetoothGatt? = null
    private var generation = 0L
    private var sessionId = ""
    private var ordinal = 0L
    private var address = ""
    private var source = HeartRateSource.SAMSUNG_NOTIFICATION
    private var accepting = false
    private var queue: Channel<HealthEvent>? = null
    private var worker: Job? = null
    private var finalEvent: HealthEvent? = null
    private var finishReason = "Stopped"
    private var budget = RingRetryBudget()
    private var subscribed = false
    private var independentLink: RingIndependentLink? = null
    private var measurementSession: Long? = null
    private var historyReceiver: ((ByteArray)->Unit)? = null
    private var historyDisconnected: (() -> Unit)? = null
    private var historyWriteResult: Pair<String,CompletableDeferred<Boolean>>? = null
    @Synchronized fun attachHistory(receiver:(ByteArray)->Unit,disconnected:()->Unit) {
        check(accepting && independent && mutable.value.canMeasure && measurementSession==null && historyReceiver==null) {"Start the direct collector and wait for it to be ready"}
        historyReceiver=receiver;historyDisconnected=disconnected
        mutable.value=mutable.value.copy(canMeasure=false)
    }
    @Synchronized fun detachHistory(receiver:(ByteArray)->Unit) {
        if(historyReceiver===receiver) {historyReceiver=null;historyDisconnected=null;mutable.value=mutable.value.copy(canMeasure=independentLink?.canWrite()==true && measurementSession==null)}
    }
    @Synchronized fun recoverHistory(receiver:(ByteArray)->Unit) {
        if(historyReceiver===receiver && accepting)retry("Sleep transfer interrupted; restoring direct connection")
    }
    @Synchronized fun historyDevice():String=address
    @Synchronized fun historySequence():Int=nextSequence()
    suspend fun writeHistory(bytes:ByteArray,description:String) {
        val completion=CompletableDeferred<Boolean>()
        synchronized(this) {
            check(historyReceiver!=null && accepting && historyWriteResult==null) {"History no longer owns transport"}
            historyWriteResult=description to completion
            if(independentLink?.write(bytes,description)!=true)completion.complete(false)
        }
        try {check(withTimeoutOrNull(5000){completion.await()}==true){"History write failed or timed out"}}
        finally {synchronized(this){if(historyWriteResult?.second===completion)historyWriteResult=null}}
    }
    private var lastMeasurementSession = 0L
    private var outgoingSequence = 1
    private val bootId = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).toString()
    companion object {
        val SERVICE: UUID = UUID.fromString("00001b1b-0000-1000-8000-00805f9b34fb")
        val NOTIFY: UUID = UUID.fromString("797ae4e9-2e58-4fe8-b48d-b5c79599fb9b")
        val STANDARD_SERVICE: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        val STANDARD_NOTIFY: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
    private val serviceUuid get() = if(source == HeartRateSource.STANDARD_BLE) STANDARD_SERVICE else SERVICE
    private val notifyUuid get() = if(source == HeartRateSource.STANDARD_BLE) STANDARD_NOTIFY else NOTIFY
    private val independent get() = source == HeartRateSource.INDEPENDENT_RING

    private var ownedResult:CompletableDeferred<RingMeasurementOutcome>?=null
    private var wearState:Pair<Boolean,Long>?=null
    override val requests by lazy { HealthRequestCoordinator(
        repository as com.pocketbotwin.core.contracts.HealthCollectionRepository,
        System::currentTimeMillis,SystemClock::elapsedRealtime,bootId,
        ready={expediteScheduledConnection();withTimeoutOrNull(70_000){state.first {it.canMeasure || !it.active}.canMeasure} ?: false},
        offBody=::freshOffBody,request=::requestHeartRate,abort={stop("Request ended; reconnect required")},acknowledged=::acknowledgeReading,
    ) }
    fun measureHeartRate() {io.launch {
        var lease:android.os.PowerManager.WakeLock?=null
        try {
            lease=context.getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK,"PocketBotwin:ManualHealth").also {it.acquire(120_000)}
            requests.perform(HealthAttempt(UUID.randomUUID().toString(),dueAt=System.currentTimeMillis(),dueElapsed=SystemClock.elapsedRealtime(),bootId=bootId,origin="manual"))
        }
        catch(c:CancellationException){throw c}
        catch(e:Exception){stop("Storage stopped: ${e.message}; resume manually")}
        finally {lease?.let {if(it.isHeld)it.release()}}
    }}
    @Synchronized fun freshOffBody():Boolean = wearState?.let { !it.first && SystemClock.elapsedRealtime()-it.second in 0..120_000 }==true

    /** Session intent is persisted by the shared coordinator before entering transport. */
    suspend fun requestHeartRate(session:Long):RingMeasurementOutcome {
        val result=CompletableDeferred<RingMeasurementOutcome>()
        synchronized(this) {
            if(!accepting || !independent || !mutable.value.canMeasure || measurementSession!=null)
                return RingMeasurementOutcome.Failure(HealthAttemptOutcome.BUSY,"Direct transport is not ready")
            measurementSession=session;ownedResult=result
            mutable.value=mutable.value.copy(canMeasure=false,status="Measuring with direct ring connection")
            if(independentLink?.write(IndependentRingProtocol.encodeHeartRateMeasurement(nextSequence(),session),"Heart-rate request session $session")!=true) {
                result.complete(RingMeasurementOutcome.Failure(HealthAttemptOutcome.UNAVAILABLE,"Measurement write could not start"))
                stop("Measurement write failed")
            }
        }
        try {
            return withTimeoutOrNull(45_000){result.await()} ?: synchronized(this) {
                enqueue(event("measurement_timeout","No matching result within 45 seconds",protocolSession=session))
                independentLink?.write(IndependentRingProtocol.encodeHeartRateStop(nextSequence(),session),"Stop timed-out heart-rate session $session")
                stop("Measurement timed out; stop delivery unconfirmed")
                RingMeasurementOutcome.Failure(HealthAttemptOutcome.TIMEOUT,"No matching result within 45 seconds; stop delivery unconfirmed")
            }
        } finally {
            synchronized(this) {
                if(ownedResult===result) {
                    ownedResult=null
                    if(measurementSession==session) {measurementSession=null;stop("Request cancelled; remote completion unknown")}
                }
            }
        }
    }
    @Synchronized fun acknowledgeReading() {mutable.value=mutable.value.copy(saved=mutable.value.saved+1)}
    private fun nextSequence():Int = outgoingSequence.also {outgoingSequence=if(it==65535)1 else it+1}

    @Synchronized override fun start(exactAddress: String, requestedSource: HeartRateSource) {
        if (mutable.value.active) return
        if (!BluetoothAdapter.checkBluetoothAddress(exactAddress.uppercase())) { mutable.value=mutable.value.copy(status="Enter a valid ring Bluetooth address"); return }
        if(requestedSource==HeartRateSource.IMPORTED_OBSERVER) { mutable.value=mutable.value.copy(status="Imported history is not a Bluetooth source");return }
        if(!permitted()) {mutable.value=mutable.value.copy(status="Nearby devices permission required");return}
        address=exactAddress.uppercase();source=requestedSource
        sessionId=UUID.randomUUID().toString();ordinal=0;accepting=true;finalEvent=null;budget=RingRetryBudget()
        mutable.value=RingObserverState("Opening Health storage",active=true,source=source)
        val channel=Channel<HealthEvent>(256);queue=channel
        val startEvent=event("session_start","User started collection")
        worker=io.launch {
            try {
                repository.initialize();repository.trimRaw(System.currentTimeMillis());repository.append(startEvent)
                synchronized(this@RingObserverController) { if(accepting) connect() }
                var written=0
                for(item in channel) {
                    repository.append(item)
                    synchronized(this@RingObserverController) {
                        mutable.value=mutable.value.copy(saved=mutable.value.saved+if(item.bpm!=null)1 else 0,
                            recent=(listOf(item.detail)+mutable.value.recent).take(50))
                    }
                    if(++written%200==0) repository.trimRaw(System.currentTimeMillis())
                }
                val end=synchronized(this@RingObserverController) {finalEvent}
                if(end!=null) repository.append(end)
                repository.trimRaw(System.currentTimeMillis())
                synchronized(this@RingObserverController) {mutable.value=mutable.value.copy(active=false,status=finishReason)}
            } catch(c:CancellationException) {
                synchronized(this@RingObserverController) {closeClient();accepting=false;channel.close();mutable.value=mutable.value.copy(active=false,status="Interrupted; pending writes may be missing")}
                throw c
            } catch(e:Exception) {
                synchronized(this@RingObserverController) {closeClient();accepting=false;channel.close();mutable.value=mutable.value.copy(active=false,status="Storage stopped: ${e.message}. Resume manually; unsaved events may be missing.")}
            }
        }
    }
    private fun permitted() = Build.VERSION.SDK_INT<31 || context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED
    private fun event(kind:String,detail:String,raw:String?=null,bpm:Int?=null,sequence:Int?=null,protocolSession:Long?=null,flag:Int?=null):HealthEvent {
        val index=ordinal++
        return HealthEvent("$sessionId/$index",sessionId,index,System.currentTimeMillis(),SystemClock.elapsedRealtimeNanos(),source,kind,detail.take(1000),
            deviceId=address,bootId=bootId,bpm=bpm,sequence=sequence,protocolSession=protocolSession,rawFlag=flag,
            decoderVersion=if(source==HeartRateSource.STANDARD_BLE)"standard-hr-v1" else RingCaptureDecoder.VERSION,
            serviceUuid=serviceUuid.toString(),characteristicUuid=notifyUuid.toString(),rawHex=raw)
    }
    private fun enqueue(value:HealthEvent) {
        if(!accepting)return
        if(queue?.trySend(value)?.isSuccess!=true) stop("Storage queue full; a notification was not saved. Collection stopped.")
    }
    @Synchronized override fun stop(reason:String) {
        if(!mutable.value.active) {mutable.value=mutable.value.copy(status=reason);return}
        if(!accepting)return
        accepting=false;finishReason=reason;closeClient()
        finalEvent=event("session_end",reason)
        queue?.close()
        mutable.value=mutable.value.copy(status="Stopping; saving accepted events")
        val stoppedSession=sessionId
        handler.postDelayed({ synchronized(this) {
            if(sessionId==stoppedSession && mutable.value.active && !accepting) worker?.cancel()
        } },10_000)
    }
    private fun closeClient() {
        generation++;handler.removeCallbacksAndMessages(null);subscribed=false
        historyWriteResult?.second?.complete(false)
        historyDisconnected?.invoke();historyDisconnected=null;historyReceiver=null
        ownedResult?.complete(RingMeasurementOutcome.Failure(HealthAttemptOutcome.UNAVAILABLE,"Connection ended before result"))
        independentLink?.cancel();independentLink=null;measurementSession=null;wearState=null
        mutable.value=mutable.value.copy(canMeasure=false)
        val old=client;client=null
        try {old?.getService(serviceUuid)?.getCharacteristic(notifyUuid)?.let {old.setCharacteristicNotification(it,false)}}catch(_:Exception){}
        try {old?.disconnect()}catch(_:Exception){}
        try {old?.close()}catch(_:Exception){}
    }
    private fun connect() {
        if(!accepting)return
        if(!permitted()){stop("Nearby devices permission revoked");return}
        val adapter=context.getSystemService(BluetoothManager::class.java)?.adapter
        if(adapter?.isEnabled!=true){stop("Bluetooth is off; turn it on and resume manually");return}
        try {
            closeClient(); val token=generation
            if(independent && adapter.getRemoteDevice(address).bondState!=BluetoothDevice.BOND_BONDED) {
                stop("Direct connection requires the existing ring pairing; no pairing reset was attempted");return
            }
            mutable.value=mutable.value.copy(status="Connecting to ring")
            client=adapter.getRemoteDevice(address).connectGatt(context,false,callback(token),BluetoothDevice.TRANSPORT_LE)
            requireNotNull(client){"Connection could not start"}
            handler.postDelayed({synchronized(this){if(token==generation && accepting && !subscribed) retry("Connection/subscription timeout")}},25_000)
        } catch(e:SecurityException){stop("Nearby devices permission revoked")}
        catch(e:Exception){retry(e.message ?: "Connection failed")}
    }
    /** A scheduled reading must not spend its entire slot waiting on a five-minute backoff. */
    @Synchronized private fun expediteScheduledConnection() {
        if (accepting && client == null && !state.value.canMeasure) connect()
    }
    private fun retry(reason:String) {
        if(!accepting)return
        closeClient();enqueue(event("gap",reason))
        if(!accepting)return
        if(!permitted()){stop("Nearby devices permission revoked");return}
        // After quick retries, continue slowly within this explicitly started session.
        // closeClient/stop invalidate the generation and cancel pending callbacks.
        val delay=budget.nextDelayMillis() ?: 300_000L
        mutable.value=mutable.value.copy(status="Reconnecting in ${delay/1000}s: $reason")
        val token=generation
        handler.postDelayed({synchronized(this){if(token==generation && accepting)connect()}},delay)
    }
    /** New records live in Health; these methods preserve the old diagnostic file. */
    @Synchronized fun exportBytes():ByteArray {require(legacyJournal.length()<=2L*1024*1024);return if(legacyJournal.exists())legacyJournal.readBytes() else byteArrayOf()}
    @Synchronized fun clearExported(snapshot:ByteArray):Boolean {
        if(mutable.value.active || !exportBytes().contentEquals(snapshot))return false
        FileOutputStream(legacyJournal,false).use {it.fd.sync()};return true
    }
    private fun callback(token:Long)=object:BluetoothGattCallback() {
        private fun current(gatt:BluetoothGatt)=token==generation && accepting && client===gatt
        override fun onConnectionStateChange(gatt:BluetoothGatt,status:Int,newState:Int)=synchronized(this@RingObserverController) {
            if(!current(gatt))return@synchronized
            if(status!=BluetoothGatt.GATT_SUCCESS || newState==BluetoothProfile.STATE_DISCONNECTED)retry("Disconnected (status $status)")
            else if(newState==BluetoothProfile.STATE_CONNECTED)try {
                mutable.value=mutable.value.copy(status="Discovering selected heart-rate source")
                if(!gatt.discoverServices())retry("Service discovery could not start")
            }catch(_:SecurityException){stop("Nearby devices permission revoked")}
        }
        override fun onServicesDiscovered(gatt:BluetoothGatt,status:Int)=synchronized(this@RingObserverController) {
            if(!current(gatt))return@synchronized
            try {
                require(status==BluetoothGatt.GATT_SUCCESS){"Discovery failed ($status)"}
                if(independent) {
                    independentLink=RingIndependentLink(
                        onLog={kind,detail,bytes -> synchronized(this@RingObserverController) {
                            if(current(gatt)) {
                                val record=event(kind,detail,bytes?.joinToString(""){"%02x".format(it.toInt() and 255)})
                                enqueue(when {
                                    kind=="independent_descriptor_write" -> record.copy(serviceUuid=null,characteristicUuid=null)
                                    kind=="independent_write_attempt" || kind=="independent_write_completed" ->
                                        record.copy(characteristicUuid="63e30bad-4206-4596-839f-e47cbf7a4b5d")
                                    else -> record
                                })
                            }
                        }},
                        onEstablished={synchronized(this@RingObserverController) {
                            if(current(gatt)) {
                                subscribed=true
                                handler.postDelayed({synchronized(this@RingObserverController){if(current(gatt) && subscribed)budget.stable()}},120_000)
                                mutable.value=mutable.value.copy(status="Direct transport established; measurement unverified",canMeasure=true)
                                enqueue(event("transport_established","Clock initialization, information and status responses received"))
                            }
                        }},
                        onFailure={reason -> synchronized(this@RingObserverController){if(current(gatt))retry("Direct setup failed: $reason")}},
                        onWriteComplete={description -> synchronized(this@RingObserverController){
                            historyWriteResult?.takeIf {it.first==description}?.second?.complete(true)
                            if(current(gatt) && subscribed && measurementSession==null && historyReceiver==null)
                                mutable.value=mutable.value.copy(canMeasure=independentLink?.canWrite()==true)
                        }}
                    )
                    independentLink?.begin(gatt)
                    return@synchronized
                }
                val characteristic=gatt.getService(serviceUuid)?.getCharacteristic(notifyUuid)
                if(characteristic==null){stop("Selected source is not exposed by this ring; choose another source");return@synchronized}
                require(characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY!=0){"Notify unsupported"}
                require(gatt.setCharacteristicNotification(characteristic,true)){"Local subscription failed"}
                val descriptor=requireNotNull(characteristic.getDescriptor(CCCD)){"CCCD missing"}
                val queued=if(Build.VERSION.SDK_INT>=33)gatt.writeDescriptor(descriptor,BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)==BluetoothStatusCodes.SUCCESS
                else {descriptor.value=BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;gatt.writeDescriptor(descriptor)}
                require(queued){"CCCD subscription could not start"}
                mutable.value=mutable.value.copy(status="Subscribing to selected source")
            }catch(_:SecurityException){stop("Nearby devices permission revoked")}
            catch(e:Exception){retry(e.message ?: "Subscription failed")}
        }
        override fun onDescriptorWrite(gatt:BluetoothGatt,descriptor:BluetoothGattDescriptor,status:Int)=synchronized(this@RingObserverController) {
            if(current(gatt) && independent){independentLink?.descriptorWrite(gatt,descriptor,status);return@synchronized}
            if(!current(gatt) || descriptor.uuid!=CCCD || descriptor.characteristic.uuid!=notifyUuid || descriptor.characteristic.service.uuid!=serviceUuid)return@synchronized
            if(status!=BluetoothGatt.GATT_SUCCESS)retry("CCCD subscription failed ($status)")
            else {
                subscribed=true;mutable.value=mutable.value.copy(status="Waiting for readings • connected")
                enqueue(event("subscribed","Subscribed; no measurement request sent"))
                handler.postDelayed({synchronized(this@RingObserverController){if(current(gatt) && subscribed)budget.stable()}},120_000)
            }
        }
        override fun onMtuChanged(gatt:BluetoothGatt,mtu:Int,status:Int)=synchronized(this@RingObserverController) {
            if(current(gatt) && independent)independentLink?.mtuChanged(gatt,mtu,status)
        }
        override fun onCharacteristicWrite(gatt:BluetoothGatt,characteristic:BluetoothGattCharacteristic,status:Int)=synchronized(this@RingObserverController) {
            if(current(gatt) && independent)independentLink?.characteristicWrite(gatt,characteristic,status)
        }
        override fun onCharacteristicChanged(gatt:BluetoothGatt,characteristic:BluetoothGattCharacteristic,value:ByteArray){received(gatt,characteristic,value.copyOf())}
        @Deprecated("Legacy Android callback")
        override fun onCharacteristicChanged(gatt:BluetoothGatt,characteristic:BluetoothGattCharacteristic){if(Build.VERSION.SDK_INT<33)characteristic.value?.let {received(gatt,characteristic,it.copyOf())}}
        private fun received(gatt:BluetoothGatt,characteristic:BluetoothGattCharacteristic,value:ByteArray)=synchronized(this@RingObserverController) {
            if(!current(gatt) || characteristic.uuid!=notifyUuid || characteristic.service.uuid!=serviceUuid)return@synchronized
            if(value.size>512){enqueue(event("unsupported","Oversized notification omitted"));return@synchronized}
            if(independent)independentLink?.received(characteristic,value)
            if(!accepting)return@synchronized
            mutable.value=mutable.value.copy(lastPacketAt=System.currentTimeMillis())
            RingStatusDecoder.battery(value)?.let {
                mutable.value=mutable.value.copy(battery=it.percent,charging=it.charging,caseBattery=it.casePercent,statusAt=System.currentTimeMillis())
            }
            RingStatusDecoder.firmware(value)?.let {mutable.value=mutable.value.copy(firmware=it)}
            historyReceiver?.let {it(value.copyOf());return@synchronized}
            val raw=value.joinToString(""){"%02x".format(it.toInt() and 255)}
            if(source==HeartRateSource.STANDARD_BLE) {
                val decoded=StandardHeartRateDecoder.decode(value)
                val bpm=decoded.bpm?.takeIf {decoded.conformant && decoded.contact!=false}
                enqueue(event(if(bpm!=null)"heart_rate" else "unsupported",if(bpm!=null)"Received $bpm BPM" else "Standard HR excluded: ${decoded.issue ?: "no skin contact"}",raw,bpm))
            } else {
                val result=RingCaptureDecoder.decodePacket(raw)
                if(result is RingPacketResult.Acknowledgment && !result.accepted && result.session==measurementSession && ownedResult!=null) {
                    val detail="Ring declined measurement; no reason or BPM returned"
                    enqueue(event("measurement_declined",detail,raw,protocolSession=result.session))
                    ownedResult?.complete(RingMeasurementOutcome.Failure(HealthAttemptOutcome.UNAVAILABLE,detail))
                    measurementSession=null
                    mutable.value=mutable.value.copy(canMeasure=independentLink?.canWrite()==true,status=detail)
                    return@synchronized
                }
                val hr=(result as? RingPacketResult.Measurement)?.reading
                val matchesSession=!independent || (measurementSession!=null && hr?.sessionId==measurementSession)
                val bpm=hr?.beatsPerMinute?.takeIf {hr.rawFlag==1 && it>0 && matchesSession}
                val wear=RingWearCaptureDecoder.decodePacket(raw)
                if(wear is RingWearPacketResult.Report)wear.isWorn?.let {
                    wearState=it to SystemClock.elapsedRealtime()
                    mutable.value=mutable.value.copy(worn=it)
                }
                val detail=when {bpm!=null -> "Received $bpm BPM; signal quality unverified"; hr!=null && !matchesSession -> "HR result excluded: no matching owned session"; hr!=null -> "HR result excluded: flag ${hr.rawFlag}"; wear is RingWearPacketResult.Report -> "Wear state: ${wear.isWorn ?: "unknown"}"; result is RingPacketResult.Rejected -> result.reason;else -> "Ring notification (${value.size} bytes)"}
                val record=event(if(bpm!=null)"heart_rate" else "notification",detail,raw,bpm,hr?.sequence,hr?.sessionId,hr?.rawFlag)
                if(independent && matchesSession && hr!=null && ownedResult!=null) {
                    if(bpm!=null)ownedResult?.complete(RingMeasurementOutcome.Result(record))
                    else {enqueue(record);ownedResult?.complete(RingMeasurementOutcome.Failure(HealthAttemptOutcome.REJECTED,"Ring rejected reading: flag ${hr.rawFlag}"))}
                } else enqueue(record)
                if(current(gatt) && independent && hr!=null && matchesSession) {
                    measurementSession=null
                    mutable.value=mutable.value.copy(canMeasure=independentLink?.canWrite()==true,status=if(bpm!=null)"Direct ring result received" else "Ring reported an unsuccessful measurement")
                }
            }
        }
    }
}
