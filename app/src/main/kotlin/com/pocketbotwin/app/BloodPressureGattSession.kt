package com.pocketbotwin.app
import com.pocketbotwin.adapter.ihealth.Kn550LtProtocol

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** One owned, ordered GATT session. A callback from this connection never completes another session's operation. */
@SuppressLint("MissingPermission")
internal class BloodPressureGattSession(private val context:Context,private val address:String):AutoCloseable {
    private var gatt:BluetoothGatt?=null
    private val connected=CompletableDeferred<Unit>();private val discovered=CompletableDeferred<Unit>()
    private val reads=Channel<Triple<UUID,Int,ByteArray>>(8)
    private val writes=Channel<Int>(8);private val descriptors=Channel<Int>(8)
    val notifications=Channel<Pair<ByteArray,Long>>(512)
    private val operations=Mutex()
    @Volatile var alive=false;private set
    private val callback=object:BluetoothGattCallback() {
        override fun onConnectionStateChange(g:BluetoothGatt,status:Int,newState:Int) {
            if(status==BluetoothGatt.GATT_SUCCESS&&newState==BluetoothProfile.STATE_CONNECTED){alive=true;connected.complete(Unit)}
            else if(newState==BluetoothProfile.STATE_DISCONNECTED||status!=BluetoothGatt.GATT_SUCCESS) {
                alive=false;val error=IllegalStateException("Monitor disconnected ($status)")
                connected.completeExceptionally(error);discovered.completeExceptionally(error)
                reads.close(error);writes.close(error);descriptors.close(error);notifications.close(error)
            }
        }
        override fun onServicesDiscovered(g:BluetoothGatt,status:Int){if(status==BluetoothGatt.GATT_SUCCESS)discovered.complete(Unit) else discovered.completeExceptionally(IllegalStateException("Service discovery failed ($status)"))}
        override fun onDescriptorWrite(g:BluetoothGatt,d:BluetoothGattDescriptor,status:Int){descriptors.trySend(status)}
        override fun onCharacteristicWrite(g:BluetoothGatt,c:BluetoothGattCharacteristic,status:Int){writes.trySend(status)}
        override fun onCharacteristicRead(g:BluetoothGatt,c:BluetoothGattCharacteristic,value:ByteArray,status:Int){reads.trySend(Triple(c.uuid,status,value.copyOf()))}
        @Suppress("DEPRECATION") override fun onCharacteristicRead(g:BluetoothGatt,c:BluetoothGattCharacteristic,status:Int){if(Build.VERSION.SDK_INT<33)reads.trySend(Triple(c.uuid,status,c.value?.copyOf()?:byteArrayOf()))}
        private fun received(c:BluetoothGattCharacteristic,value:ByteArray) {
            if(c.uuid.toString()!="7365642e-6a69-7561-6e2e-425041563430")return
            if(!notifications.trySend(value.copyOf() to System.currentTimeMillis()).isSuccess) {
                notifications.close(IllegalStateException("Notification queue overflow; capture interrupted"))
                close()
            }
        }
        override fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic,value:ByteArray){received(c,value)}
        @Suppress("DEPRECATION") override fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic){if(Build.VERSION.SDK_INT<33)received(c,c.value?:byteArrayOf())}
    }
    suspend fun open()=withTimeout(15_000) {
        try {
            val adapter=context.getSystemService(BluetoothManager::class.java)?.adapter?:error("Bluetooth unavailable")
            gatt=adapter.getRemoteDevice(address).connectGatt(context,false,callback,BluetoothDevice.TRANSPORT_LE)
            connected.await();check(gatt!!.discoverServices()){ "Could not discover monitor services" };discovered.await()
            characteristic("636f6d2e-6a69-7561-6e2e-425041563430","7265632e-6a69-7561-6e2e-425041563430")
            characteristic("636f6d2e-6a69-7561-6e2e-425041563430","7365642e-6a69-7561-6e2e-425041563430")
        }catch(e:Exception){close();throw e}
    }
    private fun characteristic(service:String,characteristic:String):BluetoothGattCharacteristic =
        gatt?.getService(UUID.fromString(service))?.getCharacteristic(UUID.fromString(characteristic))?:error("Required monitor characteristic unavailable")
    suspend fun read(service:String,id:String):ByteArray=operations.withLock {readLocked(service,id)}
    private suspend fun readLocked(service:String,id:String):ByteArray=withTimeout(4000) {
        val c=characteristic(service,id);check(c.properties and BluetoothGattCharacteristic.PROPERTY_READ!=0){"Device metadata is not readable"}
        while(reads.tryReceive().isSuccess)Unit
        check(gatt?.readCharacteristic(c)==true){"Could not start device read"}
        val (uuid,status,value)=reads.receive();check(uuid==c.uuid&&status==BluetoothGatt.GATT_SUCCESS){"Monitor read failed"};value
    }
    @Suppress("DEPRECATION")
    suspend fun subscribe()=operations.withLock {
        val c=characteristic("636f6d2e-6a69-7561-6e2e-425041563430","7365642e-6a69-7561-6e2e-425041563430")
        check(c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY!=0){"Monitor notifications unavailable"}
        check(gatt?.setCharacteristicNotification(c,true)==true)
        val descriptor=c.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))?:error("Notification descriptor missing")
        val started=if(Build.VERSION.SDK_INT>=33)gatt!!.writeDescriptor(descriptor,BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)==BluetoothStatusCodes.SUCCESS
            else {descriptor.value=BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;gatt!!.writeDescriptor(descriptor)}
        check(started&&withTimeout(4000){descriptors.receive()}==BluetoothGatt.GATT_SUCCESS){"Could not subscribe to monitor"}
    }
    /** Exact-model authentication, history reads and clock correction only. */
    @Suppress("DEPRECATION")
    suspend fun command(packet:ByteArray)=operations.withLock {
        require(packet.size >= 7 && packet[0].toInt() and 255 == 0xb0)
        require((packet[5].toInt() and 255) in setOf(0xfa,0xfc,0x40,0x4a,0x21,0x62)) { "Unsupported blood-pressure operation" }
        currentCoroutineContext().ensureActive()
        val c=characteristic("636f6d2e-6a69-7561-6e2e-425041563430","7265632e-6a69-7561-6e2e-425041563430")
        val mode=when {
            c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE!=0->BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE!=0->BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            else->error("Device command characteristic is not writable")
        }
        for (chunk in packet.toList().chunked(20).map { it.toByteArray() }) {
            while(writes.tryReceive().isSuccess)Unit
            val started=if(Build.VERSION.SDK_INT>=33)gatt!!.writeCharacteristic(c,chunk,mode)==BluetoothStatusCodes.SUCCESS
                else {c.writeType=mode;c.value=chunk;gatt!!.writeCharacteristic(c)}
            check(started){"Could not submit monitor command"}
            check(withTimeout(4000){writes.receive()}==BluetoothGatt.GATT_SUCCESS){"Monitor command write failed"}
            delay(50)
        }

    }
    fun properties():Map<String,Int> = gatt?.getService(UUID.fromString("636f6d2e-6a69-7561-6e2e-425041563430"))?.characteristics?.associate {it.uuid.toString() to it.properties}.orEmpty()
    override fun close(){alive=false;runCatching {gatt?.disconnect()};runCatching {gatt?.close()};gatt=null;notifications.close()}
}
