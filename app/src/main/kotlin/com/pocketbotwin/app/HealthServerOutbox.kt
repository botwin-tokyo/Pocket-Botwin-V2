package com.pocketbotwin.app

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.*
import android.security.keystore.*
import com.pocketbotwin.adapter.healthserver.*
import com.pocketbotwin.core.contracts.HealthExportRecord
import kotlinx.serialization.json.*
import java.io.File
import java.security.KeyStore
import java.time.Instant
import java.util.UUID
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

class HealthQueueCipher(private val alias:String="pocket.health.server.outbox.v1") {
    @Volatile private var cached:javax.crypto.SecretKey?=null
    @Synchronized private fun key(create:Boolean):javax.crypto.SecretKey {
        cached?.let {return it}
        val store=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
        (store.getKey(alias,null) as? javax.crypto.SecretKey)?.let {cached=it;return it}
        check(create){"Health upload encryption key unavailable"}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey().also {cached=it}
    }
    fun seal(bytes:ByteArray,aad:String):ByteArray {
        val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key(true));c.updateAAD(aad.toByteArray())
        return c.iv+c.doFinal(bytes)
    }
    fun open(bytes:ByteArray,aad:String):ByteArray {
        require(bytes.size>=28)
        val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,bytes.copyOfRange(0,12)));c.updateAAD(aad.toByteArray())
        return c.doFinal(bytes,12,bytes.size-12)
    }
}
data class HealthQueueBatch(val id:String,val bytes:ByteArray,val state:String,val attempts:Int,val nextAt:Long)
data class HealthQueueSummary(val pending:Int,val accepted:Int,val quarantined:Int,val rejected:Int,val reasons:Map<String,Int>)

