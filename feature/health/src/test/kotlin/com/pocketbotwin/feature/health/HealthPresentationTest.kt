package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test

class HealthPresentationTest {
    private val base = 1_760_600_000_000L
    private fun saved(id: String, sourceId: String = "night", start: Long = base, end: Long = base + 3600000,
        staged: Boolean = false, source: SleepSource = SleepSource.DIRECT_RING, duration: Long? = end-start) =
        SavedSleep(id, SleepRecord(source, sourceId, "ring", start, end, 0, duration,
            if(staged) listOf(SleepStageInterval(start,end,SleepStage.LIGHT)) else emptyList(),
            if(staged) "fixture" else null), base, if(staged) "LOCAL_MODEL_ANALYSIS" else "DIRECT_RING_DOWNLOAD")

    @Test fun stagedRevisionPreferredWithoutCountingSummaryTwice() {
        val nights = sleepNights(listOf(saved("summary"), saved("stages", staged=true)))
        assertEquals(1,nights.size)
        assertEquals(1,nights.first().sessions.size)
        assertEquals("stages",nights.first().sessions.first().selected.id)
        assertEquals(2,nights.first().sessions.first().revisions.size)
        assertEquals(3600000L,nights.first().asleepMillis)
    }
    @Test fun differentSourcesRemainVisibleAndOverlapSuppressesTotal() {
        val night = sleepNights(listOf(saved("direct"),saved("import",source=SleepSource.SAMSUNG_EXPORT))).first()
        assertTrue(night.overlapping)
        assertNull(night.asleepMillis)
        assertEquals(2,night.sessions.size)
    }
    @Test fun separatedSegmentsExcludeGapAndUnknownDurationStaysUnknown() {
        val second=saved("second","second",base+7200000,base+9000000)
        val night=sleepNights(listOf(saved("first"),second)).first()
        assertEquals(5400000L,night.asleepMillis)
        assertEquals(9000000L,night.end-night.start)
        assertNull(sleepNights(listOf(saved("unknown",duration=null))).first().asleepMillis)
    }
    @Test fun wakeDateUsesOriginalOffset() {
        val record=saved("offset").let { it.copy(record=it.record.copy(offsetSeconds=64800)) }
        assertEquals(record.record.wakeDate,sleepNights(listOf(record)).first().wakeDate)
    }
    @Test fun combinedTimelineRetainsStagesAndExposesGapWithoutInventingAwake() {
        val first=saved("first",staged=true)
        val second=saved("second","second",base+7080000,base+9000000,staged=true)
        val night=sleepNights(listOf(first,second)).first()
        val timeline=requireNotNull(night.timeline())
        assertEquals(base,timeline.start)
        assertEquals(base+9000000,timeline.end)
        assertEquals(2,timeline.stages.size)
        assertEquals(3480000L,timeline.gaps.single().end-timeline.gaps.single().start)
        assertEquals(SleepStage.UNKNOWN,timeline.gaps.single().stage)
        assertEquals(5520000L,night.asleepMillis)
    }
    @Test fun overlappingSourcesCannotCreateCombinedStages() {
        assertNull(sleepNights(listOf(saved("a"),saved("b",source=SleepSource.SAMSUNG_EXPORT))).first().timeline())
    }
}
