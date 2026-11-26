package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.SafeHttpTransport
import com.pocketbotwin.runtime.phonebroker.*
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable data class PhoneBridgeStoredConfiguration(val schemaVersion: Int = 1, val endpoint: EndpointIdentity,
    val connectionId: ConnectionId, val deviceId: DeviceId, val principal: RemotePrincipal, val secretRef: SecretRef, val expiresAtEpochMillis: Long)
data class PhoneBridgeRecordOption(val ref: RecordRef, val label: String, val revision: Long)
data class PhoneBridgeItemUi(val request: PhoneBridgeRequest, val approval: ApprovalRequest? = null, val result: PhoneBridgeResult? = null,
    val status: String = "Awaiting exact local review", val error: String? = null)
data class PhoneBridgeUiState(val loaded: Boolean = false, val busy: Boolean = false, val configuration: PhoneBridgeStoredConfiguration? = null,
    val verified: Boolean = false, val selection: PhoneBridgeRecordOption? = null, val fields: Set<String> = emptySet(),
    val recordOptions: List<PhoneBridgeRecordOption> = emptyList(), val requests: List<PhoneBridgeItemUi> = emptyList(),
    val status: String = "Optional Pocket companion. No phone connection or record sharing is configured.", val error: String? = null)

/** No network on construction/load. Every probe/fetch/decision/upload is an explicit foreground action. */
class PhoneBridgeController(context: Context, private val root: AppCompositionRoot) {
    private val directory = File(context.applicationContext.noBackupFilesDir, "pocket_phone_bridge")
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    private val clock = object : Clock { override fun nowEpochMillis() = System.currentTimeMillis() }
    private val mutex = Mutex()
    private val mutable = MutableStateFlow(PhoneBridgeUiState())
    val state: StateFlow<PhoneBridgeUiState> = mutable.asStateFlow()
    @Volatile private var generation = 0L
    @Volatile private var grant: ActionScope? = null
    private var client: PhoneBridgeHttpClient? = null
    private var coordinator: PhoneBridgeCoordinator? = null
    private var activeJob: Job? = null

