package com.pocketbotwin.runtime.sync

import com.pocketbotwin.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.ZoneId

/** Content-only allowlist. Never serialize connection profiles, credentials, runs or approvals. */
@Serializable data class RecoveryPackage(
    val schemaVersion: Int = 1,
    val createdAtEpochMillis: Long,
    val assistant: AssistantProfile,
    val preferences: Preferences,
    val notes: List<Note> = emptyList(),
    val events: List<CalendarEvent> = emptyList(),
    val lists: List<TaskList> = emptyList(),
    val items: List<ListItem> = emptyList(),
    val contacts: List<Contact> = emptyList(),
    val conversations: List<Conversation> = emptyList(),
    val messages: List<Message> = emptyList(),
    val drafts: List<Draft> = emptyList(),
    val exclusions: List<String> = listOf("credentials", "authentication", "signing_material", "temporary_audio", "raw_diagnostics", "remote_run_authority", "attachment_bytes"),
    val collectionVersions: Map<String, Int> = mapOf("notes" to 1, "calendar" to 1, "lists" to 1, "contacts" to 1, "history" to 1, "settings" to 1),
) {
    fun counts() = linkedMapOf("Notes" to notes.size, "Events" to events.size, "Lists" to lists.size, "Items" to items.size, "Contacts" to contacts.size, "Conversations" to conversations.size, "Messages" to messages.size, "Drafts" to drafts.size)
}
@Serializable data class RecoveryManifest(
    val collectionVersions:Map<String,Int>,
    val collectionCounts:Map<String,Int>,
    val recordIds:Map<String,List<String>>,
    val attachmentHashes:Map<String,String> = emptyMap(),
    val exclusions:List<String>,
    val contentSha256:String,
)
@Serializable data class RecoveryEnvelope(val schemaVersion:Int=2,val format:String="pocketbotwin.recovery",val manifest:RecoveryManifest,val content:RecoveryPackage)
data class ImportPreview(val packageData: RecoveryPackage, val digest: String, val counts: Map<String, Int>, val warnings: List<String>)
object RecoveryCodec {
    internal val json = Json { encodeDefaults = true; ignoreUnknownKeys = false; prettyPrint = false }
    const val MAX_BYTES = 10 * 1024 * 1024
    fun encode(value: RecoveryPackage): ByteArray {
        validate(value)
        return json.encodeToString(RecoveryEnvelope(manifest=manifest(value),content=value)).toByteArray(Charsets.UTF_8).also { require(it.size <= MAX_BYTES) { "Export exceeds 10 MiB; select fewer collections" } }
    }
    fun preview(bytes: ByteArray): ImportPreview {
        require(bytes.isNotEmpty() && bytes.size <= MAX_BYTES) { "Import must be between 1 byte and 10 MiB" }
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        boundedNesting(text)
        val root=json.parseToJsonElement(text).jsonObject
        val value=if(root["schemaVersion"]?.jsonPrimitive?.intOrNull==2) {
            val envelope=json.decodeFromString<RecoveryEnvelope>(text)
            require(envelope.format=="pocketbotwin.recovery" && envelope.manifest==manifest(envelope.content)) { "Recovery manifest/hash does not match content" }
            envelope.content
        } else json.decodeFromString<RecoveryPackage>(text)
        validate(value)
        return ImportPreview(value, digest(bytes), value.counts(), listOf(
            "Connection profiles, keys, accounts, attachments and remote run authority are excluded. Configure and verify endpoints and re-enter keys on a new device.",
            "Restored history is local text only. No old message, draft, tool call or approval is sent or executed.",
            "Stores are updated one record at a time. Progress is durable; a partial import can be resumed after interruption.",
        ))
    }
    private fun manifest(value:RecoveryPackage)=RecoveryManifest(value.collectionVersions,value.counts(),linkedMapOf(
        "notes" to value.notes.map {it.id.value},"calendar" to value.events.map {it.id.value},"lists" to value.lists.map {it.id.value},
        "items" to value.items.map {it.id.value},"contacts" to value.contacts.map {it.id.value},"conversations" to value.conversations.map {it.id.value},
        "messages" to value.messages.map {it.id.value},"drafts" to value.drafts.map {it.conversationId.value},
    ),exclusions=value.exclusions,contentSha256=digest(json.encodeToString(value).toByteArray(Charsets.UTF_8)))
    private fun boundedNesting(text:String) {
        var depth=0;var quoted=false;var escaped=false
        text.forEach {c->if(quoted){if(escaped)escaped=false else if(c=='\\')escaped=true else if(c=='"')quoted=false}
            else when(c){'"'->quoted=true;'[','{'->{depth++;require(depth<=32){"Recovery nesting exceeds limit"}};']','}'->{depth--;require(depth>=0){"Malformed recovery structure"}}}}
        require(depth==0 && !quoted){"Malformed recovery structure"}
    }
    internal fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    fun validate(value: RecoveryPackage) {
        require(value.schemaVersion == 1) { "Unsupported backup schema" }
        require(value.collectionVersions == mapOf("notes" to 1, "calendar" to 1, "lists" to 1, "contacts" to 1, "history" to 1, "settings" to 1)) { "Unsupported collection schema" }
        require(value.exclusions.containsAll(ExportRedactionPolicy.excludedCategories + setOf("remote_run_authority", "attachment_bytes"))) { "Missing exclusion declaration" }
        require(value.createdAtEpochMillis >= 0) { "Invalid creation time" }
        require(AssistantNameValidator.validate(value.assistant.displayName) is ValidationResult.Valid && value.assistant.revision >= 0 && value.assistant.avatarRef == null) { "Invalid assistant profile or unsupported avatar reference" }
        require(value.preferences.dateTime.firstDayOfWeek in 1..7) { "Invalid first day of week" }
        ZoneId.of(value.preferences.dateTime.timeZoneId)
        require(value.counts().values.sum() <= 100_000) { "Too many records" }
        require(value.notes.all { RecordValidators.note(it) is ValidationResult.Valid && it.title.trim().length<=240 }) { "Invalid note" }
        require(value.events.all { RecordValidators.event(it) is ValidationResult.Valid && it.title.trim().length<=240 && it.revision >= 0 && it.notes.length <= ContractLimits.MAX_NOTE_CHARACTERS && it.location.length <= 4096 && (it.reminderMinutesBefore == null || it.reminderMinutesBefore in 0..525600) }) { "Invalid event" }
        require(value.contacts.all { RecordValidators.contact(it) is ValidationResult.Valid && it.displayName.trim().length<=200 && it.phones.size<=20 && it.emails.size<=20 && it.revision >= 0 && it.notes.length <= ContractLimits.MAX_NOTE_CHARACTERS && it.organization.length <= 4096 && it.sourceLinks.size <= 100 }) { "Invalid contact" }
        require(value.lists.all { RecordValidators.title(it.title) is ValidationResult.Valid && it.title.trim().length<=240 && it.revision >= 0 }) { "Invalid list" }
        val listIds = value.lists.map { it.id }.toSet()
        val conversationIds = value.conversations.map { it.id }.toSet()
        require(value.items.all { RecordValidators.listItem(it) is ValidationResult.Valid && it.title.trim().length<=240 && it.revision >= 0 && it.notes.length <= ContractLimits.MAX_NOTE_CHARACTERS && it.listId in listIds }) { "Invalid list item or missing parent" }
        require(value.conversations.all { RecordValidators.title(it.title) is ValidationResult.Valid && it.revision >= 0 && it.connectionId == null }) { "Invalid conversation or unsupported remote connection" }
        require(value.messages.all { it.text.length <= ContractLimits.MAX_MESSAGE_CHARACTERS && it.conversationId in conversationIds && it.requestId == null && it.attachmentIds.isEmpty() && it.cards.isEmpty() && it.alternativeToMessageId == null }) { "Invalid message, missing conversation, or excluded operational metadata" }
        require(value.drafts.all { it.text.length <= ContractLimits.MAX_MESSAGE_CHARACTERS && it.conversationId in conversationIds && it.revision >= 0 && it.attachmentIds.isEmpty() }) { "Invalid draft" }
        fun <T> unique(all: List<T>) = all.distinct().size == all.size
        require(unique(value.notes.map { it.id }) && unique(value.events.map { it.id }) && unique(value.contacts.map { it.id }) && unique(value.lists.map { it.id }) && unique(value.items.map { it.id }) && unique(value.conversations.map { it.id }) && unique(value.messages.map { it.id }) && unique(value.drafts.map { it.conversationId })) { "Duplicate record IDs" }
    }
}
/** Backup revisions identify source history; they are never used as the current local CAS revision. */
object ConflictPolicy {
    enum class Decision { APPLY, DUPLICATE, PRESERVE_BOTH, KEEP_TOMBSTONE }
    fun decide(localRevision: Long?, baseRevision: Long, incomingRevision: Long, tombstoned: Boolean, sameContent: Boolean): Decision = when {
        tombstoned -> Decision.KEEP_TOMBSTONE
        localRevision == null -> Decision.APPLY
        sameContent -> Decision.DUPLICATE
        incomingRevision < baseRevision || localRevision != baseRevision -> Decision.PRESERVE_BOTH
        else -> Decision.APPLY
    }
}
