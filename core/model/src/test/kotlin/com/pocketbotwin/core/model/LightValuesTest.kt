package com.pocketbotwin.core.model
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assert.*

class LightValuesTest {
    private fun params(s:String)=Json.parseToJsonElement(s).jsonObject
    @Test fun `unfamiliar model uses discovered range and step`() {
        val c=LightCapability("devices.capabilities.range","brightness",params("""{"dataType":"INTEGER","range":{"min":5,"max":95,"precision":5}}"""))
        LightValues.validate(c,JsonPrimitive(50))
        for(v in listOf(0,51,100))assertTrue(runCatching {LightValues.validate(c,JsonPrimitive(v))}.isFailure)
        assertTrue(runCatching {LightValues.validate(c,JsonPrimitive("50"))}.isFailure)
    }
    @Test fun `unknown capability cannot execute and object scenes retain exact values`() {
        val v=params("""{"id":4,"paramId":9}""")
        val c=LightCapability("devices.capabilities.dynamic_scene","lightScene",params("""{"dataType":"ENUM","options":[{"name":"Scene","value":{"id":4,"paramId":9}}]}"""))
        LightValues.validate(c,v)
        assertTrue(runCatching {LightValues.validate(c,JsonPrimitive(4))}.isFailure)
        assertFalse(LightValues.supported(c.copy(instance="futureAction")))
    }
    @Test fun `segment bounds and required fields are checked`() {
        val c=LightCapability("devices.capabilities.segment_color_setting","segmentedColorRgb",params("""{"dataType":"STRUCT","fields":[{"fieldName":"segment","dataType":"Array","required":true,"options":[{"value":0},{"value":1}]},{"fieldName":"rgb","dataType":"INTEGER","required":true,"range":{"min":0,"max":16777215}}]}"""))
        LightValues.validate(c,params("""{"segment":[0,1],"rgb":255}"""))
        for(s in listOf("""{"segment":[2],"rgb":255}""","""{"segment":[0]}""","""{"segment":[0,0],"rgb":255}"""))assertTrue(runCatching {LightValues.validate(c,params(s))}.isFailure)
    }
    @Test fun `empty reported state is unknown not off`() {assertNull(LightObservation(mapOf("devices.capabilities.on_off/powerSwitch" to JsonPrimitive(""))).number("powerSwitch"))}
}
