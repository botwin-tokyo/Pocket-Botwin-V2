package com.pocketbotwin.adapter.hermes

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

data class HermesSessionPage(val sessions: List<HermesSession>, val offset: Int, val limit: Int, val hasMore: Boolean)
data class HermesSession(val id: String, val title: String?, val parentSessionId: String?)
data class HermesHistoryMessage(val remoteId: String, val remoteSessionId: String, val role: MessageRole, val text: String, val timestampEpochMillis: Long?)
data class HermesHistoryPage(val requestedSessionId: String, val resolvedSessionId: String, val messages: List<HermesHistoryMessage>, val offset: Int, val returned: Int, val limit: Int) {
    val mayHaveMore: Boolean get() = returned == limit
}

/** Session rows and history are server-owned. Reading/importing this projection cannot run tools. */
class HermesSessionAdapter(private val profile: ConnectionProfile, transport: HttpTransport, secrets: SecretStore) {
    private val wire = HermesWire(profile, transport, secrets)
    val nodeId: NodeId = NodeId("hermes_" + sha256(profile.endpointIdentity.origin + "\n" + profile.endpointIdentity.pathScope + "\n" + profile.endpointIdentity.remoteProfile.orEmpty()).take(40))
    fun newMapping(conversationId: ConversationId) = SessionMapping(conversationId, profile.id, nodeId,
        profile.endpointIdentity.remoteProfile ?: "default", "pocket_" + sha256(profile.id.value + "\n" + conversationId.value).take(48))
    fun belongs(mapping: SessionMapping): Boolean = mapping.connectionId == profile.id && mapping.nodeId == nodeId &&
        mapping.remoteProfile == (profile.endpointIdentity.remoteProfile ?: "default") && runCatching { safeId(mapping.remoteSessionId) }.isSuccess

    /** Used only by an explicit Send. A lost create acknowledgement can leave an empty row, never duplicate agent work. */
    suspend fun ensure(conversationId: ConversationId, existing: SessionMapping?): Outcome<SessionMapping> {
        val mapping = existing ?: newMapping(conversationId)
        if (!belongs(mapping) || mapping.localConversationId != conversationId) return hermesFailure("session", "PROFILE_MISMATCH", "The saved session belongs to a different Hermes node, profile or conversation")
        val read = wire.request("session", "/api/sessions/${safeId(mapping.remoteSessionId)}")
        if (read !is Outcome.Success) return read.castFailure()
        if (read.value.status == 200) return validateSession(read.value.body, mapping)
        if (read.value.status != 404) return httpFailure("session", read.value.status)
        // Never silently recreate a previously paired/deleted/unknown server session.
        if (existing != null) return hermesFailure("session", "SESSION_MISSING", "The saved Hermes session is missing. Review remote history before creating a new conversation")
        val created = wire.request("session", "/api/sessions", "POST", buildJsonObject { put("id", mapping.remoteSessionId) })
        if (created !is Outcome.Success) return created.castFailure()
        return when (created.value.status) {
            201 -> validateSession(created.value.body, mapping)
            409 -> when (val reread = wire.request("session", "/api/sessions/${safeId(mapping.remoteSessionId)}")) {
                is Outcome.Success -> if (reread.value.status == 200) validateSession(reread.value.body, mapping) else httpFailure("session", reread.value.status)
                else -> reread.castFailure()
            }
            else -> httpFailure("session", created.value.status)
        }
    }
    private fun validateSession(bytes: ByteArray, mapping: SessionMapping): Outcome<SessionMapping> = try {
        val root = parseObject(bytes); require(root.string("object") == "hermes.session")
        require(root["session"]!!.jsonObject.string("id") == mapping.remoteSessionId)
        Outcome.Success(mapping)
    } catch (_: Exception) { hermesFailure("session", "PROTOCOL_SCHEMA", "Hermes returned an incompatible session identity") }

