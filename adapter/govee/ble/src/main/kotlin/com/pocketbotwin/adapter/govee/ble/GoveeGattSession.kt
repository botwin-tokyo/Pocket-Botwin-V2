package com.pocketbotwin.adapter.govee.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** One owned GATT connection. No bonding, adapter reset, background reconnection or vendor setup writes. */
@SuppressLint("MissingPermission")
internal class GoveeGattSession(private val context:Context,private val address:String):AutoCloseable {
    private var gatt:BluetoothGatt?=null
    private val connected=CompletableDeferred<Unit>();private val discovered=CompletableDeferred<Unit>()
    private val descriptorResults=Channel<Int>(4);private val writeResults=Channel<Int>(4)
    private val readResults=Channel<Pair<Int,ByteArray>>(4);private val notifications=Channel<ByteArray>(64)
    private val lock=Mutex()
    @Volatile var alive=false;private set
    var info:ByteArray?=null;private set
    private val callback=object:BluetoothGattCallback() {
        override fun onConnectionStateChange(g:BluetoothGatt,status:Int,newState:Int) {
            if(status==BluetoothGatt.GATT_SUCCESS&&newState==BluetoothProfile.STATE_CONNECTED){alive=true;connected.complete(Unit)}
            else if(newState==BluetoothProfile.STATE_DISCONNECTED||status!=BluetoothGatt.GATT_SUCCESS) {
                alive=false;val error=IllegalStateException("Nearby light disconnected ($status)");connected.completeExceptionally(error);discovered.completeExceptionally(error)
                notifications.close(error);writeResults.close(error);readResults.close(error);descriptorResults.close(error)
            }
        }
        override fun onServicesDiscovered(g:BluetoothGatt,status:Int){if(status==BluetoothGatt.GATT_SUCCESS)discovered.complete(Unit) else discovered.completeExceptionally(IllegalStateException("Nearby services unavailable ($status)"))}
        override fun onDescriptorWrite(g:BluetoothGatt,d:BluetoothGattDescriptor,status:Int){descriptorResults.trySend(status)}
        override fun onCharacteristicWrite(g:BluetoothGatt,c:BluetoothGattCharacteristic,status:Int){writeResults.trySend(status)}
        override fun onCharacteristicRead(g:BluetoothGatt,c:BluetoothGattCharacteristic,value:ByteArray,status:Int){readResults.trySend(status to value.copyOf())}
        @Suppress("DEPRECATION") override fun onCharacteristicRead(g:BluetoothGatt,c:BluetoothGattCharacteristic,status:Int){if(Build.VERSION.SDK_INT<33)readResults.trySend(status to (c.value?.copyOf()?:byteArrayOf()))}
        override fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic,value:ByteArray){if(c.uuid==NOTIFY)notifications.trySend(value.copyOf())}
        @Suppress("DEPRECATION") override fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic){if(Build.VERSION.SDK_INT<33&&c.uuid==NOTIFY)notifications.trySend(c.value?.copyOf()?:byteArrayOf())}
    }
    @Suppress("DEPRECATION")
    suspend fun open():GoveeGattSession = withTimeout(12_000) {
        try {
            val adapter=context.getSystemService(BluetoothManager::class.java)?.adapter?:error("Bluetooth unavailable")
            gatt=adapter.getRemoteDevice(address).connectGatt(context,false,callback,BluetoothDevice.TRANSPORT_LE)
            connected.await();val g=gatt?:error("Bluetooth connection unavailable")
            check(g.discoverServices()){ "Could not inspect nearby light services" };discovered.await()
            val service=g.getService(SERVICE)?:error("This light does not expose the verified service")
            require(service.getCharacteristic(WRITE)!=null){"Verified write characteristic absent"}
            service.getCharacteristic(INFO)?.takeIf {it.properties and BluetoothGattCharacteristic.PROPERTY_READ!=0}?.let {c->
                check(g.readCharacteristic(c));val (status,value)=withTimeout(3000){readResults.receive()};check(status==BluetoothGatt.GATT_SUCCESS){"Could not inspect local protocol version"};info=value
            }
            val notify=service.getCharacteristic(NOTIFY)?:error("Verified notification characteristic absent")
            require(notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY!=0){"Notification mode unavailable"}
            check(g.setCharacteristicNotification(notify,true))
            val cccd=notify.getDescriptor(CCCD)?:error("Notification descriptor absent")
            val started=if(Build.VERSION.SDK_INT>=33)g.writeDescriptor(cccd,BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)==BluetoothStatusCodes.SUCCESS
                else {cccd.value=BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;g.writeDescriptor(cccd)}
            check(started);check(withTimeout(3000){descriptorResults.receive()}==BluetoothGatt.GATT_SUCCESS){"Could not subscribe to nearby state"}
            this@GoveeGattSession
        }catch(e:Exception){close();throw e}
    }
    /** Only verified protocol frames reach this method; no retry after a dispatched operation. */
    @Suppress("DEPRECATION")
    suspend fun exchange(packet:ByteArray):ByteArray=lock.withLock {
        currentCoroutineContext().ensureActive()
        require(packet.size==20);check(alive){"Nearby light is disconnected"}
        while(notifications.tryReceive().isSuccess)Unit
        while(writeResults.tryReceive().isSuccess)Unit
        val g=gatt?:error("Nearby light is disconnected");val c=g.getService(SERVICE)?.getCharacteristic(WRITE)?:error("Write characteristic unavailable")
        val mode=if(c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE!=0)BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val started=if(Build.VERSION.SDK_INT>=33)g.writeCharacteristic(c,packet,mode)==BluetoothStatusCodes.SUCCESS
            else {c.writeType=mode;c.value=packet;g.writeCharacteristic(c)}
        check(started){"Could not submit nearby command"}
        withTimeout(4000) {
            check(writeResults.receive()==BluetoothGatt.GATT_SUCCESS){"Bluetooth write failed"}
            while(true) {
                val response=notifications.receive()
                if(response.size==20&&response[0]==packet[0]&&response[1]==packet[1]&&checksum(response)==0)return@withTimeout response
            }
            @Suppress("UNREACHABLE_CODE") error("No matching response")
        }
    }
    fun properties():Map<String,Int> = gatt?.getService(SERVICE)?.characteristics?.associate {it.uuid.toString() to it.properties}.orEmpty()
    override fun close(){alive=false;runCatching {gatt?.disconnect()};runCatching {gatt?.close()};gatt=null}
    companion object {
        val SERVICE:UUID=UUID.fromString("00010203-0405-0607-0809-0a0b0c0d1910")
        val WRITE:UUID=UUID.fromString("00010203-0405-0607-0809-0a0b0c0d2b11")
        val NOTIFY:UUID=UUID.fromString("00010203-0405-0607-0809-0a0b0c0d2b10")
        val INFO:UUID=UUID.fromString("00010203-0405-0607-0809-0a0b0c0d2b12")
        val CCCD:UUID=UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        fun checksum(bytes:ByteArray)=bytes.fold(0){acc,b->acc xor (b.toInt() and 255)}
    }
}
