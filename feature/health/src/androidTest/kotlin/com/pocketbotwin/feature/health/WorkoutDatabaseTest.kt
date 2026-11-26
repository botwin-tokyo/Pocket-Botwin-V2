package com.pocketbotwin.feature.health

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkoutDatabaseTest {
    private lateinit var db:HealthDatabase
    private lateinit var repo:RoomWorkoutRepository
    @Before fun setup() {db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),HealthDatabase::class.java).build();repo=RoomWorkoutRepository(db)}
    @After fun close() {db.close()}
    @Test fun concurrentStartStopAndProcessRecovery()=runBlocking {
        val first=coroutineScope {(1..8).map {async {repo.start(10000,500,"boot1")}}.awaitAll()}
        assertEquals(1,first.map {it.id}.distinct().size)
        val reopened=RoomWorkoutRepository(db)
        reopened.recover("boot1")
        assertEquals(WorkoutState.ACTIVE,reopened.observeWorkouts().first().single().state)
        reopened.stop(first.first().id,9000,1500,"boot1")
        reopened.stop(first.first().id,999999,9999,"boot1")
        val saved=reopened.observeWorkouts().first().single()
        assertEquals(1000L,saved.durationMillis)
        assertEquals(9000L,saved.endedAt)
        assertTrue(saved.clockChanged)
    }
    @Test fun rebootRequiresCorrectionAndDeletionSurvivesRecovery()=runBlocking {
        val old=repo.start(10000,500,"boot1")
        repo.recover("boot2")
        assertEquals(WorkoutState.INTERRUPTED,repo.observeWorkouts().first().single().state)
        assertNull(repo.observeWorkouts().first().single().durationMillis)
        repo.correctInterrupted(old.id,60000)
        repo.updateNotes(old.id,"Test ride")
        val export=StringBuilder();repo.export {export.append(it)}
        assertTrue(export.contains("manual_corrected"))
        repo.discard(old.id);repo.recover("boot2")
        assertTrue(repo.observeWorkouts().first().isEmpty())
    }
    @Test fun routineSnapshotSurvivesReopenAndBikeSharesSession()=runBlocking {
        val definition=ExerciseDefinition("squat","Squat")
        val snapshot=RoutineSnapshot(name="Test routine",exercises=listOf(PlannedExercise("entry",definition,listOf(SetTarget(reps=5)))))
        val started=repo.startSession("strength",snapshot,1000,100,"boot",false)
        assertEquals(started.id,repo.start(1200,300,"boot").id)
        repo.command(started.id,WorkoutCommand.Set(PerformedSet("entry:0","entry",0,reps=5,completedAt=2000)),2000,1100,"boot")
        repo.command(started.id,WorkoutCommand.Pause,2100,1200,"boot")
        val reopened=RoomWorkoutRepository(db).observeWorkouts().first().single()
        assertEquals(WorkoutState.PAUSED,reopened.state)
        assertEquals(1,reopened.details!!.sets.size)
        assertEquals("Test routine",reopened.details!!.snapshot.name)
        assertEquals(1100L,reopened.elapsed(99999,"boot"))
    }
    @Test fun archiveRestoreIsIdempotentAndCollisionRollsBack()=runBlocking {
        val old=Workout("old",startedAt=1000,startedElapsed=0,bootId="b",state=WorkoutState.COMPLETED,durationMillis=60000)
        repo.saveManual(old)
        assertEquals(WorkoutImportResult(0,1),repo.restore(listOf(old)))
        try {repo.restore(listOf(old.copy(id="new"),old.copy(notes="collision")));fail("Collision should reject entire import")}catch(_:IllegalArgumentException){}
        assertEquals(listOf("old"),repo.observeWorkouts().first().map {it.id})
    }
}
