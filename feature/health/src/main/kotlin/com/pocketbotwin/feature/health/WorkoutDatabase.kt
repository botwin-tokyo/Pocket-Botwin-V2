package com.pocketbotwin.feature.health

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.pocketbotwin.core.contracts.WorkoutRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

@Entity(tableName = "workouts")
data class WorkoutRow(@PrimaryKey val id: String, val payload: String)
@Entity(tableName = "workout_details")
data class WorkoutDetailsRow(@PrimaryKey val id:String,val payload:String)
val HEALTH_MIGRATION_5_6 = object: Migration(5,6) {
    override fun migrate(db:SupportSQLiteDatabase) { db.execSQL("CREATE TABLE IF NOT EXISTS workout_details (id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))") }
}
@Dao interface WorkoutDao {
    @Query("SELECT * FROM workout_details WHERE id=:id") suspend fun details(id:String):WorkoutDetailsRow?
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun putDetails(row:WorkoutDetailsRow)

    @Query("SELECT * FROM workouts") fun observe(): kotlinx.coroutines.flow.Flow<List<WorkoutRow>>
    @Query("SELECT * FROM workouts") suspend fun all(): List<WorkoutRow>
    @Query("SELECT * FROM workouts WHERE id=:id") suspend fun get(id: String): WorkoutRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: WorkoutRow)
}
val HEALTH_MIGRATION_4_5 = object : Migration(4,5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS workouts (id TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
    }
}
class RoomWorkoutRepository(private val db: HealthDatabase) : WorkoutRepository {
    private val dao = db.workoutDao()
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private suspend fun decode(row: WorkoutRow): Workout {
        val workout=json.decodeFromString<Workout>(row.payload)
        return workout.copy(details=dao.details(row.id)?.let {json.decodeFromString<WorkoutDetails>(it.payload)} ?: workout.details)
    }
    private suspend fun put(value: Workout) {
        value.details?.let {dao.putDetails(WorkoutDetailsRow(value.id,json.encodeToString(it)))}
        dao.put(WorkoutRow(value.id,json.encodeToString(value.copy(details=null))))
    }
    override fun observeWorkouts() = dao.observe().map { rows -> rows.map {decode(it)}.filter { it.state != WorkoutState.DISCARDED }.sortedByDescending { it.startedAt } }
    override suspend fun start(wall: Long, elapsed: Long, boot: String): Workout = db.withTransaction {
        recover(boot)
        dao.all().map {decode(it)}.firstOrNull { it.running } ?: Workout(
            java.util.UUID.randomUUID().toString(), startedAt=wall, startedElapsed=elapsed, bootId=boot
        ).also { put(it) }
    }
    override suspend fun stop(id: String, wall: Long, elapsed: Long, boot: String) = db.withTransaction {
        val old=dao.get(id)?.let {decode(it)} ?: return@withTransaction
        if(!old.running) return@withTransaction
        if(old.details!=null) {put(old.transition(WorkoutCommand.Finish,wall,elapsed,boot));return@withTransaction}
        val duration=old.elapsed(elapsed,boot)
        put(old.copy(state=if(duration==null) WorkoutState.INTERRUPTED else WorkoutState.COMPLETED,
            endedAt=if(duration==null) null else wall, durationMillis=duration,
            clockChanged=duration!=null && (wall<old.startedAt || kotlin.math.abs(wall-old.startedAt-duration)>5000)))
    }
    override suspend fun recover(boot: String) = db.withTransaction {
        dao.all().map {decode(it)}.filter { it.running && it.bootId!=boot }.forEach {
            put(it.copy(state=WorkoutState.INTERRUPTED))
        }
    }
    override suspend fun correctInterrupted(id: String, durationMillis: Long) = db.withTransaction {
        require(durationMillis in 1..48L*3600000)
        val old=dao.get(id)?.let {decode(it)} ?: return@withTransaction
        require(old.state==WorkoutState.INTERRUPTED)
        put(old.copy(state=WorkoutState.COMPLETED,durationMillis=durationMillis,endedAt=old.startedAt+durationMillis,source="manual_corrected"))
    }
    override suspend fun updateNotes(id: String, notes: String) = db.withTransaction {
        require(notes.length<=2000)
        dao.get(id)?.let {decode(it)}?.let { put(it.copy(notes=notes)) }
        Unit
    }
    override suspend fun discard(id: String) = db.withTransaction {
        dao.get(id)?.let {decode(it)}?.let { require(!it.running);put(it.copy(state=WorkoutState.DISCARDED,notes="")) }
        Unit
    }

    override suspend fun startSession(activity:String,snapshot:RoutineSnapshot,wall:Long,elapsed:Long,boot:String,route:Boolean):Workout = db.withTransaction {
        recover(boot)
        dao.all().map {decode(it)}.firstOrNull {it.running} ?: Workout(java.util.UUID.randomUUID().toString(),activity,wall,elapsed,boot,
            version="workout-v2",details=WorkoutDetails(snapshot=snapshot,routeEnabled=route,intervals=listOf(WorkoutInterval(WorkoutIntervalKind.WORK,wall,elapsed)))).also {put(it)}
    }
    override suspend fun command(id:String,command:WorkoutCommand,wall:Long,elapsed:Long,boot:String) = db.withTransaction {
        if(command==WorkoutCommand.Recover)require(dao.all().map {decode(it)}.none {it.running && it.id!=id}) {"Finish the current workout before recovering another"}
        dao.get(id)?.let {decode(it)}?.let {put(it.transition(command,wall,elapsed,boot))};Unit
    }
    override suspend fun saveManual(workout:Workout) = db.withTransaction {
        require(workout.state==WorkoutState.COMPLETED && (workout.durationMillis ?: 0) in 1..172800000)
        require(dao.get(workout.id)==null) {"Workout already exists"}
        put(workout)
    }
    override suspend fun restore(workouts:List<Workout>):WorkoutImportResult = db.withTransaction {
        require(workouts.size<=10000 && workouts.map {it.id}.distinct().size==workouts.size)
        var added=0;var duplicate=0
        workouts.forEach {w->
            w.validateArchive();require(!w.running)
            val old=dao.get(w.id)?.let {decode(it)}
            if(old==null){put(w);added++}else {require(old.copy(details=old.details?.copy(routeEnabled=false))==w){"Existing workout ID has different data; archive not applied"};duplicate++}
        }
        WorkoutImportResult(added,duplicate)
    }
    override suspend fun export(write: suspend (String)->Unit) {
        val rows=db.withTransaction { dao.all().map {decode(it)}.filter { it.state!=WorkoutState.DISCARDED } }
        write(WorkoutArchive.HEADER)
        rows.forEach { write(WorkoutArchive.line(it)) }
    }
}
