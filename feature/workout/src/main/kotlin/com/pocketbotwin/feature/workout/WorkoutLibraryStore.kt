package com.pocketbotwin.feature.workout

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.content.ContentValues
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

class WorkoutLibraryStore(private val context:Context) {
    private val json=Json {ignoreUnknownKeys=true;encodeDefaults=true}
    private val lock=Mutex()
    private val helper=object:SQLiteOpenHelper(context,File(context.noBackupFilesDir,"workout-library.db").absolutePath,null,1) {
        override fun onCreate(db:SQLiteDatabase) {
            db.execSQL("CREATE TABLE routines(id TEXT PRIMARY KEY NOT NULL,payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE exercises(id TEXT PRIMARY KEY NOT NULL,payload TEXT NOT NULL)")
            db.execSQL("CREATE TABLE favorites(id TEXT PRIMARY KEY NOT NULL)")
            db.execSQL("CREATE TABLE preferences(id TEXT PRIMARY KEY NOT NULL,payload TEXT NOT NULL)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int) {error("Explicit migration required")}
    }
    val exercises=MutableStateFlow<List<ExerciseDefinition>>(emptyList())
    val routines=MutableStateFlow<List<WorkoutRoutine>>(emptyList())
    val favorites=MutableStateFlow<Set<String>>(emptySet())
    private var catalog:List<ExerciseDefinition> = emptyList()
    private var templates:List<WorkoutRoutine> = emptyList()
    private fun rows(table:String):List<String> = helper.readableDatabase.rawQuery("SELECT payload FROM $table",null).use {c->buildList {while(c.moveToNext())add(c.getString(0))}}
    suspend fun load()=withContext(Dispatchers.IO) {lock.withLock {
        if(catalog.isEmpty()) {
            catalog=context.assets.open("workout/catalog.json").bufferedReader().use {json.decodeFromString<List<ExerciseDefinition>>(it.readText())}
            templates=context.assets.open("workout/templates.json").bufferedReader().use {json.decodeFromString<List<WorkoutRoutine>>(it.readText())}
            val ids = catalog.map { it.id }.toSet()
            require(ids.isNotEmpty() && ids.size == catalog.size)
            require(templates.all { it.template && it.entries.all { entry -> entry.exerciseId in ids } })
        }
        refresh()
    }}
    private fun refresh() {
        exercises.value=catalog+rows("exercises").map {json.decodeFromString<ExerciseDefinition>(it)}
        routines.value=templates+rows("routines").map {json.decodeFromString<WorkoutRoutine>(it)}
        favorites.value=helper.readableDatabase.rawQuery("SELECT id FROM favorites",null).use {c->buildSet {while(c.moveToNext())add(c.getString(0))}}
    }
    suspend fun save(routine:WorkoutRoutine)=withContext(Dispatchers.IO) {lock.withLock {
        routine.validate();require(!routine.template && routine.id.startsWith("user:"))
        require(routine.entries.all {e->exercises.value.any {it.id==e.exerciseId}})
        val old=routines.value.firstOrNull {it.id==routine.id}
        put("routines",routine.id,json.encodeToString(routine.copy(revision=(old?.revision ?: 0)+1)));refresh()
    }}
    suspend fun saveExercise(exercise:ExerciseDefinition)=withContext(Dispatchers.IO) {lock.withLock {
        validateCustom(exercise)
        put("exercises",exercise.id,json.encodeToString(exercise));refresh()
    }}
    private fun validateCustom(exercise: ExerciseDefinition) {
        require(exercise.custom && exercise.id.startsWith("custom:") && exercise.name.isNotBlank() && exercise.name.length<=200)
        require(exercise.fields.isNotEmpty() && exercise.fields.all {it in listOf("weight","repetition","duration","distance")})
    }
    suspend fun favorite(id:String)=withContext(Dispatchers.IO) {lock.withLock {
        if(id in favorites.value)helper.writableDatabase.delete("favorites","id=?",arrayOf(id))
        else helper.writableDatabase.insertOrThrow("favorites",null,ContentValues().apply {put("id",id)})
        refresh()
    }}
    private fun put(table:String,id:String,payload:String) {
        helper.writableDatabase.insertWithOnConflict(table,null,ContentValues().apply {put("id",id);put("payload",payload)},SQLiteDatabase.CONFLICT_REPLACE).also {check(it!=-1L)}
    }
    suspend fun preference(id:String):String?=withContext(Dispatchers.IO) {helper.readableDatabase.rawQuery("SELECT payload FROM preferences WHERE id=?",arrayOf(id)).use {if(it.moveToFirst())it.getString(0) else null}}
    suspend fun preference(id:String,value:String)=withContext(Dispatchers.IO) {put("preferences",id,value)}
    fun snapshot(routine:WorkoutRoutine):RoutineSnapshot {
        routine.validate()
        val map=exercises.value.associateBy {it.id}
        return RoutineSnapshot(routine.id,routine.revision,routine.name,buildList {
            repeat(routine.rounds) {round->
                var index=0
                while(index<routine.entries.size) {
                    val first=routine.entries[index]
                    val group=if(first.group.isBlank())listOf(first) else routine.entries.drop(index).takeWhile {it.group==first.group}
                    if(group.size==1) add(PlannedExercise("${first.id}:$round",requireNotNull(map[first.exerciseId]),first.targets,first.group,first.side))
                    else repeat(group.maxOf {it.targets.size}) {set->group.forEach {e->e.targets.getOrNull(set)?.let {target->add(PlannedExercise("${e.id}:$round:$set",requireNotNull(map[e.exerciseId]),listOf(target),e.group,e.side))}}}
                    index+=group.size
                }
            }
        })
    }
    fun exportRoutine(routine: WorkoutRoutine): String {
        val definitions = exercises.value.associateBy { it.id }
        val custom = routine.entries.map { it.exerciseId }.distinct().map { id ->
            requireNotNull(definitions[id]) { "Exercise missing from the library" }
        }.filter { it.custom }
        val plain = json.encodeToJsonElement(routine).jsonObject
        val encoded = if (custom.isEmpty()) plain else JsonObject(plain + mapOf(
            "formatVersion" to JsonPrimitive(2),
            "customExercises" to json.encodeToJsonElement(custom)
        ))
        return encoded.toString().also { require(it.toByteArray().size <= 2_000_000) { "Routine exceeds the export size limit" } }
    }

    suspend fun importRoutine(text: String): WorkoutRoutine = withContext(Dispatchers.IO) {
        require(text.toByteArray().size <= 2_000_000)
        val document = json.parseToJsonElement(text).jsonObject
        val version = document["formatVersion"]?.jsonPrimitive?.int ?: 1
        require(version in 1..2) { "Unsupported routine file version" }
        val custom = document["customExercises"]?.let {
            require(version == 2)
            json.decodeFromJsonElement<List<ExerciseDefinition>>(it)
        }.orEmpty()
        val routine = json.decodeFromJsonElement<WorkoutRoutine>(document)
        routine.validate()
        val referenced = routine.entries.map { it.exerciseId }.toSet()
        require(custom.size == custom.distinctBy { it.id }.size && custom.all { it.id in referenced })
        custom.forEach(::validateCustom)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        val id = "user:import-$digest"
        load()
        lock.withLock {
            val db = helper.writableDatabase
            db.beginTransaction()
            val imported = try {
                val existing = db.rawQuery("SELECT payload FROM routines WHERE id=?", arrayOf(id)).use { c ->
                    if (c.moveToFirst()) json.decodeFromString<WorkoutRoutine>(c.getString(0)) else null
                }
                val result = existing ?: run {
                    val local = (catalog + rows("exercises").map { json.decodeFromString<ExerciseDefinition>(it) }).associateBy { it.id }
                    val remapped = custom.associate { exercise ->
                        val match = local[exercise.id]
                        val target = if (match == null || match == exercise) exercise
                            else exercise.copy(id = "custom:" + UUID.randomUUID())
                        if (target != match) put("exercises", target.id, json.encodeToString(target))
                        exercise.id to target.id
                    }
                    val entries = routine.entries.map { entry ->
                        require(entry.exerciseId in local || entry.exerciseId in remapped) { "Routine references a missing exercise" }
                        entry.copy(exerciseId = remapped[entry.exerciseId] ?: entry.exerciseId)
                    }
                    routine.copy(id = id, template = false, archived = false, revision = 1, entries = entries).also {
                        put("routines", id, json.encodeToString(it))
                    }
                }
                db.setTransactionSuccessful()
                result
            } finally { db.endTransaction() }
            refresh()
            imported
        }
    }
}
