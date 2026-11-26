package com.pocketbotwin.feature.shopping

import android.content.Context
import androidx.room.*
import com.pocketbotwin.core.model.ShoppingDisk
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One transactional document per endpoint keeps snapshots, drafts and outbox atomic. */
@Entity(tableName="shopping_state") data class ShoppingRow(@PrimaryKey val endpoint:String,val payload:String)
@Dao interface ShoppingDao {
    @Query("SELECT * FROM shopping_state WHERE endpoint=:endpoint") suspend fun read(endpoint:String):ShoppingRow?
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun put(row:ShoppingRow)
}
@Database(entities=[ShoppingRow::class],version=1,exportSchema=true)
abstract class ShoppingDatabase:RoomDatabase() {
    abstract fun shopping():ShoppingDao
    companion object {
        fun open(context:Context)=Room.databaseBuilder(context.applicationContext,ShoppingDatabase::class.java,"shopping_v1.db").build()
    }
}
class ShoppingStore(private val db:ShoppingDatabase) {
    private val json=Json {encodeDefaults=true;ignoreUnknownKeys=true}
    suspend fun load(endpoint:String):ShoppingDisk = db.shopping().read(endpoint)?.let {json.decodeFromString<ShoppingDisk>(it.payload)} ?: ShoppingDisk()
    suspend fun save(endpoint:String,value:ShoppingDisk) {
        require(value.pending.size<=5000){"Sync pending changes before adding more"}
        val encoded=json.encodeToString(value)
        require(encoded.length<=16_000_000){"Shopping storage limit reached; existing data is intact"}
        db.withTransaction {db.shopping().put(ShoppingRow(endpoint,encoded))}
    }
}
