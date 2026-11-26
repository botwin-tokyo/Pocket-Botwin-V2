package com.pocketbotwin.adapter.ring

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Samsung SWTxManager.sendInitSettingsReq and SAMessageData.Builder, protocol evidence.
 * Restores current clock/zone after a depleted battery; does not reset or erase history.
 */
object RingSetupProtocol {
    fun initialize(epochMillis:Long,offsetSeconds:Int,twelveHour:Boolean):ByteArray {
        require(epochMillis>0 && kotlin.math.abs(offsetSeconds)<=64800)
        val seconds=(epochMillis/1000).toString().toByteArray(Charsets.US_ASCII)
        // Tagged format 1 has no parameter-count byte unless explicitly set by the sender.
        // Samsung capture frame 558: 010183014f000200030a...040140380501.
        return ByteBuffer.allocate(16+seconds.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(1).put(1).put(0x83.toByte())
            .put(1).putShort(79).put(2).put(0)
            .put(3).put(seconds.size.toByte()).put(seconds)
            .put(4).put(if(offsetSeconds<0)1 else 0).putShort(kotlin.math.abs(offsetSeconds).toShort())
            .put(5).put(if(twelveHour)1 else 0).array()
    }
}
