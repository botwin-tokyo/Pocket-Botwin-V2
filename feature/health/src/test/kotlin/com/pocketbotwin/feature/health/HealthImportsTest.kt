package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class HealthImportsTest {
    private fun legacy(time: Long) = """{"source":"android_ble_observer","observation_session_id":"synthetic-session","received_at_epoch_millis":$time,"kind":"heart_rate","heart_rate":{"value":73},"summary":"Synthetic fixture"}"""
    @Test fun prefixExtensionKeepsIdentityAndRepeatedValues() {
        val first = HealthImports.observer((legacy(1000)+"\n").toByteArray())
        val grown = HealthImports.observer((legacy(1000)+"\n"+legacy(2000)+"\n").toByteArray())
        assertEquals(first.events[0], grown.events[0])
        assertNotEquals(grown.events[0].id, grown.events[1].id)
        assertNull(first.events[0].measurementAt)
    }
    @Test fun truncatedTailIsNotInvented() {
        val parsed = HealthImports.observer((legacy(1000)+"\n{bad").toByteArray())
        assertTrue(parsed.partialTail); assertEquals(1, parsed.events.size)
    }
    @Test fun malformedCompleteLineIsReported() {
        val parsed = HealthImports.observer(("{}\n"+legacy(1000)+"\n").toByteArray())
        assertEquals(1, parsed.rejected); assertEquals(1, parsed.events.size)
    }
    @Test fun archiveRoundTripPreservesProvenance() {
        val e = HealthEvent("s/0","s",0,1000,0,HeartRateSource.STANDARD_BLE,"heart_rate","Synthetic",bpm=73,rawHex="0649")
        val bytes = ("{\"format\":\"pocket-health-v1\"}\n"+Json.encodeToString(e)+"\n").toByteArray()
        assertEquals(e, HealthImports.archive(bytes).events.single())
    }
    @Test fun csvQuotesFieldsAndLeavesUnknownTimeEmpty() {
        val e = HealthEvent("s/0","s",0,1000,0,HeartRateSource.STANDARD_BLE,"heart_rate","A, \"quote\"",bpm=73)
        val csv = HealthExports.csv(e,"UTC")
        assertTrue(csv.contains("\"UTC\",\"\",\"73\"")); assertTrue(csv.contains("\"A, \"\"quote\"\"\""))
    }
}
