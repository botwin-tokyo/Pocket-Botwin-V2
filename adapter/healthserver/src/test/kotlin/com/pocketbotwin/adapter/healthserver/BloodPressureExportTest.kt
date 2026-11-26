package com.pocketbotwin.adapter.healthserver

import com.pocketbotwin.core.contracts.HealthExportRecord
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class BloodPressureExportTest {
    private fun row(measured:String?=null,movement:Boolean=false)=HealthExportRecord("blood_pressure","stable-reading",buildJsonObject {
        put("device","fixture");put("systolic",118);put("diastolic",77);put("pulse",73)
        put("zone","UTC");put("receivedAt",Instant.parse("2026-11-25T16:00:00Z").toEpochMilli())
        put("measuredAt",measured?.let {JsonPrimitive(Instant.parse(it).toEpochMilli())}?:JsonNull)
        put("timeQuality",if(measured==null)"unverified_device_clock" else "user_confirmed")
        put("deviceTime","2025-01-01 00:10:00");put("bodyMovement",movement);put("cuffLoose",false);put("irregularHeartbeat",false)
    }.toString())
    @Test fun unknownTimeShipsWithReceptionQualificationAndOriginalDate() {
        val row=row();val mapped=HealthExportMapping.map(row)
        assertEquals(3,mapped.items.size)
        assertTrue(HealthExportDay.includes(row,"2026-11-25"))
        assertFalse(HealthExportDay.includes(row,"2025-01-01"))
        assertEquals(listOf("118","77","73"),mapped.items.map {it.payload.getValue("value").jsonPrimitive.content})
        assertEquals(listOf("mmHg","mmHg","beats/min"),mapped.items.map {it.payload.getValue("unit").jsonPrimitive.content})
        mapped.items.forEach {
            assertEquals("scalar_observation",it.kind)
            assertEquals("unqualified",it.payload.getValue("validity").jsonPrimitive.content)
            assertEquals("phone_received",it.payload.getValue("timestamp_basis").jsonPrimitive.content)
            assertEquals("2025-01-01 00:10:00",it.payload.getValue("native_record").jsonObject.getValue("deviceTime").jsonPrimitive.content)
        }
    }
    @Test fun confirmationChangesDayAndPayloadButKeepsIdentities() {
        val old=row();val fixed=row("2026-11-24T23:59:59Z")
        assertTrue(HealthExportDay.includes(fixed,"2026-11-24"))
        assertFalse(HealthExportDay.includes(fixed,"2026-11-25"))
        val mapped=HealthExportMapping.map(fixed)
        assertEquals(HealthExportMapping.map(old).items.map {it.identity},mapped.items.map {it.identity})
        assertEquals("measurement",mapped.items.first().payload.getValue("timestamp_basis").jsonPrimitive.content)
        assertEquals("valid",mapped.items.first().payload.getValue("validity").jsonPrimitive.content)
        assertEquals("unqualified",HealthExportMapping.map(row("2026-11-25T16:00:00Z",true)).items.first().payload.getValue("validity").jsonPrimitive.content)
    }
}