/** Separate durable DB; native health history is never cleared after upload. */
class HealthServerOutbox(context:Context,name:String="health-server-outbox.db",private val cipher:HealthQueueCipher=HealthQueueCipher()):
    SQLiteOpenHelper(context.applicationContext,File(context.noBackupFilesDir,name).absolutePath,null,4) {
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE settings(k TEXT PRIMARY KEY,v TEXT NOT NULL)")
        db.execSQL("CREATE TABLE records(id TEXT PRIMARY KEY,source TEXT NOT NULL,hash TEXT NOT NULL,revision INTEGER NOT NULL,deleted INTEGER NOT NULL,dirty INTEGER NOT NULL,kind TEXT NOT NULL DEFAULT 'scalar_observation',payload BLOB NOT NULL)")
        db.execSQL("CREATE INDEX records_source ON records(source)")
        db.execSQL("CREATE TABLE batches(id TEXT PRIMARY KEY,body BLOB NOT NULL,state TEXT NOT NULL,attempts INTEGER NOT NULL DEFAULT 0,next_at INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE items(batch TEXT NOT NULL,ordinal INTEGER NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,outcome TEXT NOT NULL DEFAULT 'pending',reason TEXT,PRIMARY KEY(batch,ordinal))")
        db.execSQL("CREATE TABLE exclusions(source TEXT PRIMARY KEY,reasons BLOB NOT NULL,hash TEXT)")
        db.execSQL("CREATE TABLE commands(id TEXT PRIMARY KEY,state TEXT NOT NULL)")
        createReceiptLedger(db)
    }
    override fun onOpen(db:SQLiteDatabase) {
        super.onOpen(db)
        db.execSQL("CREATE INDEX IF NOT EXISTS items_record_revision ON items(id,revision)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        require(oldVersion in 1..3 && newVersion==4)
        if(oldVersion<2) db.execSQL("ALTER TABLE exclusions ADD COLUMN hash TEXT")
        if(oldVersion<3) db.execSQL("ALTER TABLE records ADD COLUMN kind TEXT NOT NULL DEFAULT 'scalar_observation'")
        createReceiptLedger(db)
        db.execSQL("""
            INSERT OR REPLACE INTO record_receipts(id,revision,outcome)
            SELECT i.id,i.revision,i.outcome FROM items i JOIN batches b ON b.id=i.batch
            WHERE i.outcome NOT IN ('pending','retryable')
            ORDER BY i.revision, i.outcome IN ('accepted','duplicate'), b.created_at, i.rowid
        """.trimIndent())
    }

    private fun createReceiptLedger(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE record_receipts(id TEXT PRIMARY KEY,revision INTEGER NOT NULL,outcome TEXT NOT NULL)")
        db.execSQL("""
            CREATE TRIGGER remember_record_receipt AFTER UPDATE OF outcome ON items
            WHEN NEW.outcome NOT IN ('pending','retryable')
            BEGIN
                INSERT OR REPLACE INTO record_receipts(id,revision,outcome)
                SELECT NEW.id,NEW.revision,NEW.outcome WHERE NOT EXISTS (
                    SELECT 1 FROM record_receipts WHERE id=NEW.id AND
                        (revision > NEW.revision OR (revision = NEW.revision AND
                            outcome IN ('accepted','duplicate') AND NEW.outcome NOT IN ('accepted','duplicate')))
                );
            END
        """.trimIndent())
    }
    /** Delete all queued bytes/receipts, retaining only identity/revision hashes to avoid server conflicts. */
    fun discardUploads()=transaction {db ->
        listOf("items","batches","commands","exclusions").forEach {db.delete(it,null,null)}
        db.execSQL("UPDATE records SET dirty=0,payload=X''")
        listOf("historyAuthorized","syncDay","collectionPending","sourceErrors","serverRetryAt","lastError").forEach {db.delete("settings","k=?",arrayOf(it))}
        setting("message","Upload queue deleted. Sync sends yesterday only.")
    }
    fun setting(key:String):String?=readableDatabase.rawQuery("SELECT v FROM settings WHERE k=?",arrayOf(key)).use {if(it.moveToFirst())it.getString(0) else null}
    fun setting(key:String,value:String) {writableDatabase.insertOrThrowOrReplace("settings",ContentValues().apply {put("k",key);put("v",value)})}
    private fun SQLiteDatabase.insertOrThrowOrReplace(table:String,value:ContentValues) {check(insertWithOnConflict(table,null,value,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)}
    private fun <T> transaction(block:(SQLiteDatabase)->T):T {val db=writableDatabase;db.beginTransaction();try {val result=block(db);db.setTransactionSuccessful();return result}finally {db.endTransaction()}}
    fun bind(c:HealthServerConnection) {
        val identity=HealthExportMapping.hash(c.origin+"\n"+c.namespace+"\n"+c.deviceId)
        transaction {val old=setting("binding");require(old==null || old==identity){"Health queue connection mismatch"};setting("binding",identity)}
    }
    fun stage(row:HealthExportRecord,mapping:HealthMapping)=transaction {db ->
        val source=HealthExportMapping.sourceKey(row)
        if(mapping.deletedSource) {
            val ids=db.rawQuery("SELECT id,kind FROM records WHERE source=? AND deleted=0",arrayOf(source)).use {c->buildList {while(c.moveToNext())add(c.getString(0) to c.getString(1))}}
            ids.forEach {save(db,source,HealthMappedItem(it.first,JsonObject(emptyMap()),kind=it.second,deleted=true))}
        } else mapping.items.forEach {save(db,source,it)}
        if(mapping.reasons.isEmpty())db.delete("exclusions","source=?",arrayOf(source))
        else {
            val reasons=buildJsonObject {mapping.reasons.forEach {(k,v)->put(k,v)}}
            val hash=HealthExportMapping.hash(HealthCanonical.encode(reasons))
            val old=db.rawQuery("SELECT hash FROM exclusions WHERE source=?",arrayOf(source)).use {if(it.moveToFirst())it.getString(0) else null}
            if(old!=hash)db.insertOrThrowOrReplace("exclusions",ContentValues().apply {put("source",source);put("hash",hash);put("reasons",cipher.seal(reasons.toString().toByteArray(),source))})
        }
    }
    fun stagePage(rows:List<Pair<HealthExportRecord,HealthMapping>>) {transaction {rows.forEach {(row,mapping)->stage(row,mapping)}}}
    private fun save(db:SQLiteDatabase,source:String,item:HealthMappedItem) {
        val payload=HealthCanonical.encode(item.payload)
        val digest=HealthExportMapping.hash("${item.deleted}:$payload")
        var payloadMissing=false
        val previous=db.rawQuery("SELECT hash,revision,deleted,LENGTH(payload) FROM records WHERE id=?",arrayOf(item.identity)).use {
            if(it.moveToFirst()){payloadMissing=it.getInt(3)==0;Triple(it.getString(0),it.getLong(1),it.getInt(2))} else null
        }
        if(previous?.first==digest) {
            if(payloadMissing)db.update("records",ContentValues().apply {
                put("payload",cipher.seal(payload.toByteArray(),"${item.identity}:${previous.second}"));put("dirty",1)
            },"id=? AND LENGTH(payload)=0",arrayOf(item.identity))
            return
        }
        // Server tombstones permanently block this identity; do not resurrect on local restore.
        if(previous?.third==1 && !item.deleted)return
        val revision=(previous?.second?:0)+1;require(revision<=9007199254740991L)
        db.insertOrThrowOrReplace("records",ContentValues().apply {
            put("id",item.identity);put("kind",item.kind);put("source",source);put("hash",digest);put("revision",revision);put("deleted",if(item.deleted)1 else 0);put("dirty",1)
            put("payload",cipher.seal(payload.toByteArray(),"${item.identity}:$revision"))
        })
    }
    /** Detach large native evidence before immutable batch allocation. Server deduplicates exact asset retries. */
    suspend fun prepareAssets(upload:suspend (String,String,ByteArray)->String) {
        val candidates=readableDatabase.rawQuery("SELECT id,source,revision,kind FROM records WHERE dirty=1 AND LENGTH(payload)>524288 ORDER BY id",null).use {c->buildList {
            while(c.moveToNext())add(arrayOf<Any>(c.getString(0),c.getString(1),c.getLong(2),c.getString(3)))
        }}
        var processed=0
        for(row in candidates) {
            if(processed>=8)break
            val id=row[0] as String;val revision=row[2] as Long;val kind=row[3] as String
            val payload=Json.parseToJsonElement(cipher.open(readableDatabase.rawQuery("SELECT payload FROM records WHERE id=? AND revision=?",arrayOf(id,revision.toString())).use {it.moveToFirst();it.getBlob(0)},"$id:$revision").decodeToString()).jsonObject
            val native=payload["native_record"]?:continue
            processed++
            val bytes=HealthCanonical.encode(native).toByteArray()
            val assets=mutableListOf<String>()
            try {
                var offset=0
                while(offset<bytes.size) {
                    val end=minOf(bytes.size,offset+20*1024*1024)
                    val part=bytes.copyOfRange(offset,end)
                    try {assets+=upload(id,kind,part)}finally {part.fill(0)}
                    offset=end
                }
                val prepared=JsonObject((payload-"native_record")+buildJsonObject {
                    put("asset_ids",JsonArray(assets.map(::JsonPrimitive)))
                    put("native_record_assets",buildJsonObject {
                        put("encoding","concatenated-utf8-json-v1");put("ids",JsonArray(assets.map(::JsonPrimitive)))
                        put("bytes",bytes.size);put("sha256",HealthExportMapping.hash(bytes.decodeToString()))
                    })
                })
                // Preserve logical content hash/revision. No allocated batch can be edited here.
                writableDatabase.update("records",ContentValues().apply {put("payload",cipher.seal(HealthCanonical.encode(prepared).toByteArray(),"$id:$revision"))},"id=? AND revision=? AND dirty=1",arrayOf(id,revision.toString()))
            } finally {bytes.fill(0)}
        }
    }
    fun hasDirty():Boolean=readableDatabase.rawQuery("SELECT 1 FROM records WHERE dirty=1 LIMIT 1",null).use {it.moveToFirst()}
    /** Allocation and dirty acknowledgments are one transaction; bytes never change after this. */
    fun createBatch(namespace:String,now:Long=System.currentTimeMillis()):Boolean=transaction {db ->
        val id=UUID.randomUUID().toString();val generated=Instant.ofEpochMilli(now).toString()
        val items=mutableListOf<JsonObject>();val identities=mutableListOf<Pair<String,Long>>()
        db.rawQuery("SELECT id,revision,deleted,payload,kind FROM records WHERE dirty=1 ORDER BY CASE WHEN kind!='scalar_observation' THEN 0 WHEN source LIKE 'body:%' THEN 1 ELSE 2 END,id LIMIT 1000",null).use {c ->
            var size=512
            while(c.moveToNext()) {
                val record=c.getString(0);val revision=c.getLong(1)
                val payload=Json.parseToJsonElement(cipher.open(c.getBlob(3),"$record:$revision").decodeToString()).jsonObject
                val item=HealthCanonical.item(record,revision,payload,c.getInt(2)==1,c.getString(4))
                val bytes=HealthCanonical.encode(item).toByteArray().size+1
                if(bytes>4*1024*1024)continue
                if(size+bytes>4*1024*1024)break
                items+=item;identities+=record to revision;size+=bytes
            }
        }
        if(items.isEmpty())return@transaction false
        val bytes=HealthCanonical.batch(id,namespace,generated,items)
        db.insertOrThrow("batches",null,ContentValues().apply {put("id",id);put("body",cipher.seal(bytes,id));put("state","queued");put("created_at",now)})
        identities.forEachIndexed {ordinal,(record,revision)->
            db.insertOrThrow("items",null,ContentValues().apply {put("batch",id);put("ordinal",ordinal);put("id",record);put("revision",revision)})
            db.execSQL("UPDATE records SET dirty=0 WHERE id=? AND revision=?",arrayOf<Any>(record,revision))
        }
        true
    }
    fun next(now:Long):HealthQueueBatch?=readableDatabase.rawQuery("SELECT id,body,state,attempts,next_at FROM batches WHERE state IN ('queued','received','retryable') AND next_at<=? ORDER BY created_at,id LIMIT 1",arrayOf(now.toString())).use {c->
        if(!c.moveToFirst())null else HealthQueueBatch(c.getString(0),cipher.open(c.getBlob(1),c.getString(0)),c.getString(2),c.getInt(3),c.getLong(4))
    }
    fun update(id:String,state:String,nextAt:Long=0,increment:Boolean=false) {
        writableDatabase.execSQL("UPDATE batches SET state=?,next_at=?,attempts=attempts+? WHERE id=?",arrayOf<Any>(state,nextAt,if(increment)1 else 0,id))
    }
    fun receipt(receipt:ServerReceipt,now:Long)=transaction {db ->
        val count=db.rawQuery("SELECT COUNT(*) FROM items WHERE batch=?",arrayOf(receipt.batch_id)).use {it.moveToFirst();it.getInt(0)}
        require(receipt.state in setOf("received","retryable","processed"))
        require(receipt.items.map {it.ordinal}.distinct().size==receipt.items.size)
        val known=setOf("accepted","duplicate","superseded","conflict","blocked_deleted","quarantined","rejected","retryable")
        require(receipt.items.all {it.ordinal in 0 until count})
        if(receipt.state=="processed")require(receipt.items.all {it.outcome in known})
        if(receipt.state=="processed")require(receipt.items.size==count)
        for(item in receipt.items.filter {it.outcome in known})db.execSQL("UPDATE items SET outcome=?,reason=? WHERE batch=? AND ordinal=?",arrayOf<Any?>(item.outcome,item.reason?.take(160),receipt.batch_id,item.ordinal))
        // Partial outcomes can arrive while the server is still processing the batch.
        val retry=receipt.state!="processed" || receipt.items.any {it.outcome=="retryable"}
        update(receipt.batch_id,if(retry)"received" else "processed",if(retry)now+30_000 else 0)
        if(receipt.items.any {it.outcome=="accepted"})setting("lastAccepted",now.toString())
        if(!retry)setting("lastReceipt",now.toString())
    }
    fun summary():HealthQueueSummary {
        fun count(query:String)=readableDatabase.rawQuery(query,null).use {it.moveToFirst();it.getInt(0)}
        val reasons=linkedMapOf<String,Int>()
        readableDatabase.rawQuery("SELECT e.source,e.reasons,g.n,e.hash FROM exclusions e JOIN (SELECT MIN(source) AS representative,COUNT(*) AS n FROM exclusions GROUP BY COALESCE(hash,'legacy')) g ON e.source=g.representative",null).use {c->while(c.moveToNext()) {
            if(c.isNull(3)){reasons["Saved exclusions awaiting rescan"]=c.getInt(2);continue}
            val obj=Json.parseToJsonElement(cipher.open(c.getBlob(1),c.getString(0)).decodeToString()).jsonObject
            obj.forEach {(k,v)->reasons[k]=(reasons[k]?:0)+v.jsonPrimitive.int*c.getInt(2)}
        }}
        readableDatabase.rawQuery("SELECT reason,COUNT(*) FROM items WHERE outcome IN ('quarantined','rejected','conflict','blocked_deleted') GROUP BY reason",null).use {c->while(c.moveToNext()) {val r=c.getString(0)?:"Server did not supply a reason";reasons[r]=(reasons[r]?:0)+c.getInt(1)}}
        return HealthQueueSummary(count("SELECT COUNT(*) FROM batches WHERE state IN ('queued','received','retryable')"),
            count("SELECT COUNT(*) FROM items WHERE outcome IN ('accepted','duplicate')"),count("SELECT COUNT(*) FROM items WHERE outcome='quarantined'"),
            count("SELECT COUNT(*) FROM items WHERE outcome IN ('rejected','conflict','blocked_deleted')")+count("SELECT COUNT(*) FROM batches WHERE state='failed'"),reasons)
    }
    fun resendQuarantined()=transaction {db ->
        db.execSQL("UPDATE records SET dirty=1 WHERE id IN (SELECT i.id FROM items i JOIN records r ON r.id=i.id AND r.revision=i.revision JOIN batches b ON b.id=i.batch WHERE (i.outcome='quarantined' AND b.state='processed') OR b.state='failed') AND NOT EXISTS (SELECT 1 FROM items a WHERE a.id=records.id AND a.revision=records.revision AND a.outcome IN ('accepted','duplicate')) AND NOT EXISTS (SELECT 1 FROM items p JOIN batches b ON b.id=p.batch WHERE p.id=records.id AND p.revision=records.revision AND b.state IN ('queued','received','retryable'))")
    }
    /** Latest revision only: historical quarantine/retry receipts must not obscure present coverage. */
    fun coverage():Map<String,Int> = readableDatabase.rawQuery("""
        SELECT category,outcome,COUNT(*) FROM (
          SELECT substr(r.source,1,instr(r.source,':')-1) AS category,
          CASE WHEN r.dirty=1 THEN 'queued'
               WHEN receipt.outcome IN ('accepted','duplicate') THEN receipt.outcome
               WHEN EXISTS (SELECT 1 FROM items i JOIN batches b ON b.id=i.batch
                   WHERE i.id=r.id AND i.revision=r.revision AND b.state IN ('queued','received','retryable')) THEN 'queued'
               WHEN receipt.outcome IS NOT NULL THEN receipt.outcome
               WHEN EXISTS (SELECT 1 FROM items i JOIN batches b ON b.id=i.batch
                   WHERE i.id=r.id AND i.revision=r.revision AND b.state='failed') THEN 'failed'
               ELSE 'receipt unavailable' END AS outcome
          FROM records r LEFT JOIN record_receipts receipt ON receipt.id=r.id AND receipt.revision=r.revision
        ) GROUP BY category,outcome
    """.trimIndent(),null).use {c->buildMap {while(c.moveToNext())put(c.getString(0)+": "+c.getString(1),c.getInt(2))}}
    fun command(id:String):String?=readableDatabase.rawQuery("SELECT state FROM commands WHERE id=?",arrayOf(id)).use {if(it.moveToFirst())it.getString(0) else null}
    fun command(id:String,state:String){writableDatabase.insertOrThrowOrReplace("commands",ContentValues().apply {put("id",id);put("state",state)})}
}
