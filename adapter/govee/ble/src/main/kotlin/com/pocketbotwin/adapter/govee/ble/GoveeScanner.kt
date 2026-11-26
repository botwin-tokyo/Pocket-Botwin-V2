package com.pocketbotwin.adapter.govee.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap

data class GoveeAdvertisement(val address:String,val name:String,val manufacturerData:Map<Int,ByteArray>,val rssi:Int)

class GoveeScanner(private val context:Context) {
    @Volatile var observedAdvertisements:Int=0;private set
    fun permitted():Boolean = if(Build.VERSION.SDK_INT>=31)listOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT).all {context.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED}
        else context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
    @SuppressLint("MissingPermission")
    suspend fun scan(durationMillis:Long=8000):List<GoveeAdvertisement> {
        require(permitted()){ "Allow Nearby devices to find lights" }
        val adapter=context.getSystemService(BluetoothManager::class.java)?.adapter
        require(adapter?.isEnabled==true){"Turn Bluetooth on to find nearby lights"}
        val scanner=adapter.bluetoothLeScanner?:error("Bluetooth scanning is unavailable")
        observedAdvertisements=0
        val found=ConcurrentHashMap<String,GoveeAdvertisement>();var failure:Int?=null
        val callback=object:ScanCallback() {
            override fun onScanFailed(errorCode:Int){failure=errorCode}
            override fun onScanResult(callbackType:Int,result:ScanResult) {
                observedAdvertisements++
                val record=result.scanRecord?:return;val name=record.deviceName?:result.device.name?:return
                if(!name.contains("H6008",true))return
                val data=record.manufacturerSpecificData;val fields=(0 until data.size()).associate {data.keyAt(it) to data.valueAt(it).copyOf()}
                if(found.size<64||found.containsKey(result.device.address))found[result.device.address]=GoveeAdvertisement(result.device.address,name,fields,result.rssi)
            }
        }
        try {
            scanner.startScan(null,ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),callback)
            delay(durationMillis.coerceIn(1000,10_000));failure?.let {error("Bluetooth scan failed ($it)")}
            return found.values.sortedBy {it.name}
        }finally {runCatching {scanner.stopScan(callback)}}
    }
}
