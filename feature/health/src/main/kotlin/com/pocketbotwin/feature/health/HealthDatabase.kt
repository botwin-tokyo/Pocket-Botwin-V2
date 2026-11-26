package com.pocketbotwin.feature.health

import android.content.Context
import androidx.room.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.contracts.HealthRepository
import com.pocketbotwin.core.contracts.HealthCollectionRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.security.MessageDigest

@Entity(tableName = "health_events", indices = [Index("receivedAt"), Index(value = ["sessionId", "ordinal"], unique = true)])
data class HealthRow(
    @PrimaryKey val id: String, val sessionId: String, val ordinal: Long, val receivedAt: Long,
    val bpm: Int?, val kind: String, val payload: String, val digest: String,
    val raw: String?, val deleted: Boolean = false,
)

@Entity(tableName = "health_sessions")
data class HealthSession(@PrimaryKey val id: String, val startedAt: Long, val checkpoint: Long, val endedAt: Long? = null, val reason: String? = null)

@Dao
interface HealthDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(row: HealthRow): Long
    @Query("SELECT * FROM health_events WHERE id=:id") suspend fun get(id: String): HealthRow?
    @Query("SELECT * FROM health_events WHERE sessionId=:id AND deleted=0 ORDER BY ordinal DESC LIMIT 1") suspend fun lastEvent(id: String): HealthRow?
    @Query("SELECT * FROM health_events WHERE receivedAt>=:start AND receivedAt<:end AND bpm IS NOT NULL AND deleted=0 ORDER BY receivedAt DESC, id LIMIT :limit") fun samples(start: Long, end: Long, limit: Int): Flow<List<HealthRow>>
    @Query("SELECT COUNT(*) AS count, MIN(bpm) AS minimum, MAX(bpm) AS maximum, AVG(bpm) AS mean FROM health_events WHERE receivedAt>=:start AND receivedAt<:end AND bpm IS NOT NULL AND deleted=0") fun summary(start: Long, end: Long): Flow<HealthDaySummary>
    @Query("SELECT * FROM health_events WHERE receivedAt>=:start AND receivedAt<:end AND kind IN ('gap','interrupted','session_end') AND deleted=0 ORDER BY receivedAt DESC LIMIT 50") fun gaps(start: Long, end: Long): Flow<List<HealthRow>>
    @Query("SELECT * FROM health_events WHERE receivedAt>=:start AND receivedAt<:end AND deleted=0 ORDER BY receivedAt, id LIMIT :limit OFFSET :offset") suspend fun page(start: Long, end: Long, limit: Int, offset: Int): List<HealthRow>
    @Query("UPDATE health_events SET deleted=1, raw=NULL, payload='', bpm=NULL, kind='deleted' WHERE receivedAt>=:start AND receivedAt<:end AND bpm IS NOT NULL AND deleted=0") suspend fun deleteSamples(start: Long, end: Long): Int
    @Query("UPDATE health_events SET raw=NULL WHERE receivedAt<:before") suspend fun expireRaw(before: Long)
    @Query("SELECT COALESCE(SUM(LENGTH(raw)/2),0) FROM health_events") suspend fun rawBytes(): Long
    @Query("UPDATE health_events SET raw=NULL WHERE id IN (SELECT id FROM health_events WHERE raw IS NOT NULL ORDER BY receivedAt, id LIMIT 200)") suspend fun trimOldestRaw()
    @Query("SELECT * FROM health_sessions WHERE id=:id") suspend fun session(id: String): HealthSession?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putSession(session: HealthSession)
    @Query("SELECT * FROM health_sessions WHERE endedAt IS NULL") suspend fun unfinished(): List<HealthSession>
}

@Database(entities = [HealthRow::class, HealthSession::class,HealthRunRow::class,HealthAttemptRow::class,SleepRow::class,SleepDeleted::class,HealthMetricRow::class,HealthMetricDeleted::class,HealthMetricReceiptRow::class,HealthMetricDeletionWindow::class,WorkoutRow::class,WorkoutDetailsRow::class], version = 6, exportSchema = true)
abstract class HealthDatabase : RoomDatabase() {
    abstract fun dao(): HealthDao
    abstract fun collectionDao(): HealthCollectionDao
    abstract fun sleepDao(): SleepDao
    abstract fun metricDao(): HealthMetricDao
    abstract fun workoutDao(): WorkoutDao
}

