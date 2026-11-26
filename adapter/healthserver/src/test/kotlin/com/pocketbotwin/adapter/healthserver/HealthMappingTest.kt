package com.pocketbotwin.adapter.healthserver
import com.pocketbotwin.core.contracts.HealthExportRecord
import kotlinx.serialization.json.*
import kotlinx.serialization.encodeToString
import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test
class HealthMappingTest {
    @Test fun sleepStagesAndDurationAreActuallyEmittedWithSessionKind() {
        val sleep=SleepRecord(SleepSource.DIRECT_RING,"night","ring",1794200400000,1794225600000,-18000,18000000,
            listOf(SleepStageInterval(1794200400000,1794204000000,SleepStage.DEEP)),"reported",complete=true)
        val item=HealthExportMapping.map(HealthExportRecord("sleep","night",Json.encodeToString(sleep))).items.single()
        assertEquals("sleep_session",item.kind)
        assertEquals("18000",item.payload.getValue("sleep_seconds").jsonPrimitive.content)
        assertEquals("deep",item.payload.getValue("stages").jsonArray.single().jsonObject.getValue("stage").jsonPrimitive.content)
        assertEquals("sleep_session",HealthCanonical.item(item.identity,1,item.payload,kind=item.kind).getValue("kind").jsonPrimitive.content)
        HealthCanonical.encode(item.payload)
    }
    @Test fun scaleWeightAndCalculatedBmiKeepTheirProvenance() {
        val o=ScaleObservation("scale-id","scale","model",1794260000000,1794260000000,"UTC",80.0,true,decoder="scale-v1")
        val p=BiometricProfile("p",name="Synthetic",heightCm=180.0,birthDate="1990-01-01",sex="male",updatedAt=o.at)
        val items=HealthExportMapping.map(HealthExportRecord("body",o.id,Json.encodeToString(basicBodyMeasurement(o,p)))).items
        assertEquals(setOf("weight","bmi"),items.map {it.payload.getValue("metric_id").jsonPrimitive.content}.toSet())
        assertTrue(items.all {it.payload.getValue("source_type").jsonPrimitive.content=="direct_scale"})
        items.forEach {HealthCanonical.encode(it.payload)}
    }
    @Test fun mirSessionPreservesAllTrialsAndCurves() {
        val session=BreathSession("mir",1794260000000,source="MIR_BLE",trials=listOf(
            BreathTrial("a",1794260000000,mapOf("fvc" to 3.2),flowVolume=listOf(BreathPoint(0.1,1.2))),
            BreathTrial("b",1794260000001,mapOf("fvc" to 2.8),complete=false)))
        val item=HealthExportMapping.map(HealthExportRecord("breathing","mir",Json.encodeToString(session))).items.single()
        assertEquals("pulmonary_session",item.kind)
        assertEquals(2,item.payload.getValue("native_record").jsonObject.getValue("trials").jsonArray.size)
        assertEquals("3.2",item.payload.getValue("values").jsonObject.getValue("fvc").jsonPrimitive.content)
        HealthCanonical.encode(item.payload)
    }
    @Test fun archivedBpmUsesExactEndpointUnitWithoutChangingValue() {
        val observation=HealthMetricObservation("id","heart_rate",72.0,"bpm",1794260000000,1794260060000,-18000,"ring","record","reported",true,"Ring reported", "ring-metrics-3","a".repeat(64))
        val row=HealthExportRecord("metric","id",Json.encodeToString(observation))
        val item=HealthExportMapping.map(row).items.single()
        assertEquals("72",item.payload.getValue("value").jsonPrimitive.content)
        assertEquals("beats/min",item.payload.getValue("unit").jsonPrimitive.content)
        assertEquals("bpm",item.payload.getValue("original_unit").jsonPrimitive.content)
    }
    @Test fun zeroStepsAndIdentitySurviveRefresh() {
        fun row(updated:Long)=HealthExportRecord("phone_steps","session/date/zone","""{"date":"2026-11-09","intervals":[{"count":0}],"updatedAt":$updated}""")
        val a=HealthExportMapping.map(row(1)).items.single();val b=HealthExportMapping.map(row(2)).items.single()
        assertEquals(a,b);assertEquals("0",a.payload.getValue("value").jsonPrimitive.content)
    }
    @Test fun explicitDeletionOnly() {
        assertTrue(HealthExportMapping.map(HealthExportRecord("metric","id","{}",true)).deletedSource)
        assertFalse(HealthExportMapping.map(HealthExportRecord("unknown","id","{}")).deletedSource)
    }
    @Test fun sessionIdentitySeparatesStepContributions() {
        val a=HealthExportRecord("phone_steps","session1/date/zone","""{"date":"2026-11-09","intervals":[{"count":4}]}""")
        assertNotEquals(HealthExportMapping.map(a).items.single().identity,HealthExportMapping.map(a.copy(identity="session2/date/zone")).items.single().identity)
    }
}