    suspend fun load() = action {
        if (mutable.value.loaded) return@action
        val config = withContext(Dispatchers.IO) {
            val file = File(directory, "configuration.json")
            if (!file.exists()) null else {
                require(file.length() <= 16_000)
                json.decodeFromString<PhoneBridgeStoredConfiguration>(file.readText()).also(::validate)
            }
        }
        mutable.update { it.copy(loaded = true, configuration = config, verified = false, status = if (config == null) it.status else "Pairing restored locally. Test the saved endpoint and select one record; no server was contacted.") }
    }
    suspend fun saveAndTest(endpointText: String, endpointProfile: String, connectionId: String, deviceId: String,
        nodeId: String, profile: String, sessionId: String, expiryIsoUtc: String, token: CharArray) = action {
        try {
            requireForeground()
            require(mutable.value.requests.none { it.approval != null && it.result == null }) { "Deny or finish the pending local reviews before replacing this pairing." }
            val endpoint = EndpointPolicy.validate(endpointText.trim(), endpointProfile.trim().takeIf { it.isNotEmpty() }).valueOrNull()
                ?: throw IllegalArgumentException("Enter the exact canonical HTTPS phone base URL.")
            require(token.size in 20..8192 && token.all { it.code in 33..126 }) { "Enter the separately provisioned phone token." }
            val expiry = try { Instant.parse(expiryIsoUtc.trim()).toEpochMilli() } catch (_: Exception) { throw IllegalArgumentException("Enter an explicit UTC expiry, for example 2026-10-01T18:00:00Z.") }
            require(expiry > clock.nowEpochMillis()) { "Pairing expiry must be in the future and match your operator's configured validity." }
            val config = PhoneBridgeStoredConfiguration(endpoint = endpoint, connectionId = ConnectionId(connectionId.trim()), deviceId = DeviceId(deviceId.trim()),
                principal = RemotePrincipal(NodeId(nodeId.trim()), profile.trim(), sessionId.trim()), secretRef = SecretRef("phone-" + UUID.randomUUID()), expiresAtEpochMillis = expiry)
            validate(config)
            val binding = CredentialBinding(config.secretRef, PhoneBridgeHttpClient.CREDENTIAL_PROTOCOL, config.endpoint)
            val material = SecretMaterial(String(token).toByteArray(Charsets.US_ASCII))
            try { checked(root.secrets.store(binding, material)) } finally { material.close() }
            try { persist(config) } catch (failure: Exception) { root.secrets.delete(config.secretRef); throw failure }
            val old = mutable.value.configuration
            client?.disconnect(); grant = null; client = null; coordinator = null
            mutable.update { it.copy(loaded = true, configuration = config, verified = false, selection = null, fields = emptySet(), requests = emptyList(),
                status = "Dedicated phone credential saved in Keystore-protected storage. Testing only the displayed endpoint…") }
            if (old != null) root.secrets.delete(old.secretRef)
            establish(config)
            val stamp = generation
            checked(requireNotNull(client).refreshAuthentication()); ensureCurrent(stamp)
            mutable.update { it.copy(verified = true, status = "Pocket phone-bridge/1 verified. Select one local record and exact fields before fetching requests.") }
        } finally { token.fill('\u0000') }
    }
    suspend fun testSaved() = action {
        requireForeground()
        val config = requireNotNull(mutable.value.configuration) { "Save an explicit phone pairing first." }
        if (client == null || client?.authenticatedSession() == null) establish(config)
        val stamp = generation
        checked(requireNotNull(client).refreshAuthentication()); ensureCurrent(stamp)
        mutable.update { it.copy(verified = true, status = "The separate phone companion is verified. No local record content was sent.") }
    }
    suspend fun loadRecordOptions(kind: RecordKind) = action {
        val options = when (kind) {
            RecordKind.NOTE -> root.notes.observeNotes().first().map { PhoneBridgeRecordOption(RecordRef(kind, it.id), it.title, it.revision) }
            RecordKind.CALENDAR_EVENT -> root.calendar.observeEvents().first().map { PhoneBridgeRecordOption(RecordRef(kind, it.id), it.title, it.revision) }
            RecordKind.TASK_LIST -> root.lists.observeLists().first().map { PhoneBridgeRecordOption(RecordRef(kind, it.id), it.title, it.revision) }
            RecordKind.CONTACT -> root.contacts.observeContacts().first().map { PhoneBridgeRecordOption(RecordRef(kind, it.id), it.displayName, it.revision) }
            else -> throw IllegalArgumentException("Choose a supported app record type.")
        }
        mutable.update { it.copy(recordOptions = options.take(200), status = "Choose one local record. Loading this picker sends nothing to the companion.") }
    }
    fun selectRecord(option: PhoneBridgeRecordOption?) {
        if (mutable.value.busy) return
        grant = null
        mutable.update { it.copy(selection = option, fields = emptySet(), error = null, status = "Choose the exact fields that a later request may ask you to share.") }
    }
    fun selectFields(fields: Set<String>) {
        if (mutable.value.busy) return
        val selected = mutable.value.selection ?: return
        if (!fieldsFor(selected.ref.kind).containsAll(fields)) return
        grant = fields.takeIf { it.isNotEmpty() }?.let { ActionScope(listOf(selected.ref), fields, 24_000) }
        mutable.update { it.copy(fields = fields, error = null) }
    }
    suspend fun fetchRequests() = action {
        requireForeground(); require(grant != null) { "Select one local record and fields before fetching phone requests." }
        val config = requireNotNull(mutable.value.configuration)
        if (client == null) establish(config)
        val currentClient = requireNotNull(client); val currentCoordinator = requireNotNull(coordinator); val stamp = generation
        checked(currentClient.refreshAuthentication()); ensureCurrent(stamp)
        val deliveries = checked(currentClient.fetchPending()); ensureCurrent(stamp)
        val items = deliveries.map { delivery ->
            ensureCurrent(stamp)
            val result = if (delivery.cancelled) currentCoordinator.cancel(delivery.request.proposal.actionId, delivery.request.requestDigest)
                else currentCoordinator.receive(delivery.request)
            when (result) {
                is Outcome.Success -> PhoneBridgeItemUi(delivery.request, result.value.approval, result.value.result,
                    if (result.value.result != null) "Saved local receipt ready for explicit transmission" else "Review the exact request below; nothing has been shared")
                is Outcome.Failure -> PhoneBridgeItemUi(delivery.request, status = if (delivery.cancelled) "Cancelled by companion; no new local action was started" else "Request rejected before approval", error = if (delivery.cancelled) null else result.error.userMessage)
                is Outcome.Unsupported -> PhoneBridgeItemUi(delivery.request, status = "This operation is not installed on this phone", error = result.reason)
            }
        }
        mutable.update { it.copy(verified = true, requests = items, status = if (items.isEmpty()) "No current requests for this exact pairing." else "${items.size} scoped requests checked. Each permitted request still requires its own local review.") }
    }
    suspend fun decide(actionId: ActionId, choice: ApprovalChoice) = action {
        requireForeground()
        val item = mutable.value.requests.singleOrNull { it.request.proposal.actionId == actionId } ?: throw IllegalArgumentException("The selected request is no longer displayed.")
        val review = requireNotNull(item.approval) { "Fetch and review the current exact request first." }
        val currentClient = requireNotNull(client); val currentCoordinator = requireNotNull(coordinator); val stamp = generation
        checked(currentClient.refreshAuthentication()); ensureCurrent(stamp)
        val state = checked(currentCoordinator.decide(actionId, ApprovalDecision(actionId, choice, review.immutableDigest, clock.nowEpochMillis())))
        ensureCurrent(stamp)
        val result = requireNotNull(state.result) { "The phone has not produced a durable receipt yet." }
        updateItem(actionId) { it.copy(approval = null, result = result, status = "Local ${result.receipt.status.name.lowercase()} receipt saved; sending the exact approved result…", error = null) }
        checked(currentClient.sendResult(item.request, result)); ensureCurrent(stamp)
        updateItem(actionId) { it.copy(status = "Companion acknowledged the exact saved ${result.receipt.status.name.lowercase()} receipt") }
    }
    suspend fun sendSavedResult(actionId: ActionId) = action {
        requireForeground()
        val item = mutable.value.requests.singleOrNull { it.request.proposal.actionId == actionId } ?: throw IllegalArgumentException("Fetch this request and its saved receipt first.")
        val result = requireNotNull(item.result) { "No saved local result is ready to transmit." }
        val currentClient = requireNotNull(client); val stamp = generation
        checked(currentClient.refreshAuthentication()); ensureCurrent(stamp)
        checked(currentClient.sendResult(item.request, result)); ensureCurrent(stamp)
        updateItem(actionId) { it.copy(status = "Companion acknowledged the same saved receipt; no local action was repeated", error = null) }
    }
    /** Screen/lifecycle exit cancels only local work; no remote cancellation claim. */
    fun pause() {
        generation++; client?.disconnect(); client = null; coordinator = null; grant = null; activeJob?.cancel()
        mutable.update { it.copy(verified = false, selection = null, fields = emptySet(), requests = emptyList(), busy = false,
            status = "Phone access paused. Saved configuration and receipts remain local; nothing runs in the background.") }
    }
    suspend fun disconnect() = action {
        client?.disconnect(); client = null; coordinator = null; grant = null; generation++
        mutable.value.configuration?.let { checked(root.secrets.delete(it.secretRef)) }
        withContext(Dispatchers.IO) { val file = File(directory, "configuration.json"); check(!file.exists() || file.delete()) }
        mutable.update { PhoneBridgeUiState(loaded = true, status = "Phone pairing disconnected and its saved token removed. Local action receipts were preserved.") }
    }
    private fun establish(config: PhoneBridgeStoredConfiguration) {
        validate(config)
        val currentClient = PhoneBridgeHttpClient(PhoneBridgeEndpoint(config.connectionId, config.endpoint, config.secretRef, config.deviceId, config.principal, config.expiresAtEpochMillis), SafeHttpTransport(), root.secrets, clock)
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(json.encodeToString(config.copy(secretRef = SecretRef("scope-only"), expiresAtEpochMillis = 0)).toByteArray()).joinToString("") { "%02x".format(it) }
        val scopeDirectory = File(directory, fingerprint)
        val ledger = FilePhoneActionLedger(File(scopeDirectory, "actions"))
        val reader = SelectedRecordReadExecutor(SelectedRecordGrantSource { grant }, root.notes, root.calendar, root.lists, root.contacts)
        val broker = ScopedPhoneBroker({ currentClient.authenticatedSession()?.trust }, ledger, listOf(reader), clock, { root.isForeground })
        client = currentClient
        coordinator = PhoneBridgeCoordinator({ currentClient.authenticatedSession() }, FilePhoneBridgeStore(File(scopeDirectory, "requests")), ledger, broker, RegisteredPhoneBridgePreparer(listOf(reader)), clock)
    }
    private fun validate(config: PhoneBridgeStoredConfiguration) {
        require(config.schemaVersion == 1 && EndpointPolicy.validate(config.endpoint.origin + config.endpoint.pathScope, config.endpoint.remoteProfile).valueOrNull() == config.endpoint)
        require(config.principal.remoteProfile.isNotBlank() && config.principal.remoteProfile.length <= 200 && config.principal.remoteProfile.none(Char::isISOControl))
        require(config.principal.remoteSessionId.isNotBlank() && config.principal.remoteSessionId.length <= 200 && config.principal.remoteSessionId.none(Char::isISOControl))
    }
    private suspend fun persist(config: PhoneBridgeStoredConfiguration) = withContext(Dispatchers.IO) {
        check(directory.isDirectory || directory.mkdirs()); val temp = File.createTempFile("phone-pairing-", ".pending", directory)
        try { FileOutputStream(temp).use { it.write(json.encodeToString(config).toByteArray()); it.fd.sync() }; Files.move(temp.toPath(), File(directory, "configuration.json").toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        finally { temp.delete() }
    }
    private fun requireForeground() { require(root.isForeground) { "Open Pocket Botwin in the foreground before phone access." } }
    private suspend fun ensureCurrent(stamp: Long) { currentCoroutineContext().ensureActive(); if (generation != stamp) throw CancellationException("Phone access paused"); requireForeground() }
    private fun updateItem(actionId: ActionId, block: (PhoneBridgeItemUi) -> PhoneBridgeItemUi) { mutable.update { state -> state.copy(requests = state.requests.map { if (it.request.proposal.actionId == actionId) block(it) else it }) } }
    private suspend fun action(block: suspend () -> Unit) {
        if (!mutex.tryLock()) return
        activeJob = currentCoroutineContext()[Job]; mutable.update { it.copy(busy = true, error = null) }
        try { block() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: IllegalArgumentException) { mutable.update { it.copy(error = failure.message?.take(500) ?: "Check the selected pairing or record scope.") } }
        catch (failure: PhoneUiFailure) { mutable.update { it.copy(error = failure.message, verified = client?.authenticatedSession() != null) } }
        catch (_: Exception) { mutable.update { it.copy(error = "The phone operation could not safely complete. Saved requests and receipts remain local; no action was automatically repeated.") } }
        finally { activeJob = null; mutable.update { it.copy(busy = false) }; mutex.unlock() }
    }
    private fun <T> checked(result: Outcome<T>): T = when (result) { is Outcome.Success -> result.value; is Outcome.Failure -> throw PhoneUiFailure(result.error.userMessage); is Outcome.Unsupported -> throw PhoneUiFailure(result.reason) }
    private class PhoneUiFailure(message: String) : Exception(message)
    companion object {
        fun fieldsFor(kind: RecordKind): Set<String> = when (kind) {
            RecordKind.NOTE -> setOf("title", "body", "pinned", "archived")
            RecordKind.CALENDAR_EVENT -> setOf("title", "schedule", "location", "notes", "archived")
            RecordKind.TASK_LIST -> setOf("title", "archived")
            RecordKind.CONTACT -> setOf("displayName", "phones", "emails", "organization", "notes", "archived")
            else -> emptySet()
        }
    }
}
