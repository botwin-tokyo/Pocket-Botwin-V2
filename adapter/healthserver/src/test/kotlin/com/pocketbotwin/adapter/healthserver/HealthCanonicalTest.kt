package com.pocketbotwin.adapter.healthserver
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
class HealthCanonicalTest {
    @Test fun sortedKeysAndEscapingMatchJcsSubset() {
        assertEquals("{\"a\":1,\"z\":\"line\\n\\\"\\\\\"}",HealthCanonical.encode(Json.parseToJsonElement("""{"z":"line\n\"\\","a":1}""")))
        assertEquals("{\"a\":{\"b\":true,\"c\":null}}",HealthCanonical.encode(Json.parseToJsonElement("""{"a":{"c":null,"b":true}}""")))
    }
    @Test fun rejectsPrecisionLossAndInvalidUnicode() {
        assertTrue(runCatching {HealthCanonical.encode(JsonPrimitive(9007199254740992L))}.isFailure)
        assertTrue(runCatching {HealthCanonical.encode(JsonPrimitive(0.1))}.isFailure)
        assertTrue(runCatching {HealthCanonical.encode(JsonPrimitive("\uD800"))}.isFailure)
    }
    @Test fun tombstoneNeverCarriesPayload() {
        val item=HealthCanonical.item("id",2,buildJsonObject {put("value","4")},true)
        assertEquals(JsonObject(emptyMap()),item["payload"])
    }
}
