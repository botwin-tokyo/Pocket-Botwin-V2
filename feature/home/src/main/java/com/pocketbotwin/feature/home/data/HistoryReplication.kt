package com.pocketbotwin.feature.home.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.HomeRepository
import java.security.MessageDigest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

@Entity(tableName="history_archive_journal",indices=[Index(value=["operationId"],unique=true)])
data class HistoryArchiveEntity(@PrimaryKey(autoGenerate=true)val sequence:Long=0,val operationId:String,val recordId:String,val baseRevision:Long,val revision:Long,val payload:String,val deleted:Boolean,val changedAt:Long)
@Dao interface HistoryArchiveDao {
    @Insert suspend fun append(value:HistoryArchiveEntity)
    @Query("SELECT * FROM history_archive_journal WHERE sequence>:after ORDER BY sequence LIMIT :limit")suspend fun changes(after:Long,limit:Int):List<HistoryArchiveEntity>
    @Query("SELECT * FROM history_archive_journal WHERE sequence>:after AND recordId IN (:ids) ORDER BY sequence LIMIT :limit")suspend fun selected(after:Long,limit:Int,ids:Set<String>):List<HistoryArchiveEntity>
    @Query("DELETE FROM history_archive_journal WHERE recordId=:id")suspend fun eraseOldContent(id:String)
}
/** Display snapshots only: no drafts, run state, tools, approvals, attachments or system instructions. */
object HistoryArchiveCodec {
    fun snapshot(conversation:Conversation,messages:List<Message>):JsonObject {
        val value=buildJsonObject {
            put("id",conversation.id.value);put("title",conversation.title);put("revision",conversation.revision)
            put("createdAtEpochMillis",conversation.createdAtEpochMillis);put("updatedAtEpochMillis",conversation.updatedAtEpochMillis)
            putJsonArray("messages") {messages.filter {it.role!=MessageRole.SYSTEM}.forEach {m->add(buildJsonObject {put("id",m.id.value);put("role",m.role.name);put("text",m.text);put("createdAtEpochMillis",m.createdAtEpochMillis)})}}
        }
        // Local writes remain usable even when a history exceeds optional replication's bound.
        return if(messages.size<=500 && value.toString().toByteArray().size<=262_144)value else buildJsonObject {put("id",conversation.id.value);put("unsupportedReason","HISTORY_TOO_LARGE")}
    }
    fun validate(value:JsonObject,id:RecordId) {
        require(value.keys.all {it in setOf("id","title","revision","createdAtEpochMillis","updatedAtEpochMillis","messages","origin")} && value["id"]==JsonPrimitive(id.value))
        require(value.toString().toByteArray().size<=262_144 && value["title"]?.jsonPrimitive?.content?.let {RecordValidators.title(it) is ValidationResult.Valid}==true)
        val messages=value["messages"]!!.jsonArray;require(messages.size<=500)
        val ids=mutableSetOf<String>()
        messages.forEach {raw->val m=raw.jsonObject;require(m.keys.all {it in setOf("id","role","text","createdAtEpochMillis")})
            require(ids.add(MessageId(m.getValue("id").jsonPrimitive.content).value));require(m.getValue("role").jsonPrimitive.content in setOf("USER","ASSISTANT"))
            require(m.getValue("text").jsonPrimitive.isString && m.getValue("text").jsonPrimitive.content.length<=ContractLimits.MAX_MESSAGE_CHARACTERS)
            require(m["createdAtEpochMillis"]?.jsonPrimitive?.longOrNull?.let {it>=0} ?: true)
        }
        value["origin"]?.let {o->require(o is JsonObject && o.keys==setOf("connectionId","nodeId","remoteProfile","remoteSessionId"));o.values.forEach {RecordId(it.jsonPrimitive.content)}}
    }
}
object HistoryArchiveSchema {
    val create="CREATE TABLE IF NOT EXISTS `history_archive_journal` (`sequence` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `operationId` TEXT NOT NULL, `recordId` TEXT NOT NULL, `baseRevision` INTEGER NOT NULL, `revision` INTEGER NOT NULL, `payload` TEXT NOT NULL, `deleted` INTEGER NOT NULL, `changedAt` INTEGER NOT NULL)"
    val index="CREATE UNIQUE INDEX IF NOT EXISTS `index_history_archive_journal_operationId` ON `history_archive_journal` (`operationId`)"
    val migration=object:Migration(2,3){override fun migrate(db:SupportSQLiteDatabase){
        db.execSQL(create);db.execSQL(index)
        val json=ContractJson.format
        db.query("SELECT payload FROM conversations").use {rows->while(rows.moveToNext()){
            val c=json.decodeFromString<Conversation>(rows.getString(0));val messages=mutableListOf<Message>()
            db.query("SELECT payload FROM messages WHERE conversationId=? ORDER BY createdAt,id",arrayOf(c.id.value)).use {m->while(m.moveToNext())messages+=json.decodeFromString<Message>(m.getString(0))}
            db.execSQL("INSERT INTO history_archive_journal(operationId,recordId,baseRevision,revision,payload,deleted,changedAt) VALUES(?,?,?,?,?,0,?)",arrayOf<Any>(java.util.UUID.randomUUID().toString(),c.id.value,(c.revision-1).coerceAtLeast(0),c.revision,HistoryArchiveCodec.snapshot(c,messages).toString(),c.updatedAtEpochMillis))
        }}
    }}
}
internal class HomeReplicationStore(private val repository:HomeRepository):ReplicatedFeatureStore {
    private val db get()=repository.database;private val journal get()=db.journal();private val json=ContractJson.format
    override val collection=SyncCollection.HISTORY
    override suspend fun journal(after:Long,limit:Int):List<LocalJournalMutation>{require(after>=-1 && limit in 1..100);return db.archives().changes(after,limit).map(::project)}
    override suspend fun journalSelected(after:Long,limit:Int,recordIds:Set<String>):List<LocalJournalMutation>{require(after>=-1 && limit in 1..100 && recordIds.size<=500);return if(recordIds.isEmpty())emptyList() else db.archives().selected(after,limit,recordIds).map(::project)}
    private fun project(row:HistoryArchiveEntity):LocalJournalMutation {
        val ref=RecordRef(RecordKind.CONVERSATION,RecordId(row.recordId));val payload=if(row.deleted)null else json.parseToJsonElement(row.payload).jsonObject.also {HistoryArchiveCodec.validate(it,ref.id)}
        return LocalJournalMutation(row.sequence,ActionId(row.operationId),ref,row.baseRevision,row.revision,payload,row.deleted,row.changedAt)
    }
    private fun key(m:Mutation)="incoming:"+hash("${m.destinationId}:${m.deviceId}:${m.operationId}")
    private fun stateKey(destination:ConnectionId,record:RecordRef)="state:"+hash("$destination:$record")
    private fun hash(v:String)=MessageDigest.getInstance("SHA-256").digest(v.toByteArray()).joinToString(""){"%02x".format(it)}
    private suspend fun lineage(m:Mutation)=journal.metadata(stateKey(m.destinationId,m.record))?.let {json.decodeFromString<ReplicaLineage>(it.payload)}
    private suspend fun line(m:Mutation,remote:Long,local:Long){journal.metadata(HomeConflictEntity(stateKey(m.destinationId,m.record),json.encodeToString(ReplicaLineage(m.record,remote,local))))}
    override suspend fun acknowledgeLocal(mutation:Mutation,remoteRevision:Long)=db.withTransaction {
        validate(mutation);require(remoteRevision>0)
        val old=lineage(mutation);val local=mutation.baseRevision+1
        if(old==null || remoteRevision>old.remoteRevision){require(old==null || local>=old.localRevision);line(mutation,remoteRevision,local)}
    }
    override suspend fun conflicts():List<SyncConflict> = journal.conflicts().map {json.decodeFromString(it.payload)}
    private fun validate(m:Mutation){require(m.isValid() && m.collection==collection && m.record.kind==RecordKind.CONVERSATION && m.baseRevision<Long.MAX_VALUE);m.payload?.let {HistoryArchiveCodec.validate(it,m.record.id)}}
    override suspend fun applyRemote(mutation:Mutation):ReplicaApplyResult {
        validate(mutation)
        return db.withTransaction {
            val receipt=key(mutation);val digest=hash(json.encodeToString(mutation.copy(changedFields=mutation.changedFields.toSortedSet())))
            journal.receipt(receipt)?.let {old->require(old.digest==digest);if(old.disposition=="CONFLICT_PRESERVED")return@withTransaction ReplicaApplyResult(old.disposition,json.decodeFromString(journal.metadata("conflict:$receipt")!!.payload));return@withTransaction ReplicaApplyResult("ALREADY_APPLIED",localRevision=old.disposition.substringAfter(':').toLong())}
            val id=ConversationId(mutation.record.id.value);val current=repository.getConversation(id);val recovery=repository.recoveryConversationState(id);val state=lineage(mutation)
            val existingRevision=if(recovery.second)(recovery.first ?: 0)+1 else current?.revision
            val isConflict=repository.activeRun()?.conversationId==id || current?.readOnly==false || recovery.second ||
                (current==null && mutation.tombstone!=null) || (current==null && mutation.baseRevision!=0L) ||
                (current!=null && (state==null || current.revision!=state.localRevision || mutation.baseRevision!=state.remoteRevision)) || journal.metadata(stateKey(mutation.destinationId,mutation.record)+":blocked")!=null
            if(isConflict){
                val conflict=SyncConflict(mutation.operationId,mutation.record,mutation.baseRevision,existingRevision ?: 0,mutation.baseRevision+1,current?.let {HistoryArchiveCodec.snapshot(it,repository.dao.messages(id.value).map {row->json.decodeFromString<Message>(row.payload)})},mutation.payload,setOf("history_authority"))
                journal.conflict(HomeConflictEntity("conflict:$receipt",json.encodeToString(conflict)));journal.metadata(HomeConflictEntity(stateKey(mutation.destinationId,mutation.record)+":blocked","{}"));journal.receipt(HomeInboxEntity(receipt,digest,"CONFLICT_PRESERVED"));return@withTransaction ReplicaApplyResult("CONFLICT_PRESERVED",conflict)
            }
            journal.suppress(true)
            try {
                val revision=if(mutation.tombstone!=null){check(repository.deleteLocal(id) is WriteResult.Saved);(current?.revision ?: 0)+1}else{
                    val p=mutation.payload!!;val value=(current ?: Conversation(id,p.getValue("title").jsonPrimitive.content,readOnly=true)).copy(title=p.getValue("title").jsonPrimitive.content,readOnly=true)
                    val saved=repository.saveConversation(value,current?.revision ?: 0) as? WriteResult.Saved ?: error("History save failed")
                    repository.dao.deleteMessages(id.value)
                    p.getValue("messages").jsonArray.forEachIndexed {index,raw->val m=raw.jsonObject
                        val message=Message(MessageId("archive-"+hash("${mutation.destinationId}:$id:${m.getValue("id").jsonPrimitive.content}")),id,MessageRole.valueOf(m.getValue("role").jsonPrimitive.content),m.getValue("text").jsonPrimitive.content,m["createdAtEpochMillis"]?.jsonPrimitive?.longOrNull ?: index.toLong())
                        repository.put(message)
                    };saved.value.revision
                }
                line(mutation,mutation.baseRevision+1,revision);journal.receipt(HomeInboxEntity(receipt,digest,"APPLIED:$revision"));ReplicaApplyResult("APPLIED",localRevision=revision)
            } finally {journal.suppress(false)}
        }
    }
}
