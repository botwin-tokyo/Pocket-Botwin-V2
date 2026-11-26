package com.pocketbotwin.app

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Private durable mutation intents. Never contains credentials. */
class DotsJournal(private val directory:File) {
    private fun file(key:String)=File(directory,UUID.nameUUIDFromBytes(key.toByteArray()).toString()+".json")
    @Synchronized fun read(key:String):JsonObject? = file(key).takeIf {it.exists()}?.let {Json.parseToJsonElement(it.readText()).jsonObject}
    @Synchronized fun write(key:String,value:JsonObject) {
        directory.mkdirs();val target=file(key);val temp=File(directory,target.name+".tmp")
        FileOutputStream(temp).use {it.write(value.toString().toByteArray());it.fd.sync()}
        Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
    }
}

/** Dots API v1 is asynchronous polling, not OpenAI chat completions. */
class DotsGateway(private val profile:ConnectionProfile,private val transport:HttpTransport,private val secrets:SecretStore,private val journal:DotsJournal):AiGateway {
    companion object {const val PROTOCOL="agent-dots-v1"}
    private val dot get()=safe(profile.endpointIdentity.remoteProfile ?: error("Dot ID required"))
    private val base get()=profile.endpointIdentity.origin.trimEnd('/')+profile.endpointIdentity.pathScope.trimEnd('/')
    private val node get()=NodeId("dots-"+UUID.nameUUIDFromBytes(base.toByteArray()))
    private fun key(value:String)=profile.id.value+":"+value
    private fun safe(value:String):String {require(value.matches(Regex("[A-Za-z0-9_-]{1,200}")));return value}
    private fun JsonObject.string(name:String)=getValue(name).jsonPrimitive.content
    private fun failure(code:String,message:String)=Outcome.Failure(AppError("dots","chat",code,message,retryable=true,remediation=Remediation.RECONCILE))
    private class WireFailure(val code:String,val messageSafe:String):Exception()
    private suspend fun <T> guard(block:suspend ()->T):Outcome<T> = try {Outcome.Success(block())}catch(c:CancellationException){throw c}catch(e:WireFailure){failure(e.code,e.messageSafe)}catch(_:Exception){failure("DOTS_UNCONFIRMED","Dots could not confirm this operation. Check the original conversation; no message was automatically resent.")}
    private suspend fun request(path:String,body:JsonObject?=null,cursor:String?=null):JsonObject {
        require(profile.mode==ConnectionMode.DOTS && profile.modelConfig.protocol==PROTOCOL)
        val ref=profile.secretRef ?: throw WireFailure("KEY_REQUIRED","Configure the Dots credential.")
        val binding=CredentialBinding(ref,PROTOCOL,profile.endpointIdentity)
        val url=base+path
        require(CredentialBindingValidator.mayUse(binding,PROTOCOL,url,profile.endpointIdentity.remoteProfile))
        val material=(secrets.read(binding) as? Outcome.Success)?.value ?: throw WireFailure("KEY_UNAVAILABLE","The saved Dots key is unavailable.")
        val response=material.use {transport.execute(HttpRequest(url,if(body==null)"GET" else "POST",mapOf("Authorization" to "Bearer "+it.bytes.toString(Charsets.UTF_8),"Content-Type" to "application/json","User-Agent" to "PocketBotwin/1.0"),body?.toString()?.toByteArray(),100_000,2_000_000,if(cursor==null)emptyMap() else mapOf("cursor" to cursor)))}
        if(response.status !in 200..299)throw WireFailure(when(response.status){401,403->"AUTH_REJECTED";429->"RATE_LIMITED";400,413,415->"REQUEST_REJECTED";else->"DOTS_UNCONFIRMED"},when(response.status){401,403->"Dots denied access. Check the saved key and its scope.";429->"Dots is busy. Status checks will back off; do not resend.";409->"Dots reported a busy conversation or operation conflict. Inspect the original run.";else->"Dots request returned HTTP ${response.status}. Check the original run before retrying."})
        return Json.parseToJsonElement(response.text()).jsonObject
    }
    private suspend fun pages(path:String):List<JsonObject> {
        val rows=linkedMapOf<String,JsonObject>();val seen=mutableSetOf<String>();var cursor:String?=null
        repeat(100) {
            val page=request(path,cursor=cursor)
            for(item in page.getValue("items").jsonArray){val row=item.jsonObject;rows[row.string("id")]=row}
            require(rows.size<=5000 && rows.values.sumOf {it.toString().length}<=4_000_000)
            cursor=page["nextCursor"]?.jsonPrimitive?.contentOrNull
            if(cursor==null)return rows.values.toList()
            require(seen.add(cursor!!))
        }
        error("Page limit")
    }
    override suspend fun probe(profile:ConnectionProfile):Outcome<CapabilitySnapshot> = guard {
        require(profile==this.profile)
        val result=request("/dots/$dot");require(result.string("id")==dot)
        val caps=result.getValue("capabilities").jsonObject
        require(caps["chat"]?.jsonPrimitive?.booleanOrNull==true && result["archived"]?.jsonPrimitive?.booleanOrNull!=true)
        CapabilitySnapshot(profile.id,System.currentTimeMillis(),mapOf(Capability.TEXT to CapabilityFlag(true,CapabilityEvidence.VERIFIED),Capability.CANCELLATION to CapabilityFlag(caps["cancel"]?.jsonPrimitive?.booleanOrNull==true,CapabilityEvidence.VERIFIED)))
    }
    private fun belongs(mapping:SessionMapping)=mapping.connectionId==profile.id && mapping.nodeId==node && mapping.remoteProfile==dot
    override suspend fun prepareSession(turn:SubmitTurn,existing:SessionMapping?):Outcome<SessionMapping?> = guard {
        require(turn.connectionId==profile.id)
        if(turn.text.trim().length !in 1..16000 || turn.attachmentIds.isNotEmpty())throw WireFailure("REQUEST_REJECTED","Dots accepts text messages up to 16,000 characters; image uploads are not available.")
        if(existing!=null) {
            require(belongs(existing) && existing.localConversationId==turn.conversationId)
            val thread=request("/conversations/${safe(existing.remoteSessionId)}")
            require(thread.string("id")==existing.remoteSessionId && thread.string("dotId")==dot)
            existing
        } else {
            val k=key("session:"+turn.conversationId.value)
            val intent=withContext(Dispatchers.IO){journal.read(k) ?: buildJsonObject {put("operationId",UUID.randomUUID().toString());put("title","Pocket Botwin chat")}.also {journal.write(k,it)}}
            val thread=request("/dots/$dot/conversations",intent)
            require(thread.string("dotId")==dot)
            SessionMapping(turn.conversationId,profile.id,node,dot,safe(thread.string("id")))
        }
    }
    override suspend fun submit(turn:SubmitTurn,pending:RunRecord):Outcome<RunRecord> = guard {
        require(turn.connectionId==profile.id && pending.originConnectionId==profile.id && pending.submissionAttempted && pending.state==RunState.SUBMITTING)
        val mapping=pending.sessionMapping ?: error("Missing session");require(belongs(mapping))
        val path="/conversations/${safe(mapping.remoteSessionId)}/messages"
        val k=key("run:"+pending.requestId.value)
        val baseline=pages(path).map {it.string("id")}
        val body=buildJsonObject {put("operationId",pending.idempotencyKey);put("text",turn.text.trim())}
        val intent=buildJsonObject {put("path",path);put("body",body);put("baseline",JsonArray(baseline.map(::JsonPrimitive)))}
        withContext(Dispatchers.IO){require(journal.read(k)==null);journal.write(k,intent)}
        val accepted=request(path,body)
        require(accepted.string("threadId")==mapping.remoteSessionId)
        withContext(Dispatchers.IO){journal.write(k,JsonObject(intent+ ("runId" to JsonPrimitive(safe(accepted.string("id"))))))}
        // The acceptance body is not the assistant's answer, even if already completed.
        pending.copy(remoteRunId=RunId(safe(accepted.string("id"))),state=RunState.ACCEPTED,error=null,needsReconciliation=false)
    }
    override fun observe(run:RunRecord):Flow<RunEvent> = flow {delay(1000)} // Runtime performs status reads, with backoff, roughly every two seconds.
    override suspend fun reconcile(run:RunRecord):Outcome<RunRecord> = guard {
        require(run.originConnectionId==profile.id)
        val mapping=run.sessionMapping ?: error("Missing session");require(belongs(mapping))
        val intent=withContext(Dispatchers.IO){journal.read(key("run:"+run.requestId.value))}
        val id=run.remoteRunId?.value ?: intent?.get("runId")?.jsonPrimitive?.contentOrNull
        if(id==null)return@guard run.copy(state=RunState.UNKNOWN_OUTCOME,needsReconciliation=true,activity="Acceptance is uncertain. Inspect Dots on the source computer; this message has not been replayed.")
        val result=request("/runs/${safe(id)}")
        require(result.string("id")==id && result.string("threadId")==mapping.remoteSessionId)
        val state=when(result.string("state")){"accepted"->RunState.ACCEPTED;"running"->RunState.STREAMING;"waiting_approval"->RunState.AWAITING_APPROVAL;"completed"->RunState.COMPLETED;"failed"->RunState.FAILED;"cancelled"->RunState.STOPPED;else->RunState.UNKNOWN_OUTCOME}
        var answer=run.partialText
        if(state==RunState.COMPLETED) {
            require(intent!=null)
            val baseline=intent.getValue("baseline").jsonArray.map {it.jsonPrimitive.content}.toSet()
            val runs=request("/conversations/${safe(mapping.remoteSessionId)}/runs").getValue("items").jsonArray
            require(runs.none {it.jsonObject.getValue("createdAt").jsonPrimitive.long>result.getValue("createdAt").jsonPrimitive.long})
            val messages=pages("/conversations/${safe(mapping.remoteSessionId)}/messages")
            answer=messages.filter {it.string("id") !in baseline && it.string("role")=="assistant" && it["committed"]?.jsonPrimitive?.booleanOrNull==true}.joinToString("\n\n"){it.string("text")}
            if(answer.isBlank())return@guard run.copy(remoteRunId=RunId(id),state=RunState.RECONNECTING,needsReconciliation=true,activity="Waiting for committed Dots reply")
            require(answer.length<=ContractLimits.MAX_MESSAGE_CHARACTERS)
        }
        run.copy(remoteRunId=RunId(id),state=state,partialText=answer,needsReconciliation=state==RunState.UNKNOWN_OUTCOME,error=if(state==RunState.FAILED)AppError("dots","run","REMOTE_FAILED","Dots reported this run failed. Check the source computer for details.") else null,activity=when(state){RunState.AWAITING_APPROVAL->"Approval required on the Dots source computer";RunState.UNKNOWN_OUTCOME->"Dots reports an unknown outcome; inspect the source computer before sending again";else->null},updatedAtEpochMillis=System.currentTimeMillis())
    }
    suspend fun prepareStop(run:RunRecord):Outcome<Unit> = guard {
        require(run.originConnectionId==profile.id && run.remoteRunId!=null && run.sessionMapping?.let(::belongs)==true)
        val dot=request("/dots/$dot");require(dot.getValue("capabilities").jsonObject["cancel"]?.jsonPrimitive?.booleanOrNull==true)
    }
    override suspend fun requestStop(run:RunRecord):Outcome<Unit> = guard {
        require(run.stopAttempted && run.originConnectionId==profile.id && run.sessionMapping?.let(::belongs)==true)
        val operation=UUID.nameUUIDFromBytes((run.idempotencyKey+":cancel").toByteArray()).toString()
        request("/runs/${safe(run.remoteRunId!!.value)}/cancel",buildJsonObject {put("operationId",operation)});Unit
    }
    override suspend fun resolveApproval(run:RunRecord,decision:ApprovalDecision):Outcome<Unit> = Outcome.Unsupported("Approve this request on the Dots source computer.")
}
