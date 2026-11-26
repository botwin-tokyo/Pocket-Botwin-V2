package com.pocketbotwin.feature.workout

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.contracts.WorkoutHealthSource
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import java.util.UUID

class WorkoutJourneyTest {
    @get:Rule val compose=createComposeRule()
    @Test fun createCustomExerciseInsideRoutineAndPersistIt() {
        val store=WorkoutLibraryStore(ApplicationProvider.getApplicationContext())
        val title="Custom routine ${UUID.randomUUID()}";val exerciseName="My exercise ${UUID.randomUUID()}"
        runBlocking {store.load();store.save(WorkoutRoutine("user:"+UUID.randomUUID(),title,entries=listOf(RoutineEntry("first","sample:march"))))}
        compose.setContent {PocketTheme {RoutinesScreen(store,true,{}, {})}}
        compose.onNodeWithText("Find a routine").performTextInput(title)
        compose.onNodeWithText("Edit").performScrollTo().performClick()
        compose.onNodeWithText("Create custom exercise").performScrollTo().performClick()
        compose.onNodeWithText("Exercise name").performTextInput(exerciseName)
        compose.onNodeWithText("Save",substring=false).performClick()
        compose.waitUntil(5000){store.exercises.value.any {it.name==exerciseName}}
        compose.onNodeWithText("Save routine").performClick()
        compose.waitUntil(5000){store.routines.value.first {it.name==title}.entries.size==2}
        runBlocking {store.load()}
        val saved=store.exercises.value.single {it.name==exerciseName}
        assertTrue(saved.custom);assertEquals(saved.id,store.routines.value.single {it.name==title}.entries.last().exerciseId)
    }
    @Test fun routineStartCompletePauseFinishAndSummary() {
        val store=WorkoutLibraryStore(ApplicationProvider.getApplicationContext())
        val title="UI acceptance ${UUID.randomUUID().toString().take(6)}"
        runBlocking {
            store.load()
            store.save(WorkoutRoutine("user:"+UUID.randomUUID(),title,entries=listOf(
                RoutineEntry("first","sample:march",listOf(SetTarget(durationSeconds=30,restSeconds=30))),
                RoutineEntry("second","sample:squat",listOf(SetTarget(reps=5,restSeconds=30)))
            )))
        }
        val rows=mutableStateOf<List<Workout>>(emptyList());val elapsed=mutableLongStateOf(1000L)
        val health=object:WorkoutHealthSource {
            override suspend fun context(start:Long,end:Long)=WorkoutHealthContext(status="Test fixture; no ring")
            override suspend fun measure()=Unit
            override suspend fun reconnect()=Unit
        }
        compose.setContent {PocketTheme {WorkoutHub(store,rows.value,elapsed.longValue,"test","",health,{}, {},
            onStart={activity,snapshot,_->val now=System.currentTimeMillis();rows.value=listOf(Workout("ui",activity,now,elapsed.longValue,"test",details=WorkoutDetails(snapshot=snapshot,intervals=listOf(WorkoutInterval(WorkoutIntervalKind.WORK,now,elapsed.longValue)))))},
            onManual={},onNotes={_,_->},onCorrect={_,_->},onCommand={id,command->elapsed.longValue+=1000;rows.value=rows.value.map {if(it.id==id)it.transition(command,System.currentTimeMillis(),elapsed.longValue,"test") else it}})}}
        compose.onNodeWithText("Routines").performClick()
        compose.onNodeWithText("Find a routine").performTextInput(title)
        compose.onNodeWithText("Start workout").performScrollTo().performClick()
        compose.onNodeWithTag("workout-player").performScrollToNode(hasText("Complete set · rest 30s"))
        compose.onNodeWithText("Complete set · rest 30s").performClick()
        compose.runOnIdle {assertEquals(1,rows.value.single().details!!.sets.size)}
        compose.onNodeWithText("Switch exercise:",substring=true).performClick()
        compose.onNodeWithText("2.",substring=true).performClick()
        compose.runOnIdle {assertEquals(1,rows.value.single().details!!.cursor);assertEquals(1,rows.value.single().details!!.sets.size)}
        compose.onNodeWithText("Switch exercise:",substring=true).performClick()
        compose.onNodeWithText("1.",substring=true).performClick()
        compose.runOnIdle {assertEquals(0,rows.value.single().details!!.cursor)}
        compose.onNodeWithTag("workout-player").performScrollToNode(hasText("Pause"))
        compose.onNodeWithText("Pause",substring=false).performClick()
        compose.runOnIdle {assertEquals(WorkoutState.PAUSED,rows.value.single().state)}
        compose.onNodeWithText("Resume",substring=false).performClick()
        compose.onNodeWithText("Finish",substring=false).performClick()
        compose.onNodeWithText("Finish this workout?").assertIsDisplayed()
        compose.onAllNodesWithText("Finish",substring=false).onLast().performClick()
        compose.runOnIdle {assertEquals(WorkoutState.COMPLETED,rows.value.single().state)}
        compose.onNodeWithText(title).performClick()
        compose.onNodeWithText("1 performed / 2 planned sets · 0 skipped").assertIsDisplayed()
    }
}
