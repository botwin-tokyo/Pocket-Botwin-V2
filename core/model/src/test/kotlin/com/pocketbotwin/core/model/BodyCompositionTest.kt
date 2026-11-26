package com.pocketbotwin.core.model
import org.junit.Assert.*
import org.junit.Test
import java.time.*
class BodyCompositionTest {
    private val at=Instant.parse("2026-01-04T12:00:00Z").toEpochMilli()
    private val profile=BiometricProfile("p",name="Test",heightCm=175.0,birthDate="1990-01-01",sex="male",updatedAt=at)
    private fun reading(id:String,at:Long,kg:Double)=basicBodyMeasurement(ScaleObservation(id,"test","fixture",at,at,"UTC",kg,true,decoder="fixture",source=BodySource.MANUAL),profile)
    @Test fun bmiDoesNotInventComposition(){val r=reading("a",at,70.0);assertEquals(22.857142,r.values.getValue(BodyMetric.BMI).value,0.00001);assertNull(r.values[BodyMetric.BODY_FAT]);assertEquals(2,r.values.size)}
    @Test fun dailySelectionDoesNotOverweightRepeatedWeighIns(){val rows=listOf(reading("a",at,70.0),reading("b",at+1000,72.0),reading("c",at-86400000,68.0));val mean=bodyWeeklyMean(rows,BodyMetric.WEIGHT,LocalDate.parse("2026-01-04"),ZoneOffset.UTC)!!;assertEquals(70.0,mean.first,0.0);assertEquals(2,mean.second)}
    @Test fun localDateHandlesMidnight(){val row=reading("a",Instant.parse("2026-01-04T01:00:00Z").toEpochMilli(),70.0);assertEquals(LocalDate.parse("2026-01-03"),bodyDailyValues(listOf(row),BodyMetric.WEIGHT,ZoneId.of("America/Toronto")).single().first)}
    @Test(expected=IllegalArgumentException::class) fun unstableReadingRejected(){basicBodyMeasurement(reading("a",at,70.0).observation.copy(stable=false),profile)}
    @Test(expected=IllegalArgumentException::class) fun percentageRangeChecked(){val r=reading("a",at,70.0);r.copy(values=r.values+(BodyMetric.BODY_FAT to BodyValue(101.0,"fixture"))).validate()}
    @Test fun unitsNeverChangeStoredMass(){assertEquals(154.3235835,bodyDisplayValue(BodyMetric.WEIGHT,70.0,true),0.00001);assertEquals(16.0,bodyDisplayValue(BodyMetric.BODY_FAT,16.0,true),0.0)}
}
