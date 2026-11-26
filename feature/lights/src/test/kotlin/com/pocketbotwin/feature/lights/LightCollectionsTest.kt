package com.pocketbotwin.feature.lights

import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LightCollectionsTest {
    private fun light(id:String,min:Int,max:Int,step:Int=1)=LightDevice(id,"Future-$id",capabilities=listOf(LightCapability("devices.capabilities.range","brightness",Json.parseToJsonElement("""{"dataType":"INTEGER","range":{"min":$min,"max":$max,"precision":$step}}""").jsonObject)))
    @Test fun groupHonorsEveryModelsRangeAndPrecision() {
        val devices=listOf(light("a",0,100),light("b",10,90,10))
        fun value(n:Int)=listOf(LightSetting("devices.capabilities.range","brightness",JsonPrimitive(n)))
        assertTrue(compatibleSettings(devices,value(50)))
        assertFalse(compatibleSettings(devices,value(55)))
        assertFalse(compatibleSettings(devices,value(100)))
        assertFalse(compatibleSettings(devices+LightDevice("c","unknown"),value(50)))
        assertFalse(compatibleSettings(emptyList(),value(50)))
    }
}
