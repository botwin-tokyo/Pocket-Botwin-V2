package com.pocketbotwin.core.model

import org.junit.Test
import org.junit.Assert.*
import kotlinx.serialization.json.Json

class WorkoutTransitionsTest {
    private fun session()=Workout("s",startedAt=1000,startedElapsed=100,bootId="b",details=WorkoutDetails(
        snapshot=RoutineSnapshot(exercises=listOf(PlannedExercise("e",ExerciseDefinition("x","Squat"),listOf(SetTarget(reps=5))))),
        intervals=listOf(WorkoutInterval(WorkoutIntervalKind.WORK,1000,100))))
    @Test fun completionCorrectionPreservesRecordedValuesAndDoesNotInventMissingActuals() {
        val original=session();val entry=original.details!!.snapshot.exercises.single()
        val recorded=PerformedSet("e:0","e",0,reps=7,weightKg=12.0,completedAt=2000)
        val d=original.details.copy(snapshot=original.details.snapshot.copy(exercises=listOf(entry.copy(targets=listOf(SetTarget(reps=5),SetTarget(reps=10))))),sets=listOf(recorded))
        val done=original.copy(state=WorkoutState.COMPLETED,endedAt=3000,durationMillis=2000,details=d)
        val corrected=done.transition(WorkoutCommand.MarkAllSetsComplete,4000,3000,"b")
        assertEquals(recorded,corrected.details!!.sets.first());assertEquals(2,corrected.details.sets.size)
        assertNull(corrected.details.sets.last().reps);assertNull(corrected.details.sets.last().weightKg)
        assertEquals(done.durationMillis,corrected.durationMillis)
        assertEquals(corrected,corrected.transition(WorkoutCommand.MarkAllSetsComplete,5000,4000,"b"))
    }
    @Test fun switchingExercisesKeepsCompletedSetsDraftsAndRest() {
        val original=session();val d=original.details!!
        val second=d.snapshot.exercises.single().copy(instanceId="second")
        val ready=original.copy(details=d.copy(snapshot=d.snapshot.copy(exercises=d.snapshot.exercises+second)))
            .transition(WorkoutCommand.Draft("second:0",SetTarget(reps=9)),1500,600,"b")
            .transition(WorkoutCommand.CompleteSet(PerformedSet("e:0","e",0,reps=5,completedAt=2000),30),2000,1100,"b")
        val switched=ready.transition(WorkoutCommand.Cursor(1),2100,1200,"b")
        assertEquals(1,switched.details!!.cursor);assertEquals(ready.details!!.sets,switched.details.sets)
        assertEquals(9,switched.details.drafts["second:0"]!!.reps);assertEquals(ready.details.restDeadline,switched.details.restDeadline)
    }
    @Test fun pauseRestAndFinishUseMonotonicIntervals() {
        val rest=session().transition(WorkoutCommand.Rest(30),2000,1100,"b")
        val paused=rest.transition(WorkoutCommand.Pause,3000,2100,"b")
        assertEquals(2000L,paused.elapsed(9000,"b"))
        val resumed=paused.transition(WorkoutCommand.Resume,10000,9100,"b")
        assertEquals(38100L,resumed.details!!.restDeadline)
        val done=resumed.transition(WorkoutCommand.Finish,11000,10100,"b")
        assertEquals(3000L,done.durationMillis)
        assertEquals(done,done.transition(WorkoutCommand.Finish,20000,19100,"b"))
    }
    @Test fun duplicateSetReplacesAndUndoInvalidatesEstimate() {
        val set=PerformedSet("e:0","e",0,reps=5,weightKg=20.0,completedAt=2000)
        val one=session().transition(WorkoutCommand.Set(set),2000,1100,"b")
        val two=one.transition(WorkoutCommand.Set(set),2000,1100,"b")
        assertEquals(1,two.details!!.sets.size)
        assertTrue(two.transition(WorkoutCommand.Undo(set.id),3000,2100,"b").details!!.sets.isEmpty())
    }
    @Test fun rebootNeverInventsElapsedTime() {
        val changed=session().transition(WorkoutCommand.Finish,20000,100,"new")
        assertEquals(WorkoutState.INTERRUPTED,changed.state);assertNull(changed.durationMillis)
    }
    @Test fun oldBikePayloadDecodesWithoutDetails() {
        val old=Json.decodeFromString<Workout>("""{"id":"old","startedAt":10,"startedElapsed":5,"bootId":"b"}""")
        assertNull(old.details);assertEquals("assault_bike",old.activity);assertEquals(100L,old.elapsed(105,"b"))
    }
    @Test fun interruptedRecoveryKeepsKnownWorkAndExcludesUnknownGap() {
        val paused=session().transition(WorkoutCommand.Pause,2000,1100,"b")
        val interrupted=paused.copy(state=WorkoutState.INTERRUPTED)
        val recovered=interrupted.transition(WorkoutCommand.Recover,90000,50,"new")
        assertEquals(1000L,recovered.elapsed(50,"new"))
        assertTrue(recovered.clockChanged)
        assertFalse(recovered.details!!.routeEnabled)
        val done=recovered.transition(WorkoutCommand.Finish,91000,1050,"new")
        assertEquals(2000L,done.durationMillis)
        assertEquals(interrupted.details!!.snapshot,done.details!!.snapshot)
    }
    @Test(expected=IllegalArgumentException::class) fun invalidNumericInputsRejected() {SetTarget(weightKg=Double.NaN).validate()}
    @Test fun duplicateCompletionDoesNotRestartRestAndBackgroundRestSettlesAtDeadline() {
        val command=WorkoutCommand.CompleteSet(PerformedSet("e:0","e",0,reps=5,completedAt=2000),30)
        val first=session().transition(command,2000,1100,"b")
        val duplicate=first.transition(command,3000,2100,"b")
        assertEquals(first.details!!.restDeadline,duplicate.details!!.restDeadline)
        val end=duplicate.transition(WorkoutCommand.Finish,62000,61100,"b")
        val rest=end.details!!.intervals.single {it.kind==WorkoutIntervalKind.REST}
        assertEquals(30000L,rest.duration(61100))
        assertEquals(61000L,end.durationMillis)
    }
}
