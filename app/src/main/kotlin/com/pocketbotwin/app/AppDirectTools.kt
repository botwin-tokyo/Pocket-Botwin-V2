package com.pocketbotwin.app
import com.pocketbotwin.adapter.directllm.*
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.runtime.phonebroker.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@Serializable data class StagedDirectNote(val id:String,val profile:ConnectionProfile,val conversationId:ConversationId,val note:Note,val expiresAt:Long,val requestId:RequestId?=null)
/** Explicit local preparation only. Models receive an opaque selection ID and receipt, never Note contents. */
class AppDirectTools(private val directory:File,private val notes:NoteRepository,private val foreground:()->Boolean,private val clock:Clock=object:Clock {override fun nowEpochMillis()=System.currentTimeMillis()}) {
    private val mutex=Mutex();private val json=ContractJson.format
    suspend fun stage(profile:ConnectionProfile,conversationId:ConversationId,title:String,body:String):Outcome<String> = withContext(Dispatchers.IO) {mutex.withLock {
        if(profile.mode!=ConnectionMode.DIRECT || RecordValidators.title(title) !is ValidationResult.Valid || body.length>12_000 || body.toByteArray().size>24_000)
            return@withLock Outcome.Unsupported("Choose a direct profile and a valid title/body within 12,000 characters")
        check(directory.isDirectory || directory.mkdirs())
        if(directory.listFiles {file->file.extension=="json"}.orEmpty().size>=50)return@withLock Outcome.Unsupported("Clear old staged tools before preparing another")
        val id=UUID.randomUUID().toString();val note=Note(RecordId("direct-note-$id"),title.trim(),body)
        write(StagedDirectNote(id,profile,conversationId,note,clock.nowEpochMillis()+600_000))
        Outcome.Success(id)
    }}
    suspend fun clearUnsent() = withContext(Dispatchers.IO) {mutex.withLock { rows().filter {it.requestId==null}.forEach {file(it.id).delete()} }}
    fun binding(profile:ConnectionProfile):DirectLocalTools {
        val trust=AtomicReference<PhoneTrustContext?>(null)
        val plans=FileNoteMutationPlanStore(File(directory,"note_plans"))
        val broker=ScopedPhoneBroker({trust.get()},FilePhoneActionLedger(File(directory,"action_receipts")),listOf(NoteMutationExecutor(PhoneOperation.CREATE_RECORD,notes,plans)),clock,foreground)
        val source=DirectToolSelectionSource {turn->withContext(Dispatchers.IO) {mutex.withLock {
            val principal=RemotePrincipal(NodeId("direct-"+java.security.MessageDigest.getInstance("SHA-256").digest(profile.id.value.toByteArray()).joinToString(""){"%02x".format(it)}),"direct",turn.conversationId.value)
            trust.set(PhoneTrustContext(principal,profile.id,profile.endpointIdentity))
            rows().filter {it.profile==profile && it.conversationId==turn.conversationId && it.expiresAt>clock.nowEpochMillis() && (it.requestId==null || it.requestId==turn.requestId)}.take(4).map {staged->
                val plan=NoteMutationPlan(ActionId(staged.id),PhoneOperation.CREATE_RECORD,staged.note.id,after=staged.note)
                check(plans.stage(plan))
                val preview=NoteMutationExecutor.previewFor(plan)
                val proposal=PhoneRequestDigest.bind(ToolProposal(actionId=plan.actionId,requestId=turn.requestId,connectionId=profile.id,principal=principal,operation=PhoneOperation.CREATE_RECORD,
                    scope=ActionScope(listOf(RecordRef(RecordKind.NOTE,staged.note.id)),preview.changes.map {it.field}.toSet(),32_000),purpose="Save the exact locally prepared note; return only receipt status and record identity",destination=profile.endpointIdentity,expiresAtEpochMillis=staged.expiresAt,immutableDigest="pending",expectedRevision=0),preview)
                write(staged.copy(requestId=turn.requestId))
                DirectToolSelection(staged.id,proposal)
            }
        }}}
        return DirectLocalTools(broker,FileDirectToolReceiptStore(File(directory,"provider_receipts")),source)
    }
    private fun file(id:String):File {require(id.matches(Regex("[a-f0-9-]{36}")));return File(directory,"$id.json")}
    private fun rows():List<StagedDirectNote> = directory.listFiles {f->f.extension=="json"}.orEmpty().map {f->require(f.length()<=100_000);json.decodeFromString<StagedDirectNote>(f.readText()).also {require(file(it.id)==f)} }
    private fun write(value:StagedDirectNote) {
        check(directory.isDirectory || directory.mkdirs());val temp=File.createTempFile("stage-",".pending",directory)
        try {FileOutputStream(temp).use {it.write(json.encodeToString(value).toByteArray());it.fd.sync()};Files.move(temp.toPath(),file(value.id).toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)}finally{temp.delete()}
    }
}
