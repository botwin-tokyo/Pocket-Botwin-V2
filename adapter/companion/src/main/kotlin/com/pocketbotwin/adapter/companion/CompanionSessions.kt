package com.pocketbotwin.adapter.companion

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpTransport
import kotlinx.serialization.json.*
import java.util.UUID

data class CompanionSession(val id: String, val title: String, val source: String, val updated: Long) {
    val readOnly: Boolean get() = id == "agent-scheduled"
}
data class CompanionSessionPage(val items: List<CompanionSession>, val hasMore: Boolean, val nextOffset: Int)
data class CompanionMessage(val id: String, val role: MessageRole, val text: String, val timestamp: Long?, val imageIds: List<String> = emptyList())
data class CompanionHistory(val sessionId: String, val items: List<CompanionMessage>, val hasMore: Boolean, val nextOffset: Int, val runs: List<JsonObject>)

/** Companion is the catalog authority; local identities only locate its cached projection. */
class CompanionSessions(private val profile: ConnectionProfile, transport: HttpTransport, secrets: SecretStore) {
    private val wire = CompanionWire(profile, transport, secrets)
    private val node = NodeId("companion_" + sha256(profile.endpointIdentity.toString()).take(40))
    fun mapping(local: ConversationId, remote: String) = SessionMapping(local, profile.id, node, "owner", safeId(remote))
    fun belongs(value: SessionMapping) = value.connectionId == profile.id && value.nodeId == node && value.remoteProfile == "owner"
    suspend fun ensure(local: ConversationId, existing: SessionMapping?, title: String = "Mobile conversation"): Outcome<SessionMapping> {
        require(title.isNotBlank() && title.length <= 150)
        if (existing != null) {
            if (!belongs(existing) || existing.localConversationId != local) return companionFailure("session", "PROFILE_MISMATCH", "Restore this conversation's original companion connection")
            if (existing.remoteSessionId == "agent-scheduled") return Outcome.Unsupported("Scheduled deliveries are read-only")
            // Reading resolves compaction before sending. Home checkpoints that successor explicitly.
            val page = history(existing.remoteSessionId, 0, 1)
            if (page !is Outcome.Success) return page.castFailure()
            if (page.value.sessionId != existing.remoteSessionId) return Outcome.Unsupported("This conversation continued in a new thread. Refresh shared history before sending; your draft is retained.")
            if (page.value.runs.any { it["state"]?.jsonPrimitive?.content in setOf("accepted", "submitting", "queued", "running", "waiting_for_approval", "stopping", "unknown") })
                return Outcome.Unsupported("A companion task is still active or uncertain in this thread. Refresh its history and resolve that task before sending another message.")
            return Outcome.Success(existing)
        }
        // Deterministic UUID from the durable local identity survives a lost creation response.
        val uuid = UUID.nameUUIDFromBytes((profile.id.value + "\n" + local.value).toByteArray()).toString()
        val response = wire.request("session", "/api/sessions", "POST", buildJsonObject { put("id", uuid); put("title", title) })
        if (response !is Outcome.Success) return response.castFailure()
        if (response.value.status !in setOf(200, 201)) return httpFailure("session", response.value.status)
        return decode("session") { mapping(local, response.value.json().string("id")) }
    }
    suspend fun list(offset: Int = 0, limit: Int = 100): Outcome<CompanionSessionPage> {
        require(offset in 0..1_000_000 && limit in 1..100)
        val result = wire.request("sessions", "/api/sessions", queryParameters = mapOf("offset" to "$offset", "limit" to "$limit"))
        if (result !is Outcome.Success) return result.castFailure()
        if (result.value.status != 200) return httpFailure("sessions", result.value.status)
        return decode("sessions") {
            val root = result.value.json(); require(root["offset"]!!.jsonPrimitive.int == offset)
            val items = root["items"]!!.jsonArray; require(items.size <= limit)
            val rows = items.map { it.jsonObject.let { row -> CompanionSession(safeId(row.string("id")), row.optionalString("title")?.take(500)?.ifBlank { null } ?: "Untitled conversation", row.optionalString("source").orEmpty(), epoch(row["updated"]) ?: 0) } }
            require(rows.map { it.id }.distinct().size == rows.size)
            val more = root["has_more"]!!.jsonPrimitive.boolean; require(!more || items.isNotEmpty())
            CompanionSessionPage(rows, more, offset + items.size)
        }
    }
    suspend fun history(remote: String, offset: Int = 0, limit: Int = 100): Outcome<CompanionHistory> {
        require(offset in 0..1_000_000 && limit in 1..500)
        val result = wire.request("history", "/api/sessions/${safeId(remote)}/messages", maxBytes = 4_000_000, queryParameters = mapOf("offset" to "$offset", "limit" to "$limit"))
        if (result !is Outcome.Success) return result.castFailure()
        if (result.value.status != 200) return httpFailure("history", result.value.status)
        return decode("history") {
            val root = result.value.json(); require(root["offset"]!!.jsonPrimitive.int == offset)
            val items = root["items"]!!.jsonArray; require(items.size <= limit)
            val rows = items.mapNotNull { element ->
                val row = element.jsonObject
                val role = when (row.string("role")) { "user" -> MessageRole.USER; "assistant" -> MessageRole.ASSISTANT; else -> return@mapNotNull null }
                val content = row["content"] as? JsonPrimitive ?: return@mapNotNull null
                require(content.isString && content.content.length <= ContractLimits.MAX_MESSAGE_CHARACTERS)
                val id = row.string("id"); require(id.isNotBlank() && id.length <= 500)
                val mediaPattern=Regex("""!\[[^\]\r\n]{0,200}\]\(/api/media/([0-9a-f]{64})\)""")
                val images=mediaPattern.findAll(content.content).map {it.groupValues[1]}.distinct().take(4).toList()
                val text=if(images.isEmpty())content.content else mediaPattern.replace(content.content) {if(it.groupValues[1] in images) "" else it.value}.trimEnd()
                CompanionMessage(id, role, text, epoch(row["timestamp"]),images)
            }
            require(rows.map { it.id }.distinct().size == rows.size)
            val more = root["has_more"]!!.jsonPrimitive.boolean; require(!more || items.isNotEmpty())
            val runs = root["runs"]?.jsonArray.orEmpty(); require(runs.size <= 500)
            CompanionHistory(safeId(root.string("session_id")), rows, more, offset + items.size, runs.map { it.jsonObject })
        }
    }
}
internal fun epoch(value: JsonElement?): Long? = (value as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it >= 0 && it < Long.MAX_VALUE / 1000.0 }?.let { (it * 1000).toLong() }
internal inline fun <T> decode(operation: String, block: () -> T): Outcome<T> = try { Outcome.Success(block()) } catch (_: Exception) { companionFailure(operation, "PROTOCOL_SCHEMA", "The companion returned an incompatible response; saved content is retained") }
