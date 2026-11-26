package com.pocketbotwin.app

import com.pocketbotwin.adapter.companion.*
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.util.UUID

/** App composition joins the protocol adapter to Home's cache. No key or raw transcript logging. */
class CompanionHistoryController(
    override val connectionId: ConnectionId,
    private val home: HomeRepository,
    private val client: CompanionSessions,
    private val verify: suspend () -> Outcome<Unit>,
) : SharedConversations {
    private val lock = Mutex()
    override suspend fun list(offset: Int): Outcome<SharedConversationPage> = safe {
        when (val verified = verify()) { is Outcome.Success -> Unit; else -> return@safe verified.failure() }
        when (val result = client.list(offset)) {
            is Outcome.Success -> Outcome.Success(SharedConversationPage(result.value.items.map { SharedConversationRow(it.id, it.title, it.source) }, result.value.hasMore, result.value.nextOffset))
            else -> result.failure()
        }
    }
    override suspend fun open(row: SharedConversationRow): Outcome<SharedConversationView> = lock.withLock { safe {
        load(home.sharedLocal(connectionId, row.id), row.id, row.title, false)
    } }
    override suspend fun refresh(local: ConversationId, older: Boolean): Outcome<SharedConversationView> = lock.withLock { safe {
        val mapping = home.getSessionMapping(local, connectionId) ?: return@safe Outcome.Unsupported("This conversation has no shared session yet")
        val conversation = home.getConversation(local) ?: return@safe Outcome.Unsupported("Open a shared conversation first")
        load(local, mapping.remoteSessionId, conversation.title, older)
    } }
    private suspend fun load(local: ConversationId?, remote: String, title: String, older: Boolean): Outcome<SharedConversationView> {
        when (val verified = verify()) { is Outcome.Success -> Unit; else -> return verified.failure() }
        val offset = if (older && local != null) home.sharedOffset(local) else 0
        val page = when (val result = client.history(remote, offset, 100)) { is Outcome.Success -> result.value; else -> return result.failure() }
        if (older && page.sessionId != remote) return Outcome.Unsupported("The thread continued while loading older messages. Refresh it before continuing.")
        // Opening an old alias reuses the successor's existing local draft whenever possible.
        val id = local ?: home.sharedLocal(connectionId, page.sessionId) ?: ConversationId(UUID.randomUUID().toString())
        val expected = home.getSessionMapping(id, connectionId)
        val messages = page.items.mapIndexed { index, row -> Message(MessageId("shared-" + hash(page.sessionId + "\n" + row.id)), id, row.role, row.text, row.timestamp ?: (index.toLong() - page.nextOffset), remoteImageIds = row.imageIds) }.toMutableList()
        val localRuns = home.runs(id).first()
        val confirmed = mutableSetOf<RequestId>()
        for (run in page.runs) {
            val remoteRun = run["id"]?.jsonPrimitive?.contentOrNull ?: continue
            val state = run["state"]?.jsonPrimitive?.contentOrNull
            val output = run["output"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val prompt = run["prompt"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val imageIds=(run["attachments"] as? JsonArray)?.mapNotNull {it.jsonPrimitive.contentOrNull}.orEmpty().toSet()
            if (state == "completed" && page.items.any { it.role == MessageRole.USER && it.text == prompt && it.imageIds.toSet()==imageIds } && page.items.any { it.role == MessageRole.ASSISTANT && it.text == output })
                localRuns.filter { it.remoteRunId?.value == remoteRun }.forEach { confirmed += it.requestId }
            if (!older && state in setOf("accepted", "submitting", "queued", "running", "waiting_for_approval", "stopping", "unknown") && localRuns.none { it.remoteRunId?.value == remoteRun }) {
                require(output.length <= ContractLimits.MAX_MESSAGE_CHARACTERS - 100)
                val timestamp = (run["updated"]?.jsonPrimitive?.doubleOrNull?.times(1000))?.toLong() ?: System.currentTimeMillis()
                messages += Message(MessageId("shared-run-" + hash(remoteRun)), id, MessageRole.ASSISTANT, "Task on companion: ${state.orEmpty().replace('_', ' ')}\n$output", timestamp)
            }
        }
        val result = home.cacheShared(client.mapping(id, page.sessionId), remote, title, page.sessionId == "agent-scheduled", messages, expected, older, page.nextOffset, page.hasMore, confirmed)
        return when (result) {
            is WriteResult.Saved -> Outcome.Success(SharedConversationView(result.value, page.hasMore))
            is WriteResult.Rejected -> Outcome.Unsupported(result.issues.joinToString { it.message })
            else -> Outcome.Unsupported("Shared history could not be cached. Your saved history and draft are retained.")
        }
    }
    private suspend fun <T> safe(block: suspend () -> Outcome<T>): Outcome<T> = try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { Outcome.Failure(AppError("companion", "history", "REFRESH_FAILED", "Shared history could not be refreshed. Cached conversations and drafts remain available.", retryable = true)) }
    private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun <T> Outcome<*>.failure(): Outcome<T> = when(this) { is Outcome.Failure -> this; is Outcome.Unsupported -> this; else -> error("Expected failure") }
}