    suspend fun list(offset: Int = 0, limit: Int = 50): Outcome<HermesSessionPage> {
        if (offset !in 0..1_000_000 || limit !in 1..100) return hermesFailure("sessions", "REQUEST_REJECTED", "Choose a bounded session page")
        val response = wire.request("sessions", "/api/sessions", queryParameters = mapOf("limit" to limit.toString(), "offset" to offset.toString(), "include_children" to "false"))
        if (response !is Outcome.Success) return response.castFailure()
        if (response.value.status != 200) return httpFailure("sessions", response.value.status)
        return try {
            val root = response.value.json(); require(root.string("object") == "list")
            require(root["offset"]?.jsonPrimitive?.intOrNull == offset && root["limit"]?.jsonPrimitive?.intOrNull == limit)
            // Hermes can backfill pinned sessions beyond the recency window; still bound this client page.
            val data = root["data"]!!.jsonArray; require(data.size <= 500)
            val rows = data.map { value -> val row = value.jsonObject
                HermesSession(safeId(row.string("id")), row.optionalString("title")?.take(500), row.optionalString("parent_session_id")?.let(::safeId))
            }
            require(rows.map { it.id }.distinct().size == rows.size)
            Outcome.Success(HermesSessionPage(rows, offset, limit, root["has_more"]!!.jsonPrimitive.boolean))
        } catch (_: Exception) { hermesFailure("sessions", "PROTOCOL_SCHEMA", "Hermes returned an incompatible session page") }
    }
    suspend fun read(mapping: SessionMapping): Outcome<HermesSession> {
        if (!belongs(mapping)) return hermesFailure("session", "PROFILE_MISMATCH", "The session belongs to a different Hermes destination")
        val response = wire.request("session", "/api/sessions/${safeId(mapping.remoteSessionId)}")
        if (response !is Outcome.Success) return response.castFailure()
        if (response.value.status != 200) return httpFailure("session", response.value.status)
        return try {
            val root = response.value.json(); require(root.string("object") == "hermes.session")
            val row = root["session"]!!.jsonObject; require(row.string("id") == mapping.remoteSessionId)
            Outcome.Success(HermesSession(row.string("id"), row.optionalString("title")?.take(500), row.optionalString("parent_session_id")?.let(::safeId)))
        } catch (_: Exception) { hermesFailure("session", "PROTOCOL_SCHEMA", "Hermes returned an incompatible session") }
    }
    suspend fun history(mapping: SessionMapping, offset: Int = 0, limit: Int = 100): Outcome<HermesHistoryPage> {
        if (!belongs(mapping)) return hermesFailure("history", "PROFILE_MISMATCH", "The session belongs to a different Hermes destination")
        if (offset !in 0..1_000_000 || limit !in 1..100) return hermesFailure("history", "REQUEST_REJECTED", "Choose a bounded history page")
        val response = wire.request("history", "/api/sessions/${safeId(mapping.remoteSessionId)}/messages", maxBytes = 2_000_000, queryParameters = mapOf("limit" to limit.toString(), "offset" to offset.toString(), "order" to "oldest", "include_compacted" to "false", "inline_images" to "false"))
        if (response !is Outcome.Success) return response.castFailure()
        if (response.value.status != 200) return httpFailure("history", response.value.status)
        return try {
            val root = response.value.json(); require(root.string("object") == "list")
            val resolved = safeId(root.string("session_id"))
            val data = root["data"]!!.jsonArray; require(data.size <= limit)
            val page = root["pagination"]!!.jsonObject
            require(page["offset"]?.jsonPrimitive?.intOrNull == offset && page["limit"]?.jsonPrimitive?.intOrNull == limit && page.string("order") == "oldest")
            require(page["returned"]?.jsonPrimitive?.intOrNull == data.size)
            val rows = data.mapNotNull { value ->
                val row = value.jsonObject
                val role = when (row.string("role")) { "user" -> MessageRole.USER; "assistant" -> MessageRole.ASSISTANT; else -> return@mapNotNull null }
                // Private reasoning, tool bodies and intermediate commentary are never imported as an answer.
                if (row.optionalString("display_kind")?.let { it != "final" && it != "message" } == true) return@mapNotNull null
                val content = row["content"] as? JsonPrimitive ?: return@mapNotNull null
                if (!content.isString) return@mapNotNull null
                require(content.content.length <= ContractLimits.MAX_MESSAGE_CHARACTERS)
                val id = (row["id"] as? JsonPrimitive)?.content ?: error("Missing history identity")
                require(id.isNotEmpty() && id.length <= 200 && id.none(Char::isISOControl))
                val timestamp = (row["timestamp"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it >= 0 && it <= Long.MAX_VALUE / 1000.0 }?.let { (it * 1000).toLong() }
                HermesHistoryMessage(id, safeId(row.string("session_id")), role, content.content, timestamp)
            }
            require(rows.map { it.remoteSessionId to it.remoteId }.distinct().size == rows.size)
            Outcome.Success(HermesHistoryPage(mapping.remoteSessionId, resolved, rows, offset, data.size, limit))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { hermesFailure("history", "PROTOCOL_SCHEMA", "Hermes history did not match the bounded session schema; no messages were imported") }
    }
}
internal fun <T> Outcome<*>.castFailure(): Outcome<T> = when (this) { is Outcome.Failure -> this; is Outcome.Unsupported -> this; is Outcome.Success -> error("Expected failure") }
