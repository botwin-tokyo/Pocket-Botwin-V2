package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.*
import org.junit.Test
import org.junit.Assert.*
import java.time.Instant

class SleepArchiveTest {
    private fun sample() = SleepRecord(SleepSource.SYNTHETIC,"fixture","synthetic",1000,9000,0)
    @Test fun archiveRoundTripPreservesRawAndSource() {
        val r=sample().copy(rawHex="0102",sleepMillis=5000)
        assertEquals(r,SleepArchive.parse(SleepArchive.line(r).toByteArray()).single())
        assertNotEquals(SleepArchive.id(r),SleepArchive.id(r.copy(rawHex="0103")))
        assertEquals(SleepArchive.identity(r),SleepArchive.identity(r.copy(rawHex="0103")))
    }
    @Test fun invalidStagesNeverBecomeSleep() {
        val invalid=listOf(sample().copy(end=999), sample().copy(sleepMillis=9000),
            sample().copy(stages=listOf(SleepStageInterval(1000,5000,SleepStage.REM))),
            sample().copy(stageAlgorithm="fixture",stages=listOf(SleepStageInterval(1000,5000,SleepStage.REM),SleepStageInterval(4000,6000,SleepStage.DEEP))),
            sample().copy(rawHex="xx"))
        invalid.forEach { try {it.validate();fail("accepted invalid record")}catch(_:IllegalArgumentException){} }
    }
    @Test fun wakeDateUsesRecordedOffsetAndUnknownCoverageStaysUnknown() {
        val r=sample().copy(start=Instant.parse("2026-01-01T23:00:00Z").toEpochMilli(),end=Instant.parse("2026-01-02T02:00:00Z").toEpochMilli(),offsetSeconds=-18000)
        assertEquals("2026-01-01",r.wakeDate)
        assertEquals(0L,r.stagedMillis)
        assertNull(r.sleepMillis)
    }
    @Test fun unsupportedArchiveAndMalformedTailAreRejectedBeforeImport() {
        for(text in listOf(SleepArchive.line(sample()).replace("\"version\":1","\"version\":2"),SleepArchive.line(sample())+"{", "")) {
            try {SleepArchive.parse(text.toByteArray());fail("accepted invalid archive")}catch(_:IllegalArgumentException){}
        }
    }
}