/** Separate private store; append identity survives raw retention and user deletion. */
class RoomHealthRepository(private val db: HealthDatabase) : HealthRepository, HealthCollectionRepository {
    val serverExport:com.pocketbotwin.core.contracts.HealthExportSource = HealthServerExport(db)
    val sleep = RoomSleepRepository(db)
    val metrics = RoomHealthMetricRepository(db)
    val workouts = RoomWorkoutRepository(db)
    /** Exact IDs from successful owned requests; excludes tombstones and never scans by arrival time. */
    suspend fun workoutReadings(ids:List<String>):List<HealthEvent> = ids.distinct().mapNotNull {id->db.dao().get(id)?.takeIf {!it.deleted}?.let(::decode)}
    private val dao = db.dao()
    private val collection=db.collectionDao()
    private val ready = Mutex()
    private var initialized = false
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    override suspend fun initialize() = ready.withLock {
        if (!initialized) {
            db.withTransaction {
                collection.runs().forEach { row ->
                    val run=json.decodeFromString<HealthRun>(row.payload)
                    if(run.state==HealthRunState.ACTIVE || run.state==HealthRunState.PAUSED)
                        collection.putRun(HealthRunRow(run.id,json.encodeToString(run.copy(state=HealthRunState.INTERRUPTED,reason="Previous process ended; resume manually"))))
                }
                collection.attempts().forEach { row ->
                    val attempt=json.decodeFromString<HealthAttempt>(row.payload)
                    if(!attempt.terminal)collection.update(attemptRow(attempt.copy(outcome=HealthAttemptOutcome.INTERRUPTED,reason="Interrupted; request delivery/result unknown")))
                }
                dao.unfinished().forEach { session ->
                    // End time is the last durable checkpoint, not an invented process-death time.
                    dao.putSession(session.copy(endedAt = session.checkpoint, reason = "Interrupted; exact end unknown"))
                    val previous=dao.lastEvent(session.id)?.let(::decode)
                    val event = HealthEvent("${session.id}/interrupted", session.id, Long.MAX_VALUE,
                        session.checkpoint, 0, previous?.source ?: HeartRateSource.SAMSUNG_NOTIFICATION, "interrupted", "Previous collection interrupted; resume manually. Exact end unknown.",
                        deviceId=previous?.deviceId,bootId=previous?.bootId ?: "unknown")
                    insert(event, updateSession = false)
                }
                dao.expireRaw(System.currentTimeMillis() - 7L * 86400000)
                while (dao.rawBytes() > 20L * 1024 * 1024) dao.trimOldestRaw()
            }
            initialized = true
        }
    }
    private fun decode(row: HealthRow) = json.decodeFromString<HealthEvent>(row.payload).copy(rawHex = row.raw)
    private suspend fun insert(event: HealthEvent, updateSession: Boolean = true): Boolean {
        val encoded = json.encodeToString(event.copy(rawHex = null))
        val digest = MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray()).joinToString("") { "%02x".format(it) }
        val old = dao.get(event.id)
        if (old != null) {
            require(old.digest == digest && (old.raw == null || event.rawHex == null || old.raw == event.rawHex)) { "Event identity conflicts with saved data" }
            return false
        }
        val row = HealthRow(event.id, event.sessionId, event.ordinal, event.receivedAt, event.bpm, event.kind,
            json.encodeToString(event.copy(rawHex = null)), digest, event.rawHex)
        check(dao.insert(row) != -1L) { "Session ordinal already belongs to another event" }
        if (updateSession) {
            val previous = dao.session(event.sessionId)
            val end = event.kind == "session_end" || event.source == HeartRateSource.IMPORTED_OBSERVER
            dao.putSession(HealthSession(event.sessionId, previous?.startedAt ?: event.receivedAt,
                event.receivedAt, if (end) event.receivedAt else previous?.endedAt,
                if (end) event.detail else previous?.reason))
        }
        return true
    }
    override suspend fun append(event: HealthEvent): Boolean {
        initialize()
        return db.withTransaction { insert(event) }
    }
    private fun attemptRow(a:HealthAttempt)=HealthAttemptRow(a.id,a.runId,a.generation,a.slotIndex,a.dueAt,json.encodeToString(a))
    override suspend fun saveRun(run:HealthRun) {initialize();collection.putRun(HealthRunRow(run.id,json.encodeToString(run)))}
    override suspend fun getRun(id:String):HealthRun?=collection.run(id)?.let {json.decodeFromString(it.payload)}
    override suspend fun getAttempt(id:String):HealthAttempt?=collection.attempt(id)?.let {json.decodeFromString(it.payload)}
    override fun observeRuns():Flow<List<HealthRun>> = collection.observeRuns().map { rows -> rows.map {json.decodeFromString<HealthRun>(it.payload)}.sortedByDescending {it.startedAt} }
    override fun observeAttempts(start:Long,end:Long):Flow<List<HealthAttempt>> = collection.observe(start,end).map { rows -> rows.map {json.decodeFromString(it.payload)} }
    override suspend fun claimAttempt(attempt:HealthAttempt):Boolean {
        initialize()
        return db.withTransaction {
            if(attempt.runId!=null) {
                val run=getRun(requireNotNull(attempt.runId)) ?: return@withTransaction false
                if(run.state!=HealthRunState.ACTIVE || run.generation!=attempt.generation)return@withTransaction false
            }
            collection.insert(attemptRow(attempt))!=-1L
        }
    }
    override suspend fun beginAttempt(id:String,session:Long,wall:Long,elapsed:Long):Boolean = db.withTransaction {
        val a=getAttempt(id) ?: return@withTransaction false
        if(a.outcome!=HealthAttemptOutcome.PENDING)return@withTransaction false
        if(a.runId!=null) {
            val run=getRun(requireNotNull(a.runId)) ?: return@withTransaction false
            if(run.state!=HealthRunState.ACTIVE || run.generation!=a.generation)return@withTransaction false
        }
        collection.update(attemptRow(a.copy(outcome=HealthAttemptOutcome.REQUESTING,protocolSession=session,startedAt=wall,startedElapsed=elapsed)))
        true
    }
    override suspend fun finishAttempt(id:String,outcome:HealthAttemptOutcome,wall:Long,reason:String,reading:HealthEvent?):Boolean = db.withTransaction {
        val a=getAttempt(id) ?: return@withTransaction false
        if(a.terminal)return@withTransaction false
        require(outcome!=HealthAttemptOutcome.PENDING && outcome!=HealthAttemptOutcome.REQUESTING)
        if(outcome==HealthAttemptOutcome.SUCCESS) {
            require(reading?.bpm!=null && reading.protocolSession==a.protocolSession && a.outcome==HealthAttemptOutcome.REQUESTING)
            insert(reading)
        } else require(reading==null)
        collection.update(attemptRow(a.copy(outcome=outcome,completedAt=wall,reason=reason.take(1000),readingId=reading?.id)))
        true
    }
    override fun observeDay(startInclusive: Long, endExclusive: Long, limit: Int): Flow<HealthDay> {
        require(endExclusive > startInclusive && limit in 1..10000)
        return combine(dao.samples(startInclusive, endExclusive, limit), dao.summary(startInclusive, endExclusive), dao.gaps(startInclusive, endExclusive)) { samples, summary, gaps ->
            HealthDay(samples.map(::decode), summary, gaps.map(::decode))
        }
    }
    override suspend fun importObserver(bytes: ByteArray): HealthImportResult {
        initialize()
        val parsed = HealthImports.observer(bytes)
        var added = 0
        db.withTransaction { parsed.events.forEach { if (insert(it)) added++ } }
        return HealthImportResult(added, parsed.events.size - added, parsed.rejected, parsed.partialTail)
    }
    override suspend fun importArchive(bytes: ByteArray): HealthImportResult {
        initialize()
        val parsed = HealthImports.archive(bytes)
        var added = 0
        val total=parsed.events.size+parsed.runs.size+parsed.attempts.size
        db.withTransaction {
            parsed.events.forEach {if(insert(it))added++}
            parsed.runs.forEach {run ->
                if(getRun(run.id)==null) {
                    val restored=if(run.state==HealthRunState.ACTIVE || run.state==HealthRunState.PAUSED)run.copy(state=HealthRunState.INTERRUPTED,reason="Imported snapshot; resume manually") else run
                    collection.putRun(HealthRunRow(run.id,json.encodeToString(restored)));added++
                }
            }
            parsed.attempts.forEach {original ->
                if(getAttempt(original.id)==null) {
                    require(original.runId==null || getRun(requireNotNull(original.runId))!=null) {"Attempt references missing run"}
                    var a=if(original.terminal)original else original.copy(outcome=HealthAttemptOutcome.INTERRUPTED,reason="Imported in-flight attempt; delivery unknown")
                    if(a.outcome==HealthAttemptOutcome.SUCCESS) {
                        val reading=a.readingId?.let {dao.get(it)} ?: error("Attempt references missing reading")
                        if(reading.deleted)a=a.copy(outcome=HealthAttemptOutcome.DELETED,readingId=null,reason="Reading deleted")
                        else require(decode(reading).protocolSession==a.protocolSession && reading.bpm!=null) {"Attempt/reading mismatch"}
                    }
                    if(collection.insert(attemptRow(a))!=-1L)added++
                }
            }
        }
        return HealthImportResult(added,total-added,parsed.rejected,parsed.partialTail)
    }

    override suspend fun export(startInclusive: Long, endExclusive: Long, csv: Boolean, zoneId: String, write: (String) -> Unit) {
        initialize()
        require(endExclusive > startInclusive)
        java.time.ZoneId.of(zoneId)
        db.withTransaction {
            val allAttempts=collection.attempts().map {json.decodeFromString<HealthAttempt>(it.payload)}
            val byReading=allAttempts.mapNotNull {a -> a.readingId?.let {it to a}}.toMap()
            val allRuns=collection.runs().map {json.decodeFromString<HealthRun>(it.payload)}.associateBy {it.id}
            val linked=mutableSetOf<String>()
            val exported=mutableSetOf<String>()
            fun envelope(type:String,data:JsonElement)=buildJsonObject {put("type",type);put("data",data)}.toString()+"\n"
            if(csv)write(HealthExports.CSV_V2_HEADER)
            else write(buildJsonObject {put("format","pocket-health-v2");put("zone_id",zoneId);put("start_inclusive",startInclusive);put("end_exclusive",endExclusive)}.toString()+"\n")
            var offset=0
            do {
                val rows=dao.page(startInclusive,endExclusive,500,offset)
                rows.forEach {row ->
                    val event=decode(row);val attempt=byReading[event.id]
                    exported.add(event.id)
                    attempt?.let {linked.add(it.id)}
                    write(if(csv)HealthExports.csvV2(zoneId,event,attempt,allRuns[attempt?.runId]) else envelope("event",json.encodeToJsonElement(event)))
                }
                offset+=rows.size
            } while(rows.size==500)
            val attempts=allAttempts.filter {it.dueAt in startInclusive until endExclusive || it.id in linked}
            // Include a result just outside the range when its due slot is inside it.
            attempts.mapNotNull {it.readingId}.filter {it !in exported}.distinct().forEach {id ->
                dao.get(id)?.takeUnless {it.deleted}?.let {row ->
                    val event=decode(row);val a=byReading[id]
                    write(if(csv)HealthExports.csvV2(zoneId,event,a,allRuns[a?.runId]) else envelope("event",json.encodeToJsonElement(event)))
                }
            }
            val runIds=attempts.mapNotNull {it.runId}.toSet()
            allRuns.values.filter {it.id in runIds || it.startedAt in startInclusive until endExclusive}.forEach {run ->
                write(if(csv)HealthExports.csvV2(zoneId,run=run) else envelope("run",json.encodeToJsonElement(run)))
            }
            attempts.forEach {a ->write(if(csv)HealthExports.csvV2(zoneId,attempt=a,run=allRuns[a.runId]) else envelope("attempt",json.encodeToJsonElement(a)))}
        }
    }
    override suspend fun deleteSamples(startInclusive: Long, endExclusive: Long): Int {
        initialize()
        return db.withTransaction {
            collection.attempts().forEach {row ->
                val a=json.decodeFromString<HealthAttempt>(row.payload)
                val reading=a.readingId?.let {dao.get(it)}
                if(reading!=null && reading.receivedAt in startInclusive until endExclusive)
                    collection.update(attemptRow(a.copy(outcome=HealthAttemptOutcome.DELETED,readingId=null,reason="Reading deleted")))
            }
            dao.deleteSamples(startInclusive,endExclusive)
        }
    }
    override suspend fun trimRaw(now: Long) {
        initialize()
        db.withTransaction {
            dao.expireRaw(now - 7L * 24 * 60 * 60 * 1000)
            while (dao.rawBytes() > 20L * 1024 * 1024) dao.trimOldestRaw()
        }
    }
    companion object {
        fun open(context: Context) = RoomHealthRepository(Room.databaseBuilder(context, HealthDatabase::class.java,
            File(context.noBackupFilesDir, "health.db").absolutePath).addMigrations(HEALTH_MIGRATION_1_2, HEALTH_MIGRATION_2_3, HEALTH_MIGRATION_3_4, HEALTH_MIGRATION_4_5, HEALTH_MIGRATION_5_6).build())
    }
}
