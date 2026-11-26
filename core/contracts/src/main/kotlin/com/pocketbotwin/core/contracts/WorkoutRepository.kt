package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.Workout
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow

interface WorkoutRepository {
    fun observeWorkouts(): Flow<List<Workout>>
    suspend fun start(wall: Long, elapsed: Long, boot: String): Workout
    suspend fun stop(id: String, wall: Long, elapsed: Long, boot: String)
    suspend fun recover(boot: String)
    suspend fun correctInterrupted(id: String, durationMillis: Long)
    suspend fun updateNotes(id: String, notes: String)
    suspend fun discard(id: String)
    suspend fun export(write: suspend (String) -> Unit)
    suspend fun startSession(activity:String,snapshot:RoutineSnapshot,wall:Long,elapsed:Long,boot:String,route:Boolean=false):Workout
    suspend fun command(id:String,command:WorkoutCommand,wall:Long,elapsed:Long,boot:String)
    suspend fun saveManual(workout:Workout)
    suspend fun restore(workouts:List<Workout>):WorkoutImportResult
}

interface WorkoutHealthSource {
    suspend fun latestBodyWeight(before:Long):BodyMeasurement? = null
    suspend fun context(start:Long,end:Long):WorkoutHealthContext
    suspend fun measure()
    suspend fun reconnect()
}
