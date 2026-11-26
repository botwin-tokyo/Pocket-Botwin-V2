package com.pocketbotwin.feature.health

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.contracts.SleepRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.encodeToString

@Entity(tableName = "sleep_records", indices = [Index("end"), Index("identity")])
data class SleepRow(@PrimaryKey val id: String, val identity: String, val start: Long, val end: Long,
    val payload: String, val raw: String?, val receivedAt: Long, val acquisition: String)
@Entity(tableName = "sleep_deleted") data class SleepDeleted(@PrimaryKey val identity: String)
data class SleepView(val id:String,val payload:String,val receivedAt:Long,val acquisition:String)

@Dao interface SleepDao {
    @Query("SELECT id,payload,receivedAt,acquisition FROM sleep_records WHERE end>=:start AND end<:end AND (acquisition NOT IN ('DIRECT_RING_DOWNLOAD','LOCAL_MODEL_ANALYSIS') OR end<=receivedAt+300000) ORDER BY end DESC,id")
    fun observeRange(start: Long, end: Long): Flow<List<SleepView>>
    @Query("SELECT id,payload,receivedAt,acquisition FROM sleep_records WHERE acquisition NOT IN ('DIRECT_RING_DOWNLOAD','LOCAL_MODEL_ANALYSIS') OR end<=receivedAt+300000 ORDER BY end DESC, id LIMIT :limit") fun observe(limit: Int): Flow<List<SleepView>>
    @Query("SELECT * FROM sleep_records WHERE id=:id") suspend fun get(id: String): SleepRow?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(row: SleepRow): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun receipt(row: SleepDeleted)
    @Query("SELECT COUNT(*) FROM sleep_deleted WHERE identity=:identity") suspend fun deleted(identity: String): Int
    @Query("DELETE FROM sleep_records WHERE identity=:identity") suspend fun delete(identity: String)
    @Query("SELECT COALESCE(SUM(LENGTH(raw)/2),0) FROM sleep_records") suspend fun rawBytes(): Long
    @Query("SELECT * FROM sleep_records WHERE end>=:start AND end<:end ORDER BY end,id LIMIT :limit OFFSET :offset")
    suspend fun page(start: Long, end: Long, limit: Int, offset: Int): List<SleepRow>
}

val HEALTH_MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS sleep_records (id TEXT NOT NULL PRIMARY KEY, identity TEXT NOT NULL, start INTEGER NOT NULL, end INTEGER NOT NULL, payload TEXT NOT NULL, raw TEXT, receivedAt INTEGER NOT NULL, acquisition TEXT NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_sleep_records_end ON sleep_records(end)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_sleep_records_identity ON sleep_records(identity)")
        db.execSQL("CREATE TABLE IF NOT EXISTS sleep_deleted (identity TEXT NOT NULL PRIMARY KEY)")
    }
}

class RoomSleepRepository(private val db: HealthDatabase, private val rawQuota: Long = 100L * 1024 * 1024) : SleepRepository {
    private val dao = db.sleepDao()
    private fun decode(row: SleepRow) = SavedSleep(row.id, SleepArchive.json.decodeFromString<SleepRecord>(row.payload).copy(rawHex = row.raw), row.receivedAt, row.acquisition)
    override fun observeSleepRange(startInclusive: Long, endExclusive: Long): Flow<List<SavedSleep>> {
        require(endExclusive > startInclusive && endExclusive-startInclusive <= 32L*86400000)
        return dao.observeRange(startInclusive,endExclusive).map { rows -> rows.map {
            SavedSleep(it.id,SleepArchive.json.decodeFromString<SleepRecord>(it.payload),it.receivedAt,it.acquisition)
        } }.flowOn(Dispatchers.Default)
    }
    override fun observeSleep(limit: Int): Flow<List<SavedSleep>> {
        require(limit in 1..10000)
        return dao.observe(limit).map { rows -> rows.map { SavedSleep(it.id,SleepArchive.json.decodeFromString<SleepRecord>(it.payload),it.receivedAt,it.acquisition) } }.flowOn(Dispatchers.Default)
    }
    override suspend fun importSleep(records: List<SleepRecord>): SleepImportReport = save(records,"IMPORTED_ARCHIVE")
    suspend fun saveDirect(records:List<SleepRecord>):SleepImportReport {
        require(records.all {it.source==SleepSource.DIRECT_RING})
        return save(records,"DIRECT_RING_DOWNLOAD")
    }
    suspend fun saveAnalysis(records:List<SleepRecord>):SleepImportReport = save(records,"LOCAL_MODEL_ANALYSIS")
    private suspend fun save(records:List<SleepRecord>,acquisition:String):SleepImportReport {
        require(records.size in 1..10000)
        records.forEach { it.validate() }
        // Bounded atomic chunks allow re-import to resume after interruption, with no duplicate records.
        var added = 0; var duplicates = 0; var deleted = 0
        for (chunk in records.chunked(50)) {
            val result = db.withTransaction {
                var a = 0; var d = 0; var x = 0
                var bytes = dao.rawBytes()
                for (record in chunk) {
                    val identity = SleepArchive.identity(record)
                    val id = SleepArchive.id(record)
                    if (dao.deleted(identity) > 0) { x++; continue }
                    if (dao.get(id) != null) { d++; continue }
                    val size = (record.rawHex?.length ?: 0) / 2
                    require(bytes + size <= rawQuota) { "Sleep raw storage full; export/delete records before retrying. Earlier chunks may already be saved." }
                    check(dao.insert(SleepRow(id, identity, record.start, record.end,
                        SleepArchive.json.encodeToString(record.copy(rawHex = null)), record.rawHex,
                        System.currentTimeMillis(), acquisition)) != -1L)
                    bytes += size; a++
                }
                SleepImportReport(a, d, x)
            }
            added += result.added; duplicates += result.duplicate; deleted += result.deleted
        }
        return SleepImportReport(added, duplicates, deleted)
    }
    override suspend fun deleteSleep(id: String) = db.withTransaction {
        dao.get(id)?.let { dao.receipt(SleepDeleted(it.identity)); dao.delete(it.identity) }; Unit
    }
    override suspend fun exportSleep(start: Long, end: Long, csv: Boolean, write: suspend (String) -> Unit) {
        require(end > start)
        // Single read transaction gives a consistent snapshot while paginating.
        db.withTransaction {
            if (csv) write("source,source_id,device,start_utc_ms,end_utc_ms,offset_seconds,wake_date,session_span_ms,reported_sleep_ms,stage_coverage_ms,complete,acquisition,stage_algorithm\n")
            var offset = 0
            while (true) {
                val rows = dao.page(start, end, 100, offset)
                if (rows.isEmpty()) break
                for (row in rows) {
                    val r = decode(row).record
                    write(if (!csv) SleepArchive.line(r) else listOf(r.source.name, r.sourceId, r.device, r.start.toString(), r.end.toString(), r.offsetSeconds.toString(), r.wakeDate,
                        r.spanMillis.toString(), r.sleepMillis?.toString() ?: "", r.stagedMillis.toString(), r.complete.toString(), row.acquisition,r.stageAlgorithm ?: "").joinToString(",") { SleepArchive.csv(it) } + "\n")
                }
                offset += rows.size
            }
        }
    }
}
