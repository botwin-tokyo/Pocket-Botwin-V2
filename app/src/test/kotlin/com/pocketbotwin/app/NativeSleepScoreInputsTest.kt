package com.pocketbotwin.app

import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test

class NativeSleepScoreInputsTest {
    private fun record() = SleepRecord(SleepSource.SYNTHETIC, "score-test", "fixture", 30000, 150000, 0,
        stages = listOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.AWAKE, SleepStage.REM).mapIndexed { i, stage ->
            SleepStageInterval(30000L + i * 30000, 60000L + i * 30000, stage)
        }, stageAlgorithm = "fixture-v1", complete = true)

    @Test fun mapsKnownThirtySecondEpochsToNativeEnums() {
        assertArrayEquals(intArrayOf(0, 1, 2, 3), NativeSleepScore.epochs(record()))
    }

    @Test fun rejectsPartialUnknownAndGappedRecords() {
        val original = record()
        val bad = listOf(original.copy(complete = false),
            original.copy(stages = original.stages.drop(1)),
            original.copy(stages = original.stages.map { it.copy(stage = SleepStage.UNKNOWN) }),
            original.copy(stages = original.stages.dropLast(1)))
        bad.forEach { assertThrows(IllegalArgumentException::class.java) { NativeSleepScore.epochs(it) } }
    }

    @Test fun expandsIntervalsWithoutInventingTime() {
        val record = record().copy(stages = listOf(SleepStageInterval(30000, 150000, SleepStage.LIGHT)))
        assertArrayEquals(intArrayOf(1, 1, 1, 1), NativeSleepScore.epochs(record))
    }
}
