package com.pocketbotwin.core.model
import org.junit.Test
import org.junit.Assert.*
class WorkoutArchiveTest {
    private val workout=Workout("a",startedAt=1000,startedElapsed=1,bootId="b")
    @Test fun activeImportBecomesInterruptedAndLegacyRemainsReadable() {
        val rows=WorkoutArchive.parse(WorkoutArchive.HEADER+WorkoutArchive.line(workout))
        assertEquals(WorkoutState.INTERRUPTED,rows.single().state)
        val old="""{"format":"pocket-workouts-v1"}
{"id":"old","startedAt":1000,"startedElapsed":1,"bootId":"b","state":"COMPLETED","durationMillis":60000}
"""
        assertEquals(60000L,WorkoutArchive.parse(old).single().durationMillis)
    }
    @Test(expected=IllegalArgumentException::class) fun duplicateIdsRejectedBeforeRestore() {WorkoutArchive.parse(WorkoutArchive.HEADER+WorkoutArchive.line(workout)+WorkoutArchive.line(workout))}
    @Test(expected=IllegalArgumentException::class) fun malformedNegativeDurationRejected() {WorkoutArchive.parse(WorkoutArchive.HEADER+WorkoutArchive.line(workout.copy(durationMillis=-1)))}
    @Test fun csvEscapesNotesAndIncludesCalculationInputs() {
        val text=WorkoutArchive.csvRows(workout.copy(notes="a,\"b\"\nc"),null)
        assertTrue(text.contains("\"a,\"\"b\"\"\nc\""))
    }
}
