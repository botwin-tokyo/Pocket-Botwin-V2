package com.pocketbotwin.feature.health

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName="health_runs")
data class HealthRunRow(@PrimaryKey val id:String,val payload:String)

@Entity(tableName="health_attempts",indices=[Index("dueAt"),Index(value=["runId","generation","slotIndex"],unique=true)])
data class HealthAttemptRow(@PrimaryKey val id:String,val runId:String?,val generation:Long,val slotIndex:Long?,val dueAt:Long,val payload:String)

@Dao interface HealthCollectionDao {
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun putRun(row:HealthRunRow)
    @Query("SELECT * FROM health_runs WHERE id=:id") suspend fun run(id:String):HealthRunRow?
    @Query("SELECT * FROM health_runs") suspend fun runs():List<HealthRunRow>
    @Query("SELECT * FROM health_runs") fun observeRuns():Flow<List<HealthRunRow>>
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun insert(row:HealthAttemptRow):Long
    @Update suspend fun update(row:HealthAttemptRow)
    @Query("SELECT * FROM health_attempts WHERE id=:id") suspend fun attempt(id:String):HealthAttemptRow?
    @Query("SELECT * FROM health_attempts") suspend fun attempts():List<HealthAttemptRow>
    @Query("SELECT * FROM health_attempts WHERE dueAt>=:start AND dueAt<:end ORDER BY dueAt DESC,id LIMIT 10000") fun observe(start:Long,end:Long):Flow<List<HealthAttemptRow>>
}

val HEALTH_MIGRATION_1_2=object:Migration(1,2) {
    override fun migrate(db:SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS health_runs (id TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS health_attempts (id TEXT NOT NULL PRIMARY KEY, runId TEXT, generation INTEGER NOT NULL, slotIndex INTEGER, dueAt INTEGER NOT NULL, payload TEXT NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_health_attempts_dueAt ON health_attempts(dueAt)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_health_attempts_runId_generation_slotIndex ON health_attempts(runId,generation,slotIndex)")
    }
}
