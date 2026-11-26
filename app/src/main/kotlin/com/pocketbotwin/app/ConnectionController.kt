package com.pocketbotwin.app

import com.pocketbotwin.adapter.directllm.*
import com.pocketbotwin.adapter.hermes.*
import com.pocketbotwin.adapter.companion.*
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.SafeHttpTransport
import com.pocketbotwin.feature.home.HomeRepository
import com.pocketbotwin.feature.settings.data.SettingsRepository
import com.pocketbotwin.runtime.chat.RuntimeChatService
import kotlinx.coroutines.flow.*
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** In-memory verification expires on restart. Profiles and ciphertext are persisted separately. */
class ConnectionController(private val settings:SettingsRepository,private val home:HomeRepository,private val secrets:SecretStore,private val directTools:AppDirectTools?=null,private val imageSource:CompanionImageSource?=null,private val dotsJournal:DotsJournal,onRunChanged:(RunRecord)->Unit={}) {
    private val transport=SafeHttpTransport()
    private val gateways=ConcurrentHashMap<ConnectionId,AiGateway>()
    private val verified=ConcurrentHashMap<ConnectionId,CapabilitySnapshot>()
    private val testedDrafts=ConcurrentHashMap<String,CapabilitySnapshot>()
    val health=MutableStateFlow<Map<ConnectionId,ConnectionHealth>>(emptyMap())
    private val runtime=RuntimeChatService(home,{gateways[it]},onCheckpoint=onRunChanged)
    private suspend fun restoreGateway(requestId:RequestId) {
        val run=home.getRun(requestId) ?: return
        if(gateways[run.originConnectionId]==null)settings.get(run.originConnectionId)?.let { profile->gateways.putIfAbsent(profile.id,adapter(profile,secrets)) }
    }
    val chatService:ChatService=object:ChatService by runtime {
        override fun observe(requestId:RequestId):Flow<RunRecord?> = flow { restoreGateway(requestId);emitAll(runtime.observe(requestId)) }
        override suspend fun reconcile(requestId:RequestId):Outcome<RunRecord> {restoreGateway(requestId);return runtime.reconcile(requestId)}
        override suspend fun requestStop(requestId:RequestId):Outcome<RunRecord> {
            restoreGateway(requestId)
            val run=home.getRun(requestId) ?: return Outcome.Unsupported("The saved run is unavailable")
            val profile=settings.get(run.originConnectionId) ?: return Outcome.Unsupported("Restore the original connection before requesting stop")
            return StopDispatchPolicy.request(run,profile.mode,
                preflight={ when(val gateway=gateways[profile.id]) { is DotsGateway -> gateway.prepareStop(run); is HermesGatewayAdapter -> gateway.prepareStop(run); is CompanionGatewayAdapter -> gateway.prepareStop(run); else -> Outcome.Unsupported("The original connection is unavailable") } },
                dispatch={runtime.requestStop(requestId)})
        }
        override suspend fun resolveApproval(requestId:RequestId,decision:ApprovalDecision):Outcome<RunRecord> {restoreGateway(requestId);return runtime.resolveApproval(requestId,decision)}
        override suspend fun submit(turn:SubmitTurn):Outcome<RunRecord> {
            val capability=verified[turn.connectionId]
            if(capability?.supports(Capability.TEXT,System.currentTimeMillis())!=true) return Outcome.Unsupported("Test and verify this exact connection before sending. Missing deployment capabilities remain unavailable.")
            if(turn.attachmentIds.isNotEmpty() && capability.supports(Capability.IMAGES,System.currentTimeMillis())!=true) return Outcome.Unsupported("This connection does not support images. Remove attachments or include reviewed text instead.")
            return runtime.submit(turn)
        }
    }
    fun sharedHistory(profile: ConnectionProfile): SharedConversations? {
        if (profile.mode != ConnectionMode.COMPANION) return null
        return CompanionHistoryController(profile.id, home, CompanionSessions(profile, transport, secrets)) {
            if (settings.get(profile.id) != profile) Outcome.Unsupported("The saved profile changed; reopen shared history")
            else if (canSend(profile.id)) Outcome.Success(Unit)
            else {
                val result = adapter(profile, secrets).probe(profile)
                when (result) {
                    is Outcome.Success -> { activate(profile, result.value); Outcome.Success(Unit) }
                    is Outcome.Failure -> { verified.remove(profile.id); health.update { it + (profile.id to ConnectionHealth(ConnectionStatus.CONNECTION_ERROR, error = result.error)) }; result }
                    is Outcome.Unsupported -> result
                }
            }
        }
    }
    fun capabilities(id:ConnectionId?):CapabilitySnapshot? = id?.let { verified[it] }
    fun canSend(id:ConnectionId?):Boolean=id!=null && verified[id]?.supports(Capability.TEXT,System.currentTimeMillis())==true
    private fun fingerprint(profile:ConnectionProfile,key:String):String {
        val data=listOf(profile.id.value,profile.mode.name,profile.endpointIdentity.toString(),profile.modelConfig.toString(),if(key.isBlank())"saved:${profile.secretRef?.value}" else key).joinToString("\u0000")
        return MessageDigest.getInstance("SHA-256").digest(data.toByteArray()).joinToString(""){"%02x".format(it)}
    }
    private fun adapter(profile:ConnectionProfile,secretStore:SecretStore,forceStreaming:Boolean=false,forceTools:Boolean=false):AiGateway=when(profile.mode) {
        ConnectionMode.DOTS->DotsGateway(profile,transport,secretStore,dotsJournal)
        ConnectionMode.COMPANION->CompanionGatewayAdapter(profile,transport,secretStore,images=imageSource)
        ConnectionMode.HERMES->HermesGatewayAdapter(profile,transport,secretStore)
        ConnectionMode.DIRECT->DirectProviderAdapter(profile,transport,secretStore,DirectContextSource { id,excluding -> home.observeMessages(id).first().filter { it.requestId!=excluding }.map { DirectContextMessage(it.role,it.text) } },streamingTransport=if(forceStreaming || verified[profile.id]?.supports(Capability.STREAMING,System.currentTimeMillis())==true)transport else null,checkpoint=DirectRunCheckpoint(runtime::checkpoint),localTools=if(forceTools || verified[profile.id]?.supports(Capability.STRUCTURED_TOOLS,System.currentTimeMillis())==true)directTools?.binding(profile) else null)
    }
    suspend fun test(profile:ConnectionProfile,key:String):Outcome<CapabilitySnapshot> {
        if(home.activeRun()?.originConnectionId==profile.id)return Outcome.Unsupported("Finish or stop this profile's active run before testing or changing its configuration")
        val saved=settings.get(profile.id)
        val sameBinding=saved!=null && saved.endpointIdentity==profile.endpointIdentity && saved.modelConfig==profile.modelConfig && saved.mode==profile.mode
        val testRef=if(key.isNotBlank())SecretRef("test-${UUID.randomUUID()}") else if(sameBinding)profile.secretRef else null
        val testing=profile.copy(secretRef=testRef)
        val bytes=key.toByteArray()
        val testSecrets=object:SecretStore {
            override suspend fun store(binding:CredentialBinding,material:SecretMaterial):Outcome<Unit> = Outcome.Unsupported("Temporary test only")
            override suspend fun delete(ref:SecretRef):Outcome<Unit> = Outcome.Unsupported("Temporary test only")
            override suspend fun read(binding:CredentialBinding):Outcome<SecretMaterial> = if(key.isNotBlank() && binding.secretRef==testRef && binding.endpoint==testing.endpointIdentity && binding.protocol==testing.modelConfig.protocol) Outcome.Success(SecretMaterial(bytes.copyOf())) else secrets.read(binding)
        }
        if(sameBinding && key.isBlank())health.update { it+(profile.id to ConnectionHealth(ConnectionStatus.CONNECTING)) }
        val result=try { adapter(testing,testSecrets).probe(testing) } finally { bytes.fill(0) }
        if(result is Outcome.Success) {
            testedDrafts[fingerprint(profile,key)]=result.value
            if(sameBinding && key.isBlank())activate(saved!!,result.value)
        } else if(sameBinding && key.isBlank())health.update { it+(profile.id to ConnectionHealth(ConnectionStatus.CONNECTION_ERROR,error=(result as? Outcome.Failure)?.error)) }
        return result
    }
    private fun activate(profile:ConnectionProfile,snapshot:CapabilitySnapshot) {
        verified[profile.id]=snapshot.copy(connectionId=profile.id)
        gateways[profile.id]=adapter(profile,secrets)
        health.update { it+(profile.id to ConnectionHealth(ConnectionStatus.CONNECTED,snapshot.checkedAtEpochMillis,false)) }
    }
    suspend fun save(profile:ConnectionProfile,key:String):Outcome<Unit> {
        if(home.activeRun()?.originConnectionId==profile.id)return Outcome.Unsupported("Finish or stop this profile's active run before changing its configuration")
        val current=settings.get(profile.id)
        val changed=current!=null && (current.endpointIdentity!=profile.endpointIdentity || current.modelConfig!=profile.modelConfig || current.mode!=profile.mode)
        // Keep old identities reachable for their original runs; an edited destination is a new profile.
        val id=if(changed)ConnectionId(UUID.randomUUID().toString()) else profile.id
        val secretRef=if(key.isNotBlank())SecretRef(UUID.randomUUID().toString()) else if(changed)null else current?.secretRef
        val candidate=profile.copy(id=id,secretRef=secretRef,revision=if(changed)0 else profile.revision)
        if(key.isNotBlank() && secretRef!=null) {
            val result=SecretMaterial(key.toByteArray()).use { secrets.store(CredentialBinding(secretRef,candidate.modelConfig.protocol,candidate.endpointIdentity),it) }
            if(result !is Outcome.Success)return result
        }
        when(val result=settings.save(candidate,if(changed)0 else current?.revision ?: 0)) {
            is WriteResult.Saved -> {
                val test=testedDrafts.remove(fingerprint(profile,key))
                verified.remove(candidate.id);gateways.remove(candidate.id)
                if(test!=null)activate(result.value,test)
                else health.update { it+(candidate.id to ConnectionHealth(ConnectionStatus.OFFLINE,stale=true)) }
                settings.selectConnection(candidate.id)
                if(!changed && key.isNotBlank() && current?.secretRef!=null && current.secretRef!=secretRef)secrets.delete(current.secretRef!!)
                return Outcome.Success(Unit)
            }
            else -> { if(key.isNotBlank() && secretRef!=null)secrets.delete(secretRef);return Outcome.Failure(AppError("settings","save_connection","SAVE_FAILED","The profile could not be saved; your form remains available")) }
        }
    }
    suspend fun requestSummary(text:String,connectionId:ConnectionId):Outcome<String> {
        if(!canSend(connectionId))return Outcome.Unsupported("Verify the selected connection before requesting a summary")
        val conversation=home.createConversation("Meeting summary")
        val sent=chatService.submit(SubmitTurn(RequestId(UUID.randomUUID().toString()),conversation.id,connectionId,text))
        val run=when(sent){is Outcome.Success->sent.value;is Outcome.Failure->return sent;is Outcome.Unsupported->return sent}
        val finished=if(run.state.isTerminal)run else kotlinx.coroutines.withTimeoutOrNull(120_000) {
            chatService.observe(run.requestId).first {it!=null && (it.state.isTerminal || it.state in setOf(RunState.AWAITING_APPROVAL,RunState.UNKNOWN_OUTCOME))}
        }
        return if(finished?.state==RunState.COMPLETED)Outcome.Success(finished.partialText)
        else Outcome.Unsupported("Summary is ${finished?.state ?: "still running"}. Open its saved Home conversation to review it; no request was resent.")
    }
    suspend fun testDirectCapability(id:ConnectionId,tools:Boolean):Outcome<CapabilitySnapshot> {
        val profile=settings.get(id) ?: return Outcome.Unsupported("Save this profile first")
        if(profile.mode!=ConnectionMode.DIRECT)return Outcome.Unsupported("Select a direct provider")
        if(home.activeRun()?.originConnectionId==id)return Outcome.Unsupported("Finish the active run before probing a capability")
        val target=adapter(profile,secrets,forceStreaming=!tools,forceTools=tools) as DirectProviderAdapter
        val result=if(tools)target.probeTools() else target.probeStreaming()
        if(result is Outcome.Success) {
            val old=verified[id]
            val observed=result.value.flags.filterValues {it.evidence==CapabilityEvidence.VERIFIED && it.available}
            val merged=result.value.copy(flags=old?.flags.orEmpty()+observed)
            activate(profile,merged)
            return Outcome.Success(merged)
        }
        return result
    }
    suspend fun listHermesSessions(id:ConnectionId):Outcome<List<HermesSession>> {
        val profile=settings.get(id) ?: return Outcome.Unsupported("Saved profile unavailable")
        if(profile.mode!=ConnectionMode.HERMES)return Outcome.Unsupported("Select a Hermes profile")
        return when(val result=HermesSessionAdapter(profile,transport,secrets).list()) {
            is Outcome.Success->Outcome.Success(result.value.sessions)
            is Outcome.Failure->result
            is Outcome.Unsupported->result
        }
    }
    suspend fun importHermesHistory(id:ConnectionId,sessionId:String):Outcome<ConversationId> {
        val profile=settings.get(id) ?: return Outcome.Unsupported("Saved profile unavailable")
        if(profile.mode!=ConnectionMode.HERMES)return Outcome.Unsupported("Select a Hermes profile")
        val sessions=HermesSessionAdapter(profile,transport,secrets)
        val hash=MessageDigest.getInstance("SHA-256").digest("${sessions.nodeId.value}|${profile.endpointIdentity.remoteProfile}|$sessionId".toByteArray()).joinToString(""){"%02x".format(it)}
        val localId=ConversationId("hermes-history-$hash")
        val mapping=sessions.newMapping(localId).copy(remoteSessionId=sessionId)
        val messages=mutableListOf<HermesHistoryMessage>();var offset=0
        val budget=HermesHistoryProjection.Budget()
        while(true) {
            when(val page=sessions.history(mapping,offset)) {
                is Outcome.Success->{
                    if(!budget.acceptPage(page.value.returned))return Outcome.Unsupported("History exceeds this import's raw-row or page limit. Import a shorter session.")
                    if(page.value.resolvedSessionId!=sessionId)return Outcome.Unsupported("This session was compacted or branched. Select its current authoritative session before importing.")
                    messages+=page.value.messages
                    if(messages.size>2000 || messages.sumOf {it.text.length}>2_000_000)return Outcome.Unsupported("History exceeds this import's safe bound. Import a shorter session.")
                    if(!page.value.mayHaveMore)break
                    offset+=page.value.returned
                }
                is Outcome.Failure->return page
                is Outcome.Unsupported->return page
            }
        }
        val existing=home.getConversation(localId)
        if(existing!=null && !existing.readOnly)return Outcome.Unsupported("The local import identity conflicts with an editable conversation")
        val conversation=existing ?: Conversation(localId,"Hermes history · ${sessionId.take(80)}",connectionId=id,readOnly=true)
        if(existing==null && home.saveConversation(conversation,0) !is WriteResult.Saved)return Outcome.Failure(AppError("history","import","LOCAL_STORAGE_FAILED","Could not create the local history projection"))
        if(home.saveSessionMapping(mapping) !is WriteResult.Saved)return Outcome.Failure(AppError("history","import","MAPPING_FAILED","History authority could not be saved"))
        val existingMessages=home.observeMessages(localId).first().associateBy {it.id}
        messages.forEachIndexed { index,message ->
            val messageId=HermesHistoryProjection.messageId(localId,sessions.nodeId,message.remoteSessionId,message.remoteId)
            val projected=Message(messageId,localId,message.role,message.text,message.timestampEpochMillis ?: index.toLong())
            existingMessages[HermesHistoryProjection.legacyMessageId(sessions.nodeId,message.remoteSessionId,message.remoteId)]?.let { legacy->
                if(!HermesHistoryProjection.isSameMessage(legacy.copy(id=projected.id),projected))return Outcome.Failure(AppError("history","import","HISTORY_CONFLICT","This remote message differs from the saved projection. Existing text was preserved"))
                return@forEachIndexed // Preserve older same-conversation IDs without duplicating their content.
            }
            when(val saved=home.appendMessage(projected)) {
                is WriteResult.Saved->Unit
                is WriteResult.Conflict->if(!HermesHistoryProjection.isSameMessage(saved.current,projected))return Outcome.Failure(AppError("history","import","HISTORY_CONFLICT","This remote message differs from the saved projection. The existing text was preserved; review the conflict before importing again"))
                else->return Outcome.Failure(AppError("history","import","LOCAL_STORAGE_FAILED","Import paused. Repeating import resumes stable message IDs without executing tools"))
            }
        }
        home.setActive(localId)
        return Outcome.Success(localId)
    }
    suspend fun remove(profile:ConnectionProfile):Outcome<Unit> {
        if(home.activeRun()?.originConnectionId==profile.id)return Outcome.Unsupported("Resolve the active or unknown run before removing its original connection")
        val result=settings.delete(profile.id)
        if(result !is WriteResult.Saved)return Outcome.Failure(AppError("settings","remove_connection","SAVE_FAILED","The profile could not be removed"))
        profile.secretRef?.let { secrets.delete(it) };gateways.remove(profile.id);verified.remove(profile.id);health.update { it-profile.id }
        if(settings.observeActiveConnection().first()==profile.id)settings.selectConnection(null)
        return Outcome.Success(Unit)
    }
}
