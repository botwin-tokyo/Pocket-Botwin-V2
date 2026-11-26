package com.pocketbotwin.feature.transfer

import android.content.Context
import androidx.room.*
import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.Json

@Entity(tableName="transfer_scopes") data class TransferRow(@PrimaryKey val scope:String,val payload:String)
@Dao interface TransferDao {
    @Query("SELECT * FROM transfer_scopes WHERE scope=:scope") suspend fun read(scope:String):TransferRow?
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun write(row:TransferRow)
    @Query("DELETE FROM transfer_scopes WHERE scope=:scope") suspend fun delete(scope:String)
}
@Database(entities=[TransferRow::class],version=1,exportSchema=true)
abstract class TransferDatabase:RoomDatabase() {
    abstract fun dao():TransferDao
    companion object { fun open(context:Context)=Room.databaseBuilder(context,TransferDatabase::class.java,"transfer-inbox.db").build() }
}
/** One atomic scoped snapshot keeps inbox changes and cursor advancement inseparable. Never contains keys or file bytes. */
class TransferStore(private val dao:TransferDao) {
    companion object {fun open(context:Context)=TransferStore(TransferDatabase.open(context).dao())}
    private val json=Json { ignoreUnknownKeys=true }
    suspend fun read(scope:String):TransferDisk=dao.read(scope)?.let {json.decodeFromString<TransferDisk>(it.payload)} ?: TransferDisk()
    suspend fun write(scope:String,value:TransferDisk) {
        val encoded=json.encodeToString(TransferDisk.serializer(),value)
        require(encoded.toByteArray().size<=20*1024*1024)
        dao.write(TransferRow(scope,encoded))
    }
    suspend fun delete(scope:String)=dao.delete(scope)
}
object TransferReducer {
    fun snapshot(old:TransferDisk,items:List<TransferSummary>,cursor:String,now:Long):TransferDisk {
        require(items.size<=10000 && items.map {it.id}.distinct().size==items.size)
        val ids=items.map {it.id}.toSet()
        return old.copy(items=items.sortedByDescending {it.publishedAt},cursor=cursor,syncedAt=now,
            details=old.details.filterKeys {it in ids},opened=old.opened.intersect(ids),
            // Initial baseline is silent, later snapshots retain unseen arrivals for notification.
            notified=if(old.cursor==null)ids else old.notified.intersect(ids),
            downloads=old.downloads.filterValues {it.deliveryId in ids},receipts=old.receipts.filterKeys {it in ids},deletes=old.deletes.filterKeys {it in ids})
    }
    fun changes(old:TransferDisk,page:TransferChanges,now:Long):TransferDisk {
        val items=old.items.associateBy {it.id}.toMutableMap()
        val removed=mutableSetOf<String>()
        page.events.forEach { event -> when(event.kind) {
            "created" -> {val summary=requireNotNull(event.summary);require(summary.id==event.deliveryId);items[summary.id]=summary}
            "deleted","expired" -> {items.remove(event.deliveryId);removed.add(event.deliveryId)}
            else -> error("Unknown change type")
        } }
        require(items.size<=10000)
        return old.copy(items=items.values.sortedByDescending {it.publishedAt},cursor=page.nextCursor,syncedAt=now,
            details=old.details.filterKeys {it !in removed},opened=old.opened-removed,notified=old.notified-removed,
            downloads=old.downloads.filterValues {it.deliveryId !in removed},receipts=old.receipts.filterKeys {it !in removed},deletes=old.deletes.filterKeys {it !in removed})
    }
}
