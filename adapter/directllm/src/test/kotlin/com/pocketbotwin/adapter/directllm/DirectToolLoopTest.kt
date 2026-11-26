package com.pocketbotwin.adapter.directllm

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.nio.file.Files
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DirectToolLoopTest {
    private val profile = ConnectionProfile(ConnectionId("direct"), "Direct", ConnectionMode.DIRECT,
        EndpointIdentity("https://provider.example", "/v1"), ModelConfig(DirectProviderAdapter.PROTOCOL, "fixture-model"), SecretRef("key"))
    private val turn = SubmitTurn(RequestId("r"), ConversationId("c"), profile.id, "Apply the selected note change")
    private val pending = RunRecord(turn.requestId, turn.conversationId, profile.id, "key", "digest", RunState.SUBMITTING, submissionAttempted = true)
    private val ref = RecordRef(RecordKind.NOTE, RecordId("selected-note"))
    private val proposal = ToolProposal(actionId = ActionId("staged-action"), requestId = turn.requestId, connectionId = profile.id,
        principal = RemotePrincipal(NodeId("local-direct"), "selected-provider", "local-turn"), operation = PhoneOperation.UPDATE_RECORD,
        scope = ActionScope(listOf(ref), setOf("body"), 4096), purpose = "Update the exact reviewed note", destination = profile.endpointIdentity,
        expiresAtEpochMillis = 30_000, immutableDigest = "locally-bound-preview-digest", expectedRevision = 2)
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding) = Outcome.Success(SecretMaterial("fixture-key".toByteArray()))
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
    }
    private class Receipts : DirectToolReceiptStore {
        val entries = mutableMapOf<String, DirectToolReceipt>()
        var rejectFinish = false
        override suspend fun get(key: String) = entries[key]
        override suspend fun insert(entry: DirectToolReceipt): Boolean {
            if (entries.containsKey(entry.key)) return false
            entries[entry.key] = entry; return true
        }
        override suspend fun finish(expected: DirectToolReceipt, completed: DirectToolReceipt): Boolean {
            if (rejectFinish || entries[expected.key] != expected) return false
            entries[expected.key] = completed; return true
        }
    }
    private inner class Broker : PhoneCapabilityBroker {
        var proposed = 0; var executed = 0; var saved: ActionReceipt? = null; var persist = true
        override fun capabilities() = setOf(PhoneOperation.UPDATE_RECORD)
        override suspend fun propose(proposal: ToolProposal): Outcome<ApprovalRequest> {
            assertEquals(this@DirectToolLoopTest.proposal, proposal); proposed++
            return Outcome.Success(ApprovalRequest(proposal.actionId, proposal.requestId, proposal.connectionId, proposal.operation.name,
                proposal.purpose, proposal.destination.origin + proposal.destination.pathScope, "Selected note · exact before/after", proposal.expiresAtEpochMillis, proposal.immutableDigest, proposal.scope.fields.toList()))
        }
        override suspend fun resolve(proposal: ToolProposal, decision: ApprovalDecision): Outcome<ActionReceipt> {
            assertEquals(proposal.immutableDigest, decision.immutableDigest)
            if (decision.choice == ApprovalChoice.APPROVE_ONCE) executed++
            val receipt = ActionReceipt(proposal.actionId, if (decision.choice == ApprovalChoice.APPROVE_ONCE) ActionStatus.COMPLETED else ActionStatus.DENIED,
                1000, proposal.immutableDigest, if (decision.choice == ApprovalChoice.APPROVE_ONCE) listOf(ref) else emptyList())
            if (persist) saved = receipt
            return Outcome.Success(receipt)
        }
        override suspend fun receipt(actionId: ActionId) = saved
        override suspend fun cancel(actionId: ActionId): Outcome<ActionReceipt> = Outcome.Unsupported("Not used")
    }
    private fun binding(broker: Broker, receipts: DirectToolReceiptStore) = DirectLocalTools(broker, receipts,
        DirectToolSelectionSource { listOf(DirectToolSelection("selected_change", proposal)) })
    private fun call(id: String = "call_1", args: String = """{"selection_id":"selected_change"}""", name: String = DirectToolRunner.NAME) = DirectFunctionCall(id, name, args)
    private fun answer(text: String = "Done") = buildJsonObject {
        put("id", "chatcmpl-final"); put("object", "chat.completion")
        putJsonArray("choices") { add(buildJsonObject { put("index", 0); put("finish_reason", "stop"); putJsonObject("message") { put("role", "assistant"); put("content", text) } }) }
    }.toString()
    private fun toolReply(call: DirectFunctionCall = call()) = buildJsonObject {
        put("id", "chatcmpl-tool"); put("object", "chat.completion")
        putJsonArray("choices") { add(buildJsonObject {
            put("index", 0); put("finish_reason", "tool_calls")
            putJsonObject("message") { put("role", "assistant"); put("content", JsonNull); putJsonArray("tool_calls") { add(call.json()) } }
        }) }
    }.toString()
    private fun response(body: String) = HttpResponse(200, mapOf("Content-Type" to listOf("application/json")), body.toByteArray())
    private fun runner(broker: Broker, receipts: DirectToolReceiptStore) = DirectToolRunner(binding(broker, receipts), listOf(DirectToolSelection("selected_change", proposal)), turn, profile, DirectTurnLimits(), { 1000 })
    private fun approve(request: ApprovalRequest) = ApprovalDecision(request.actionId, ApprovalChoice.APPROVE_ONCE, request.immutableDigest, 1000)

    @Test fun actualLoopRequestsReviewSavesReceiptThenContinuesProvider() = runTest {
        val broker = Broker(); val receipts = Receipts(); val requests = mutableListOf<JsonObject>()
        lateinit var adapter: DirectProviderAdapter
        adapter = DirectProviderAdapter(profile, HttpTransport { request ->
            requests += Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject
            if (requests.size == 1) response(toolReply()) else {
                assertNotNull(receipts.entries.values.single().receipt)
                assertNotNull(broker.saved)
                response(answer())
            }
        }, secrets, now = { 1000 }, localTools = binding(broker, receipts), checkpoint = DirectRunCheckpoint { record ->
            record.approval?.let { review ->
                assertEquals(RunState.AWAITING_APPROVAL, record.state)
                assertEquals(record, (adapter.reconcile(record) as Outcome.Success).value)
                assertTrue(adapter.resolveApproval(record, approve(review)) is Outcome.Success)
            }
        })
        val result = (adapter.submit(turn, pending) as Outcome.Success).value
        assertEquals(RunState.COMPLETED, result.state); assertEquals("Done", result.partialText)
        assertEquals(1, broker.executed); assertEquals(2, requests.size)
        val first = requests.first(); assertEquals(JsonPrimitive(false), first["parallel_tool_calls"])
        val schema = first["tools"]!!.jsonArray.single().jsonObject["function"]!!.jsonObject
        assertEquals(JsonPrimitive(true), schema["strict"])
        assertEquals(JsonPrimitive(false), schema["parameters"]!!.jsonObject["additionalProperties"])
        val messages = requests.last()["messages"]!!.jsonArray
        assertEquals("assistant", messages[messages.size - 2].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("call_1", messages.last().jsonObject["tool_call_id"]!!.jsonPrimitive.content)
        assertFalse(messages.last().toString().contains("body"))
    }
    @Test fun streamedToolLoopAccumulatesArgumentsAndRequiresApproval() = runTest {
        val broker = Broker(); val receipts = Receipts(); var posts = 0
        val transport = object : StreamingHttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResponse = error("Must stream")
            override fun stream(request: HttpRequest): Flow<HttpStreamEvent> = flow {
                posts++
                emit(HttpStreamEvent.Headers(200, mapOf("Content-Type" to listOf("text/event-stream"))))
                fun chunk(delta: JsonObject, finish: String? = null) = "data: " + buildJsonObject {
                    put("id", "chatcmpl-stream-$posts"); put("object", "chat.completion.chunk")
                    putJsonArray("choices") { add(buildJsonObject { put("index", 0); put("delta", delta); put("finish_reason", finish?.let(::JsonPrimitive) ?: JsonNull) }) }
                } + "\n\n"
                val body = if (posts == 1) {
                    chunk(buildJsonObject { putJsonArray("tool_calls") { add(buildJsonObject {
                        put("index", 0); put("id", "call_stream"); put("type", "function")
                        putJsonObject("function") { put("name", DirectToolRunner.NAME); put("arguments", "{\"selection_id\":") }
                    }) } }) + chunk(buildJsonObject { putJsonArray("tool_calls") { add(buildJsonObject {
                        put("index", 0); putJsonObject("function") { put("arguments", "\"selected_change\"}") }
                    }) } }, "tool_calls")
                } else {
                    assertNotNull(receipts.entries.values.single().receipt)
                    chunk(buildJsonObject { put("content", "Done") }) + chunk(buildJsonObject { }, "stop")
                }
                (body + "data: [DONE]\n\n").toByteArray().toList().chunked(3).forEach { emit(HttpStreamEvent.Bytes(it.toByteArray())) }
            }
        }
        lateinit var adapter: DirectProviderAdapter
        adapter = DirectProviderAdapter(profile, transport, secrets, now = { 1000 }, localTools = binding(broker, receipts),
            checkpoint = DirectRunCheckpoint { record -> record.approval?.let {
                assertEquals("chatcmpl-stream-1", record.remoteRunId?.value)
                assertTrue(adapter.resolveApproval(record, approve(it)) is Outcome.Success)
            } })
        val result = (adapter.submit(turn, pending) as Outcome.Success).value
        assertEquals(RunState.COMPLETED, result.state); assertEquals("Done", result.partialText)
        assertEquals(2, posts); assertEquals(1, broker.executed)
        assertEquals("chatcmpl-stream-1", result.remoteRunId?.value)
    }
    @Test fun replayedCallIdReturnsPersistedReceiptWithoutAnotherOperation() = runTest {
        val broker = Broker(); val receipts = Receipts(); val runner = runner(broker, receipts)
        val first = runner.execute(call(), ::approve)
        val replay = runner.execute(call()) { error("Must not ask twice") }
        assertEquals(first, replay); assertEquals(1, broker.executed); assertEquals(1, broker.proposed)
        // Different model ID for the same staged action also uses the C5 saved receipt.
        assertEquals(first, runner.execute(call("call_2")) { error("Already applied") })
        assertEquals(1, broker.executed)
    }
    @Test fun sameCallIdCannotChangeSelection() = runTest {
        val broker = Broker(); val receipts = Receipts(); val runner = runner(broker, receipts)
        runner.execute(call(), ::approve)
        receipts.entries.replaceAll { _, entry -> entry.copy(callDigest = "different") }
        try { runner.execute(call(), ::approve); fail() } catch (e: DirectProtocolFailure) { assertEquals("TOOL_CALL_CHANGED", e.code) }
        assertEquals(1, broker.executed)
    }
    @Test fun malformedUnknownExtraAndDuplicateArgumentsFailBeforeBroker() = runTest {
        val broker = Broker(); val runner = runner(broker, Receipts())
        val bad = listOf("{", "[]", "{}", """{"selection_id":12}""", """{"selection_id":"not_selected"}""",
            """{"selection_id":"selected_change","shell":"rm everything"}""", """{"selection_id":"x","selection_id":"selected_change"}""")
        bad.forEach { args -> try { runner.execute(call(args = args), ::approve); fail() } catch (_: DirectProtocolFailure) { } }
        try { runner.execute(call(name = "shell"), ::approve); fail() } catch (_: DirectProtocolFailure) { }
        assertEquals(0, broker.executed); assertEquals(0, broker.proposed)
    }
    @Test fun durableReceiptRequiredBeforeReturningOutput() = runTest {
        val broker = Broker().also { it.persist = false }; val runner = runner(broker, Receipts())
        try { runner.execute(call(), ::approve); fail() } catch (e: DirectProtocolFailure) { assertEquals("TOOL_RECONCILE_REQUIRED", e.code) }
        assertEquals(1, broker.executed)
    }
    @Test fun localReceiptWriteFailureDoesNotRepeatOperation() = runTest {
        val broker = Broker(); val receipts = Receipts().also { it.rejectFinish = true }; val runner = runner(broker, receipts)
        try { runner.execute(call(), ::approve); fail() } catch (e: DirectProtocolFailure) { assertEquals("TOOL_RECONCILE_REQUIRED", e.code) }
        receipts.rejectFinish = false
        assertTrue(runner.execute(call()) { error("No new approval") }.contains("completed"))
        assertEquals(1, broker.executed)
    }
    @Test fun orphanedIntentWithoutBrokerReceiptNeverExecutesBlindly() = runTest {
        val broker = Broker(); val receipts = Receipts(); val runner = runner(broker, receipts)
        runner.execute(call(), ::approve)
        receipts.entries.replaceAll { _, entry -> entry.copy(receipt = null, output = null) }; broker.saved = null
        try { runner.execute(call(), ::approve); fail() } catch (e: DirectProtocolFailure) { assertEquals("TOOL_RECONCILE_REQUIRED", e.code) }
        assertEquals(1, broker.executed)
    }
    @Test fun deniedActionReturnsDeniedReceiptWithoutMutation() = runTest {
        val broker = Broker()
        val output = runner(broker, Receipts()).execute(call()) { approve(it).copy(choice = ApprovalChoice.DENY) }
        assertTrue(output.contains("denied")); assertEquals(0, broker.executed)
    }
    @Test fun infiniteProviderToolLoopStopsAtConfiguredBudget() = runTest {
        val broker = Broker(); val receipts = Receipts(); var posts = 0
        lateinit var adapter: DirectProviderAdapter
        adapter = DirectProviderAdapter(profile, HttpTransport { posts++; response(toolReply()) }, secrets, now = { 1000 },
            localTools = binding(broker, receipts), limits = DirectTurnLimits(maxRounds = 3, maxToolCalls = 2),
            checkpoint = DirectRunCheckpoint { record -> record.approval?.let { adapter.resolveApproval(record, approve(it)) } })
        val result = (adapter.submit(turn, pending) as Outcome.Success).value
        assertEquals("TOOL_LOOP_LIMIT", result.error?.code); assertEquals(RunState.UNKNOWN_OUTCOME, result.state)
        assertEquals(3, posts); assertEquals(1, broker.executed)
    }
    @Test fun invalidScopeAndMissingApprovalPreventExecution() = runTest {
        val broker = Broker(); val receipts = Receipts()
        val invalid = proposal.copy(destination = EndpointIdentity("https://other.example", "/v1"))
        try { DirectToolRunner(binding(broker, receipts), listOf(DirectToolSelection("selected_change", invalid)), turn, profile, DirectTurnLimits(), { 1000 }); fail() }
        catch (e: DirectProtocolFailure) { assertEquals("INVALID_TOOL_SCOPE", e.code) }
        try { runner(broker, receipts).execute(call()) { approve(it).copy(immutableDigest = "changed") }; fail() }
        catch (e: DirectProtocolFailure) { assertEquals("INVALID_TOOL_APPROVAL", e.code) }
        assertEquals(0, broker.executed)
    }
    @Test fun fileReceiptsSurviveNewStoreAndRejectChangedWrites() = runTest {
        val directory = Files.createTempDirectory("direct-receipts-test").toFile()
        try {
            val broker = Broker(); val store = FileDirectToolReceiptStore(directory)
            val output = runner(broker, store).execute(call(), ::approve)
            val newStore = FileDirectToolReceiptStore(directory)
            val again = runner(broker, newStore).execute(call()) { error("Persisted receipt must replay") }
            assertEquals(output, again); assertEquals(1, broker.executed)
        } finally { directory.deleteRecursively() }
    }
    @Test fun tamperedOrOversizedSavedOutputCannotBeReplayed() = runTest {
        val broker = Broker(); val receipts = Receipts(); val runner = runner(broker, receipts)
        runner.execute(call(), ::approve)
        receipts.entries.replaceAll { _, entry -> entry.copy(output = "Unapproved private content") }
        try { runner.execute(call(), ::approve); fail() } catch (e: DirectProtocolFailure) { assertEquals("TOOL_RECEIPT_MISMATCH", e.code) }
        receipts.entries.replaceAll { _, entry -> entry.copy(output = "x".repeat(8_193)) }
        try { runner.execute(call(), ::approve); fail() } catch (e: DirectProtocolFailure) { assertEquals("TOOL_OUTPUT_LIMIT", e.code) }
        assertEquals(1, broker.executed)
    }
    @Test fun wholeSerializedContextHasConservativeTokenBudget() = runTest {
        var posts = 0
        val result = DirectProviderAdapter(profile, HttpTransport { posts++; response(answer()) }, secrets,
            limits = DirectTurnLimits(maxEstimatedInputTokens = 512)).submit(turn.copy(text = "x".repeat(600)), pending) as Outcome.Failure
        assertEquals("CONTEXT_TOO_LARGE", result.error.code); assertEquals(0, posts)
    }
    @Test fun ambiguousBrokerReceiptStopsWithoutReturningToModel() = runTest {
        val broker = Broker().also { it.saved = ActionReceipt(proposal.actionId, ActionStatus.UNKNOWN_OUTCOME, 1000, proposal.immutableDigest) }
        try { runner(broker, Receipts()).execute(call(), ::approve); fail() }
        catch (e: DirectProtocolFailure) { assertEquals("TOOL_RECONCILE_REQUIRED", e.code) }
        assertEquals(0, broker.executed)
    }
}
