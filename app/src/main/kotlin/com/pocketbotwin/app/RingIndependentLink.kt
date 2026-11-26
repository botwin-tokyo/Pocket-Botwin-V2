package com.pocketbotwin.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothStatusCodes
import android.os.Build
import com.pocketbotwin.adapter.ring.AlphaHandshakeConfiguration
import com.pocketbotwin.adapter.ring.IndependentRingProtocol
import com.pocketbotwin.adapter.ring.RingSetupProtocol
import java.util.UUID

/** Single-connection bootstrap. Parent owns lifetime, stale-callback guards and timeout.
 * Local write completion is not ring acknowledgment or application readiness.
 * Captured General CCCD is 0100 despite its indication property; no FOTA service is touched.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class RingIndependentLink(
    private val onLog: (String, String, ByteArray?) -> Unit,
    private val onEstablished: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onWriteComplete: (String) -> Unit = {},
) {
    private enum class Stage { NEW, MTU, GENERAL, DATA, HELLO, REPLY, INIT, INFO, STATUS, WAITING, ESTABLISHED, FAILED }
    private val setupResponses=mutableSetOf<Int>()
    private var stage = Stage.NEW
    private var gatt: BluetoothGatt? = null
    private var mtu = 23
    private var notify: BluetoothGattCharacteristic? = null
    private var writer: BluetoothGattCharacteristic? = null
    private var pendingDescriptor: BluetoothGattDescriptor? = null
    private var pendingWrite: String? = null
    private var ringHello: ByteArray? = null
    private val generalService = UUID.fromString("00001801-0000-1000-8000-00805f9b34fb")
    private val generalNotify = UUID.fromString("00002a05-0000-1000-8000-00805f9b34fb")
    private val dataService = UUID.fromString("00001b1b-0000-1000-8000-00805f9b34fb")
    private val dataNotify = UUID.fromString("797ae4e9-2e58-4fe8-b48d-b5c79599fb9b")
    private val dataWrite = UUID.fromString("63e30bad-4206-4596-839f-e47cbf7a4b5d")
    private val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    @Synchronized fun cancel() {
        stage = Stage.FAILED
        gatt = null
        pendingDescriptor = null
        pendingWrite = null
    }
    @Synchronized fun canWrite(): Boolean = stage == Stage.ESTABLISHED && pendingWrite == null && pendingDescriptor == null

    @Synchronized fun begin(gatt: BluetoothGatt) {
        if (stage != Stage.NEW) return
        this.gatt = gatt
        try {
            notify = requireNotNull(gatt.getService(dataService)?.getCharacteristic(dataNotify)) { "DATA notification characteristic missing" }
            writer = requireNotNull(gatt.getService(dataService)?.getCharacteristic(dataWrite)) { "DATA write characteristic missing" }
            require(notify!!.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) { "DATA notify unsupported" }
            require(writer!!.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) { "DATA write-without-response unsupported" }
            stage = Stage.MTU
            onLog("independent_stage", "Requesting MTU 512; negotiated MTU must fit 167-byte handshake", null)
            if(stage == Stage.FAILED)return
            require(gatt.requestMtu(512)) { "MTU request could not start" }
        } catch (failure: Exception) { fail(failure.message ?: "Bootstrap failed") }
    }

    @Synchronized fun mtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
        if (this.gatt !== gatt || stage != Stage.MTU) return
        if (status != BluetoothGatt.GATT_SUCCESS || mtu < 170) { fail("MTU insufficient or failed: $mtu / $status"); return }
        this.mtu = mtu
        stage = Stage.GENERAL
        try {
            val characteristic = requireNotNull(gatt.getService(generalService)?.getCharacteristic(generalNotify)) { "General service-changed characteristic missing" }
            subscribe(characteristic)
        } catch (failure: Exception) { fail(failure.message ?: "General subscription failed") }
    }

    private fun subscribe(characteristic: BluetoothGattCharacteristic) {
        val connection = requireNotNull(gatt)
        require(pendingDescriptor == null && pendingWrite == null) { "GATT operation already pending" }
        require(connection.setCharacteristicNotification(characteristic, true)) { "Local notification registration failed" }
        val descriptor = requireNotNull(characteristic.getDescriptor(cccd)) { "CCCD missing" }
        pendingDescriptor = descriptor
        val value = byteArrayOf(1, 0)
        onLog("independent_descriptor_write", "Captured CCCD 0100: ${characteristic.service.uuid}/${characteristic.uuid}", value.copyOf())
        if(stage == Stage.FAILED)return
        val queued = if (Build.VERSION.SDK_INT >= 33) connection.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        else { descriptor.value = value; connection.writeDescriptor(descriptor) }
        require(queued) { "Descriptor write could not start" }
    }

    @Synchronized fun descriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
        if (this.gatt !== gatt || stage == Stage.FAILED || descriptor !== pendingDescriptor) return
        pendingDescriptor = null
        if (status != BluetoothGatt.GATT_SUCCESS) { fail("Descriptor write failed: $status"); return }
        try {
            if (stage == Stage.GENERAL) {
                stage = Stage.DATA
                subscribe(requireNotNull(notify))
            } else if (stage == Stage.DATA) {
                stage = Stage.HELLO
                onLog("independent_stage", "DATA subscribed; awaiting ring handshake", null)
                sendHelloIfReady()
            }
        } catch (failure: Exception) { fail(failure.message ?: "Subscription failed") }
    }

    @Synchronized fun received(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        if (stage == Stage.NEW || stage == Stage.FAILED || characteristic.service.uuid != dataService || characteristic.uuid != dataNotify) return
        if (value.size > 512) { onLog("independent_rejected", "Notification exceeds retained packet bound", null); return }
        if (value.size >= 2 && value[0] == 0xa7.toByte() && value[1] == 0.toByte()) {
            if (ringHello != null) { onLog("independent_duplicate_handshake", "Repeated hello retained; bootstrap not repeated", value.copyOf()); return }
            if (stage != Stage.DATA && stage != Stage.HELLO) { onLog("independent_unexpected_handshake", "Hello outside subscription stage", value.copyOf()); return }
            try {
                val hello = IndependentRingProtocol.parseHandshake(value)
                require(hello.softwareCategory == 3) { "Unexpected handshake software category" }
                ringHello = value.copyOf()
                onLog("independent_ring_handshake", "Ring hello parsed; authentication field semantics unverified", value.copyOf())
                sendHelloIfReady()
            } catch (failure: Exception) {
                onLog("independent_rejected_handshake", failure.message ?: "Invalid handshake", value.copyOf())
                fail("Invalid ring handshake")
            }
        } else if (value.size >= 3 && value[0] == 1.toByte() && value[1] == 1.toByte() &&
            ((value[2].toInt() and 0x7f) in 0x41..0x43)) {
            setupResponses.add(value[2].toInt() and 0x3f)
            onLog("independent_metadata_response", "Ring setup response ${value[2].toInt() and 0x3f}", value.copyOf())
            establishIfReady()
        }
    }

    private fun sendHelloIfReady() {
        if (stage != Stage.HELLO || ringHello == null || pendingDescriptor != null) return
        stage = Stage.REPLY
        val reply = IndependentRingProtocol.buildHandshake(AlphaHandshakeConfiguration(
            1, 36, 0, 498, 980, 10, "SAMSUNG", "", "", "", "", "", ""))
        send(reply, "phone handshake")
    }

    /** No queue. Caller supplies a typed, explicitly authorized command after transport setup. */
    @Synchronized fun write(data: ByteArray, description: String): Boolean {
        if (stage != Stage.ESTABLISHED || pendingWrite != null || pendingDescriptor != null) return false
        return send(data.copyOf(), description)
    }

    private fun send(data: ByteArray, description: String): Boolean {
        try {
            require(data.isNotEmpty() && data.size <= minOf(mtu - 3, 512)) { "Write exceeds negotiated single-packet bound" }
            require(pendingWrite == null && pendingDescriptor == null) { "GATT operation already pending" }
            val connection = requireNotNull(gatt)
            val characteristic = requireNotNull(writer)
            pendingWrite = description
            onLog("independent_write_attempt", "$description; local submission is not remote acknowledgment", data.copyOf())
            if(stage == Stage.FAILED)return false
            val queued = if (Build.VERSION.SDK_INT >= 33) connection.writeCharacteristic(characteristic, data.copyOf(), BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
            else { characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE; characteristic.value = data.copyOf(); connection.writeCharacteristic(characteristic) }
            require(queued) { "Characteristic write could not start" }
            return true
        } catch (failure: Exception) { fail(failure.message ?: "Write failed"); return false }
    }

    @Synchronized fun characteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
        if (this.gatt !== gatt || stage == Stage.FAILED || characteristic !== writer) return
        val description = pendingWrite ?: return
        pendingWrite = null
        if (status != BluetoothGatt.GATT_SUCCESS) { fail("$description failed: $status"); return }
        onLog("independent_write_completed", "$description locally completed; not remote acknowledgment", null)
        if(stage == Stage.FAILED)return
        when (stage) {
            Stage.REPLY -> {
                stage=Stage.INIT
                val now=System.currentTimeMillis()
                send(RingSetupProtocol.initialize(now,java.util.TimeZone.getDefault().getOffset(now)/1000,true),"Initialize ring clock and timezone")
            }
            Stage.INIT -> { stage = Stage.INFO; send(byteArrayOf(1, 1, 1, 4, 2, 5, 0, 16), "watch-info probe") }
            Stage.INFO -> { stage = Stage.STATUS; send(byteArrayOf(1, 1, 2, 1, 1), "device-status probe") }
            Stage.STATUS -> {
                stage = Stage.WAITING
                establishIfReady()
            }
            Stage.ESTABLISHED -> onWriteComplete(description)
            else -> Unit
        }
    }
    private fun establishIfReady() {
        if(stage!=Stage.WAITING || !setupResponses.containsAll(listOf(1,2,3)))return
        stage=Stage.ESTABLISHED
        onLog("independent_transport_established","Clock, information and status responses received; measurement still requires a valid result",null)
        onEstablished()
    }

    private fun fail(reason: String) {
        if (stage == Stage.FAILED) return
        stage = Stage.FAILED
        pendingDescriptor = null
        pendingWrite = null
        onFailure(reason)
    }
}
