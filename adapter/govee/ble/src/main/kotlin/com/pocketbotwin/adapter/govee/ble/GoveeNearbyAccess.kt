package com.pocketbotwin.adapter.govee.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.SystemClock
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Scoped local H6008 adapter. Candidate MAC hints never authorize control: serial reads do. */
class GoveeNearbyAccess(context:Context):LocalLightsAccess {
    private val context=context.applicationContext;private val scanner=GoveeScanner(this.context)
    private val scanLock=Mutex();private val locks=ConcurrentHashMap<String,Mutex>()
    private val cleanup=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val lifecycle=AtomicLong()
    private data class Entry(val binding:LightBinding,val session:GoveeGattSession,var expiry:Job?=null)
    private data class Candidate(val key:String,val advertisement:GoveeAdvertisement)
    private val sessions=ConcurrentHashMap<String,Entry>();private val candidates=ConcurrentHashMap<String,Candidate>()
    @Volatile private var advertisements:List<GoveeAdvertisement> = emptyList()
    @Volatile private var scannedAt=0L
    @SuppressLint("MissingPermission")
    override fun availability(binding:LightBinding):LightLinkState {
        if(binding.profile!=H6008Codec.PROFILE||binding.route!=LightRoute.BLUETOOTH)return LightLinkState(reason="This local protocol is not verified")
        if(!scanner.permitted())return LightLinkState(reason="Allow Nearby devices to use Bluetooth lights")
        if(context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled!=true)return LightLinkState(reason="Turn Bluetooth on for nearby control")
        val connected=sessions[binding.address]?.let {it.binding.deviceKey==binding.deviceKey&&it.session.alive}==true
        val seen=scannedAt>0&&SystemClock.elapsedRealtime()-scannedAt<30_000&&advertisements.any {it.address==binding.address&&H6008Codec.unencryptedAdvertisement(it.manufacturerData)}
        return LightLinkState(true,connected||seen,if(connected)"Nearby connected" else "Connect to the light while nearby")
    }
    private suspend fun scanCached():List<GoveeAdvertisement> = scanLock.withLock {
        if(scannedAt>0&&SystemClock.elapsedRealtime()-scannedAt<10_000)return@withLock advertisements
        advertisements=scanner.scan();scannedAt=SystemClock.elapsedRealtime();advertisements
    }
    override suspend fun scan(devices:List<LightDevice>):List<NearbyLight> {
        val found=scanCached();candidates.clear()
        return found.filter {H6008Codec.unencryptedAdvertisement(it.manufacturerData)}.mapNotNull {advert->
            val device=devices.filter {it.sku=="H6008"&&candidateAddress(it.device)==advert.address.replace(":","")}.singleOrNull()?:return@mapNotNull null
            val id=UUID.randomUUID().toString();candidates[id]=Candidate(device.key,advert)
            NearbyLight(id,device.deviceName.ifBlank {"H6008 light"},LightRoute.BLUETOOTH,device.key)
        }
    }
    override suspend fun link(device:LightDevice,candidate:NearbyLight):LightBinding {
        val found=candidates[candidate.id]?:throw IllegalArgumentException("Find nearby lights again before linking")
        require(found.key==device.key&&device.sku=="H6008"){"Nearby candidate does not match the selected light"}
        val binding=LightBinding(device.key,LightRoute.BLUETOOTH,found.advertisement.address,H6008Codec.PROFILE,System.currentTimeMillis(),H6008Codec.capabilities)
        withSession(binding) {Unit} // Exact serial identity is checked before persisting this binding.
        return binding
    }
    private suspend fun <T> withSession(binding:LightBinding,block:suspend (GoveeGattSession)->T):T=locks.getOrPut(binding.address){Mutex()}.withLock {
        val generation=lifecycle.get();currentCoroutineContext().ensureActive()
        val available=availability(binding);require(available.canConnect){available.reason}
        var entry=sessions[binding.address]?.takeIf {it.binding.deviceKey==binding.deviceKey&&it.session.alive}
        try {
            if(entry==null) {
                sessions.remove(binding.address)?.let {it.expiry?.cancel();it.session.close()}
                val adverts=if(scannedAt>0&&SystemClock.elapsedRealtime()-scannedAt<30_000)advertisements else scanCached()
                val advert=adverts.firstOrNull {it.address==binding.address}?:throw IllegalArgumentException("Light is not advertising nearby. Move closer or close its screen in Govee Home, then retry.")
                require(H6008Codec.unencryptedAdvertisement(advert.manufacturerData)){"This light uses an unverified encrypted Bluetooth protocol"}
                val session=GoveeGattSession(context,binding.address)
                try {
                    session.open()
                    session.info?.let {require(it.size>=2&&it[0].toInt() in 1..2&&it[1].toInt()==0){"This light uses an unverified Bluetooth handshake"}}
                    val expected=H6008Codec.canonicalIdentity(binding.deviceKey.substringAfter('|'))
                    require(H6008Codec.identity(session.exchange(H6008Codec.readSerial()))==expected){"Nearby identity did not match. No control command was sent."}
                    currentCoroutineContext().ensureActive();check(lifecycle.get()==generation){"Nearby connection was closed"}
                    entry=Entry(binding,session);sessions[binding.address]=entry!!
                }catch(e:Exception){session.close();throw e}
            }
            entry!!.expiry?.cancel()
            currentCoroutineContext().ensureActive();check(lifecycle.get()==generation){"Nearby connection was closed"}
            val result=block(entry!!.session)
            val current=entry!!
            current.expiry=cleanup.launch {delay(30_000);locks.getValue(binding.address).withLock {if(sessions[binding.address]===current){sessions.remove(binding.address);current.session.close()}}}
            result
        }catch(e:Exception){sessions.remove(binding.address)?.let {it.expiry?.cancel();it.session.close()};throw e}
    }
    override fun transport(binding:LightBinding):LightTransport=object:LightTransport {
        private fun checkDevice(device:LightDevice){require(device.key==binding.deviceKey&&device.sku=="H6008"){"Local device mismatch"}}
        override suspend fun prepare(device:LightDevice){checkDevice(device);withSession(binding){Unit}}
        override suspend fun discover():List<LightDevice> = error("Use cloud inventory discovery")
        override suspend fun read(device:LightDevice):LightObservation {
            checkDevice(device)
            return withSession(binding) {session->
                val values=linkedMapOf<String,kotlinx.serialization.json.JsonElement>()
                for(packet in listOf(H6008Codec.readPower(),H6008Codec.readBrightness(),H6008Codec.readMode())) {
                    values.putAll(H6008Codec.decode(session.exchange(packet)));delay(60)
                }
                LightObservation(values,System.currentTimeMillis(),true,LightRoute.BLUETOOTH)
            }
        }
        override suspend fun write(device:LightDevice,setting:LightSetting) {
            checkDevice(device);val packet=H6008Codec.write(setting)
            withSession(binding) {session->val response=session.exchange(packet);if(response[2].toInt()!=0)throw LightCommandRejected("Nearby light rejected this command")}
        }
        override suspend fun scenes(device:LightDevice,diy:Boolean):List<LightCapability> = throw IllegalArgumentException("Scene lists require the cloud connection")
    }
    override fun close(){lifecycle.incrementAndGet();sessions.values.forEach {it.expiry?.cancel();it.session.close()};sessions.clear()}
    companion object {
        /** Observed H6008 candidate relationship only; session serial equality is mandatory. */
        internal fun candidateAddress(device:String):String?=runCatching {
            val hex=H6008Codec.canonicalIdentity(device);"%012X".format((hex.takeLast(12).toLong(16)+1) and 0xffffffffffffL)
        }.getOrNull()
    }
}
