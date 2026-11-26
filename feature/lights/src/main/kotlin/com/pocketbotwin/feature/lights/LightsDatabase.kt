package com.pocketbotwin.feature.lights

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.pocketbotwin.core.model.LightsDisk

@Entity(tableName="lights_documents",primaryKeys=["scope","key"])
data class LightDocument(val scope:String,val key:String,val body:String,@ColumnInfo(defaultValue="1") val formatVersion:Int=2)
@Dao interface LightsDao {
    @Query("SELECT * FROM lights_documents WHERE scope=:scope") suspend fun rows(scope:String):List<LightDocument>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun put(rows:List<LightDocument>)
    @Query("DELETE FROM lights_documents WHERE scope=:scope") suspend fun clear(scope:String)
}
@Database(entities=[LightDocument::class],version=2,exportSchema=true)
abstract class LightsDatabase:RoomDatabase() {
    abstract fun lights():LightsDao
    companion object {
        val MIGRATION_1_2=object:Migration(1,2){override fun migrate(db:SupportSQLiteDatabase){db.execSQL("ALTER TABLE lights_documents ADD COLUMN formatVersion INTEGER NOT NULL DEFAULT 1")}}
        fun open(context:Context)=Room.databaseBuilder(context.applicationContext,LightsDatabase::class.java,"lights_v1.db").addMigrations(MIGRATION_1_2).build()
    }
}
/** Chunked transactional snapshot avoids Android CursorWindow size limits for large future homes. */
class LightsStore(private val db:LightsDatabase) {
    private val json=Json {ignoreUnknownKeys=true;encodeDefaults=true}
    suspend fun load(scope:String):LightsDisk {
        val rows=db.lights().rows(scope);if(rows.isEmpty())return LightsDisk()
        require(rows.all {it.formatVersion in 1..2}){"Unsupported lights storage version"}
        return json.decodeFromString(rows.sortedBy {it.key}.joinToString(""){it.body})
    }
    suspend fun save(scope:String,value:LightsDisk) {
        val body=json.encodeToString(value);require(body.length<=16*1024*1024){"Lights storage limit reached"}
        val rows=body.chunked(100_000).mapIndexed {i,s->LightDocument(scope,i.toString().padStart(5,'0'),s)}
        db.withTransaction {db.lights().clear(scope);db.lights().put(rows)}
    }
}
