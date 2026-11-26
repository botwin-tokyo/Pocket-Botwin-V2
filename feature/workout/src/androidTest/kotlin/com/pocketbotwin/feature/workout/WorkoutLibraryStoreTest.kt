package com.pocketbotwin.feature.workout
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assert.*
import java.util.UUID

class WorkoutLibraryStoreTest {
    @Test fun portableCustomRoutineHandlesCleanInstallConflictAndFailedImport() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        fun library(): WorkoutLibraryStore {
            val dir = java.io.File(app.cacheDir, "workout-import-${UUID.randomUUID()}").apply { mkdirs() }
            return WorkoutLibraryStore(object : android.content.ContextWrapper(app) { override fun getNoBackupFilesDir() = dir })
        }
        val source = library()
        source.load()
        val custom = ExerciseDefinition("custom:fixture", "Cable row", instructions = listOf("Pause"), custom = true)
        source.saveExercise(custom)
        val builtIn = source.exercises.value.first { !it.custom }
        val routine = WorkoutRoutine("user:fixture", "Mixed workout", entries = listOf(
            RoutineEntry("a", custom.id), RoutineEntry("b", builtIn.id)))
        val file = source.exportRoutine(routine)
        val fresh = library()
        val imported = fresh.importRoutine(file)
        assertEquals(listOf(custom, builtIn), fresh.snapshot(imported).exercises.map { it.exercise })
        assertEquals(imported, fresh.importRoutine(file))
        val other = library()
        other.load()
        other.saveExercise(custom.copy(name = "Different local exercise"))
        val copy = other.importRoutine(file)
        assertNotEquals(custom.id, copy.entries.first().exerciseId)
        assertEquals("Cable row", other.snapshot(copy).exercises.first().exercise.name)
        assertEquals("Different local exercise", other.exercises.value.single { it.id == custom.id }.name)
        val empty = library()
        assertTrue(runCatching { empty.importRoutine(file.replace(builtIn.id, "missing-library-entry")) }.isFailure)
        empty.load()
        assertFalse(empty.exercises.value.any { it.custom })
        val legacy = source.exportRoutine(routine.copy(entries = routine.entries.takeLast(1)))
        assertEquals(builtIn, empty.snapshot(empty.importRoutine(legacy)).exercises.single().exercise)
    }
    @Test fun catalogTemplatesAndSnapshotIsolation()=runBlocking {
        val store=WorkoutLibraryStore(ApplicationProvider.getApplicationContext());store.load()
        assertEquals(2,store.exercises.value.count {!it.custom})
        assertEquals(1,store.routines.value.count {it.template})
        store.routines.value.filter {it.template}.forEach {it.validate();assertTrue(store.snapshot(it).exercises.isNotEmpty())}
        val entries=store.exercises.value.take(2).map {RoutineEntry(UUID.randomUUID().toString(),it.id,listOf(SetTarget(reps=5),SetTarget(reps=8)),"superset")}
        val routine=WorkoutRoutine("user:"+UUID.randomUUID(),"Isolation fixture",entries=entries)
        store.save(routine);val snapshot=store.snapshot(routine)
        assertEquals(4,snapshot.exercises.size)
        assertEquals(entries[0].exerciseId,snapshot.exercises[2].exercise.id)
        store.save(routine.copy(name="Changed",entries=entries.reversed()))
        assertEquals("Isolation fixture",snapshot.name)
        val reopened=WorkoutLibraryStore(ApplicationProvider.getApplicationContext());reopened.load()
        assertEquals("Changed",reopened.routines.value.first {it.id==routine.id}.name)
    }
}
