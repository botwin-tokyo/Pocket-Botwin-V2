package com.pocketbotwin.feature.health

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.contracts.HealthMetricRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Entity(tableName="health_metrics",indices=[Index("end")])
data class HealthMetricRow(@PrimaryKey val identity:String,val start:Long,val end:Long,val payload:String,val receivedAt:Long)
@Entity(tableName="health_metric_deleted") data class HealthMetricDeleted(@PrimaryKey val identity:String)
@Entity(tableName="health_metric_deletion_windows",primaryKeys=["start","end"])
data class HealthMetricDeletionWindow(val start:Long,val end:Long)
@Entity(tableName="health_metric_receipts")
data class HealthMetricReceiptRow(@PrimaryKey val key:String,val feature:Int,val decoderVersion:String,val status:String,val reason:String,val receivedAt:Long)

@Dao interface HealthMetricDao {
    @Query("SELECT * FROM health_metrics WHERE INSTR(payload,:marker)>0 AND end>=:start AND end<:end ORDER BY end,identity LIMIT 100000")
    fun observeKind(marker:String,start:Long,end:Long):Flow<List<HealthMetricRow>>
    @Query("SELECT COUNT(*) FROM health_metrics WHERE INSTR(payload,:marker)>0 AND end>=:start AND end<:end")
    fun countKind(marker:String,start:Long,end:Long):Flow<Long>
    @Query("SELECT * FROM health_metrics WHERE end>=:start AND end<:end ORDER BY end DESC,identity LIMIT :limit")
    fun observe(start:Long,end:Long,limit:Int):Flow<List<HealthMetricRow>>
    @Query("SELECT COUNT(*) FROM health_metrics WHERE end>=:start AND end<:end")
    fun count(start:Long,end:Long):Flow<Long>
    @Query("SELECT * FROM health_metrics WHERE end>=:start AND end<:end ORDER BY end,identity LIMIT :limit OFFSET :offset")
    suspend fun page(start:Long,end:Long,limit:Int,offset:Int):List<HealthMetricRow>
    @Query("SELECT * FROM health_metric_receipts ORDER BY receivedAt DESC,key LIMIT 100") fun receipts():Flow<List<HealthMetricReceiptRow>>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun put(row:HealthMetricRow)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun receipt(row:HealthMetricReceiptRow)
    @Query("SELECT COUNT(*) FROM health_metric_deleted WHERE identity=:identity") suspend fun deleted(identity:String):Int
    @Query("SELECT COUNT(*) FROM health_metric_deletion_windows WHERE start<=:time AND end>:time") suspend fun deletedTime(time:Long):Int
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun deleteWindow(row:HealthMetricDeletionWindow)
    @Query("INSERT OR IGNORE INTO health_metric_deleted SELECT identity FROM health_metrics WHERE end>=:start AND end<:end") suspend fun tombstone(start:Long,end:Long)
    @Query("DELETE FROM health_metrics WHERE end>=:start AND end<:end") suspend fun delete(start:Long,end:Long):Int
}

val HEALTH_MIGRATION_3_4=object:Migration(3,4) {
    override fun migrate(db:SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS health_metrics (identity TEXT NOT NULL PRIMARY KEY,start INTEGER NOT NULL,end INTEGER NOT NULL,payload TEXT NOT NULL,receivedAt INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_health_metrics_end ON health_metrics(end)")
        db.execSQL("CREATE TABLE IF NOT EXISTS health_metric_deleted (identity TEXT NOT NULL PRIMARY KEY)")
        db.execSQL("CREATE TABLE IF NOT EXISTS health_metric_deletion_windows (start INTEGER NOT NULL,end INTEGER NOT NULL,PRIMARY KEY(start,end))")
        db.execSQL("CREATE TABLE IF NOT EXISTS health_metric_receipts (key TEXT NOT NULL PRIMARY KEY,feature INTEGER NOT NULL,decoderVersion TEXT NOT NULL,status TEXT NOT NULL,reason TEXT NOT NULL,receivedAt INTEGER NOT NULL)")
    }
}

class RoomHealthMetricRepository(private val db:HealthDatabase):HealthMetricRepository {
    private val dao=db.metricDao()
    private val json=Json {encodeDefaults=true}
    private fun visible(row:HealthMetricRow):HealthMetricObservation {
        val value=json.decodeFromString<HealthMetricObservation>(row.payload)
        return if(value.end>row.receivedAt+300000)value.copy(qualified=false,qualification="Device timestamp is in the future; original retained for clock investigation") else value
    }
    override fun observeMetricKind(kind:String,start:Long,end:Long):Flow<HealthMetricRange> {
        require(kind.matches(Regex("[a-z0-9_]{1,80}")) && start>0 && end>start && end-start<=64L*86400000)
        val marker="\"kind\":\"$kind\""
        return combine(dao.observeKind(marker,start,end),dao.countKind(marker,start,end)) { rows,count ->
            HealthMetricRange(rows.map(::visible),count)
        }.flowOn(Dispatchers.Default)
    }
    override fun observeMetrics(start:Long,end:Long,limit:Int):Flow<HealthMetricRange> {
        require(start>0 && end>start && end-start<=32L*86400000 && limit in 1..10000)
        return combine(dao.observe(start,end,limit),dao.count(start,end)) {rows,count ->
            HealthMetricRange(rows.map(::visible),count)
        }.flowOn(Dispatchers.Default)
    }
    override fun observeMetricReceipts()=dao.receipts().map {rows -> rows.map {MetricReceipt(it.key,it.feature,it.decoderVersion,it.status,it.reason,it.receivedAt)} }
    override suspend fun saveMetrics(receipt:MetricReceipt,observations:List<HealthMetricObservation>) {
        require(observations.size<=20000 && receipt.reason.length<=1000 && receipt.key.length<=200)
        observations.forEach {it.validate()}
        db.withTransaction {
            observations.forEach {value -> if(dao.deleted(value.identity)==0 && dao.deletedTime(value.end)==0)
                dao.put(HealthMetricRow(value.identity,value.start,value.end,json.encodeToString(value),receipt.receivedAt)) }
            dao.receipt(HealthMetricReceiptRow(receipt.key,receipt.feature,receipt.decoderVersion,receipt.status,receipt.reason,receipt.receivedAt))
        }
    }
    override suspend fun deleteMetrics(start:Long,end:Long):Int = db.withTransaction {
        require(start>0 && end>start);dao.deleteWindow(HealthMetricDeletionWindow(start,end));dao.tombstone(start,end);dao.delete(start,end)
    }
    override suspend fun exportMetrics(start:Long,end:Long,write:suspend (String)->Unit) {
        require(start>0 && end>start)
        db.withTransaction {
            var offset=0
            while(true) {
                val page=dao.page(start,end,200,offset)
                if(page.isEmpty())break
                page.forEach {write(it.payload+"\n")};offset+=page.size
            }
        }
    }
}
