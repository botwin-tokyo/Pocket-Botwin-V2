package com.pocketbotwin.core.model
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
class BodyCompositionArchiveTest {
    @Test fun exportKeepsOnlySelectedProfileAndRedactsPrivateNotesAndPackets() {
        val p=BiometricProfile("p",name="=formula,\"name\"",heightCm=175.0,birthDate="1990-01-01",sex="male",updatedAt=1767528000000)
        val o=ScaleObservation("r","fixture","fixture",1767528000000,1767528000000,"UTC",70.0,true,rawHex=listOf("100310"),decoder="fixture",source=BodySource.MANUAL)
        val r=basicBodyMeasurement(o,p).copy(notes="private note")
        val state=BodyCompositionState(profiles=listOf(p,p.copy(id="other")),measurements=listOf(r,r.copy(observation=o.copy(id="other"),profile=p.copy(id="other"))),preferences=ScalePreferences(selectedProfile="p"))
        val a=BodyArchive.snapshot(state,1767528000001)
        assertEquals(1,a.profiles.size);assertEquals(1,a.readings.size)
        assertEquals("",a.readings.single().notes);assertTrue(a.readings.single().observation.rawHex.isEmpty())
        assertEquals(a,Json.decodeFromString<BodyCompositionArchive>(BodyArchive.json(a)))
        val csv=BodyArchive.csv(a)
        assertTrue(csv.contains("'="));assertTrue(csv.contains("\"\"name\"\""));assertFalse(csv.contains("private note"))
        assertEquals("private note",BodyArchive.snapshot(state,1767528000001,true).readings.single().notes)
    }
}
