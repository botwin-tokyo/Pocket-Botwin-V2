package com.pocketbotwin.adapter.govee.ble

import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.*

/** Recovered unencrypted H6008 profile; other models/encrypted versions are intentionally excluded. */
object H6008Codec {
    const val PROFILE="h6008-legacy-v1"
    private val kelvinColors=listOf(0xffae54,0xffb25b,0xffb662,0xffb969,0xffbd6f,0xffc076,0xffc37c,0xffc682,0xffc987,0xffcb8d,0xffce92,0xffd097,0xffd39c,0xffd5a1,0xffd7a6,0xffd9ab,0xffdbaf,0xffddb4,0xffdfb8,0xffe1bc,0xffe2c0,0xffe4c4,0xffe5c8,0xffe7cc,0xffe8d0,0xffead3,0xffebd7,0xffedda,0xffeede,0xffefe1,0xfff0e4,0xfff1e7,0xfff3ea,0xfff4ed,0xfff5f0,0xfff6f3,0xfff7f7,0xfff8f8,0xfff9fb)
    private fun range(type:String,name:String,min:Int,max:Int,step:Int=1)=LightCapability(type,name,buildJsonObject {
        put("dataType","INTEGER");put("range",buildJsonObject {put("min",min);put("max",max);put("precision",step)})
    })
    val capabilities=listOf(
        LightCapability("devices.capabilities.on_off","powerSwitch",Json.parseToJsonElement("""{"dataType":"ENUM","options":[{"name":"on","value":1},{"name":"off","value":0}]}""").jsonObject),
        range("devices.capabilities.range","brightness",1,100),
        range("devices.capabilities.color_setting","colorRgb",0,0xffffff),
        range("devices.capabilities.color_setting","colorTemperatureK",2700,6500,100)
    )
    fun frame(header:Int,command:Int,vararg payload:Int):ByteArray {
        require(payload.size<=17&&payload.all {it in 0..255})
        return ByteArray(20).also {out->out[0]=header.toByte();out[1]=command.toByte();payload.forEachIndexed {i,b->out[i+2]=b.toByte()};out[19]=out.take(19).fold(0){acc,b->acc xor (b.toInt() and 255)}.toByte()}
    }
    fun readPower()=frame(0xaa,1)
    fun readBrightness()=frame(0xaa,4)
    fun readMode()=frame(0xaa,5,1)
    fun readSerial()=frame(0xaa,7,2)
    fun identity(response:ByteArray):String {
        require(valid(response)&&response[0].toInt() and 255==0xaa&&response[1].toInt()==7&&response[2].toInt()==2){"Invalid nearby identity response"}
        val bytes=response.sliceArray(3..10).reversedArray()
        require(bytes.any {it.toInt()!=0}&&bytes.any {it.toInt()!=-1}){"Invalid nearby serial"}
        return canonicalIdentity(bytes.joinToString(""){"%02X".format(it.toInt() and 255)})
    }
    fun canonicalIdentity(value:String):String {
        val hex=value.replace(":","").uppercase();require(hex.length in listOf(12,16)&&hex.all {it in "0123456789ABCDEF"}){"Invalid light identity"}
        return if(hex.length==16&&hex.startsWith("0000"))hex.drop(4) else hex
    }
    fun valid(bytes:ByteArray)=bytes.size==20&&bytes.fold(0){acc,b->acc xor (b.toInt() and 255)}==0
    fun write(setting:LightSetting):ByteArray {
        val c=capabilities.firstOrNull {it.type==setting.type&&it.instance==setting.instance}?:error("This setting is not supported over nearby Bluetooth")
        LightValues.validate(c,setting.value);val n=setting.value.jsonPrimitive.int
        return when(setting.instance) {
            "powerSwitch"->frame(0x33,1,n)
            "brightness"->frame(0x33,4,n)
            "colorRgb"->frame(0x33,5,0x0d,(n shr 16) and 255,(n shr 8) and 255,n and 255,0,0,0,0,0)
            "colorTemperatureK"->{val rgb=kelvinColors[(n-2700)/100];frame(0x33,5,0x0d,255,255,255,n shr 8,n and 255,(rgb shr 16) and 255,(rgb shr 8) and 255,rgb and 255)}
            else->error("Unsupported nearby control")
        }
    }
    fun decode(bytes:ByteArray):Map<String,JsonElement> {
        require(valid(bytes)&&bytes[0].toInt() and 255==0xaa){"Invalid nearby state frame"}
        fun value(i:Int)=bytes[i].toInt() and 255
        return when(value(1)) {
            1->if(value(2) in 0..1)mapOf("devices.capabilities.on_off/powerSwitch" to JsonPrimitive(value(2))) else emptyMap()
            4->if(value(2) in 1..100)mapOf("devices.capabilities.range/brightness" to JsonPrimitive(value(2))) else emptyMap()
            5->if(value(2)==0x0d)mapOf("devices.capabilities.color_setting/colorRgb" to JsonPrimitive((value(3) shl 16) or (value(4) shl 8) or value(5)),"devices.capabilities.color_setting/colorTemperatureK" to JsonPrimitive((value(6) shl 8) or value(7))) else emptyMap()
            else->emptyMap()
        }
    }
    fun unencryptedAdvertisement(fields:Map<Int,ByteArray>):Boolean=fields.any {(id,data)->
        val flags=id and 255;(id shr 8)==0x88&&flags and 0x40==0&&flags and 15 in 1..2&&data.size>=5&&(data[0].toInt() and 255)==0xec
    }
}
