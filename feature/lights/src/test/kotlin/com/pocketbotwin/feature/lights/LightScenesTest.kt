package com.pocketbotwin.feature.lights

import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LightScenesTest {
    @Test fun preservesObjectSceneValuesAndDistinctIdsWithSameName() {
        val c=LightCapability("devices.capabilities.dynamic_scene","lightScene",Json.parseToJsonElement("""{"dataType":"ENUM","options":[{"name":"Sunset","value":{"id":12,"paramId":3}},{"name":"Sunset","value":{"id":12,"paramId":4}}]}""").jsonObject)
        val choices=sceneChoices(LightDevice("id","future",capabilities=listOf(c)),LightSceneCache(listOf(c)))
        assertEquals(2,choices.size)
        assertEquals(3,choices.first().value.jsonObject["paramId"]!!.jsonPrimitive.int)
        assertNotEquals(choices[0].key,choices[1].key)
    }
    @Test fun segmentUiRequiresBoundedKnownFields() {
        val c=LightCapability("devices.capabilities.segment_color_setting","segmentedBrightness",Json.parseToJsonElement("""{"dataType":"STRUCT","fields":[{"fieldName":"segment","dataType":"ARRAY","options":[{"name":"First","value":0}]},{"fieldName":"brightness","dataType":"INTEGER","range":{"min":0,"max":100}}]}""").jsonObject)
        assertNotNull(segmentFields(c))
        assertNull(segmentFields(c.copy(parameters=JsonObject(emptyMap()))))
        assertNull(segmentFields(c.copy(instance="unknown")))
    }
}
