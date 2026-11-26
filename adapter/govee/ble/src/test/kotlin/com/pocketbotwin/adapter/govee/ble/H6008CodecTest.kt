package com.pocketbotwin.adapter.govee.ble

import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class H6008CodecTest {
    private fun hex(s:String)=s.split(" ").map {it.toInt(16).toByte()}.toByteArray()
    private fun write(instance:String,value:Int)=H6008Codec.write(LightSetting(H6008Codec.capabilities.first {it.instance==instance}.type,instance,JsonPrimitive(value)))
    @Test fun recoveredGoldenFramesMatch() {
        assertArrayEquals(hex("aa 04 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 ae"),H6008Codec.readBrightness())
        assertArrayEquals(hex("33 01 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 33"),write("powerSwitch",1))
        assertArrayEquals(hex("33 04 32 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 05"),write("brightness",50))
        assertArrayEquals(hex("33 05 0d ff 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 c4"),write("colorRgb",0xff0000))
        assertArrayEquals(hex("33 05 0d ff ff ff 17 70 ff f4 ed 00 00 00 00 00 00 00 00 45"),write("colorTemperatureK",6000))
    }
    @Test fun localRangeDoesNotBorrowCloudRange() {
        assertThrows(IllegalArgumentException::class.java){write("colorTemperatureK",9000)}
        assertThrows(IllegalArgumentException::class.java){write("colorTemperatureK",6050)}
        assertThrows(IllegalArgumentException::class.java){write("brightness",101)}
    }
    @Test fun rejectMalformedAndUnknownMode() {
        val p=H6008Codec.frame(0xaa,4,27);assertEquals(JsonPrimitive(27),H6008Codec.decode(p).values.single())
        p[19]=0;assertFalse(H6008Codec.valid(p))
        assertTrue(H6008Codec.decode(H6008Codec.frame(0xaa,5,99,255,0,0)).isEmpty())
        assertTrue(H6008Codec.unencryptedAdvertisement(mapOf(0x8802 to byteArrayOf(0xec.toByte(),0,1,2,3))))
        assertFalse(H6008Codec.unencryptedAdvertisement(mapOf(0x8842 to byteArrayOf(0xec.toByte(),0,1,2,3))))
    }
}
