package com.pocketbotwin.adapter.v2

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpTransport
import kotlinx.serialization.json.*

/** Recorded audio only. No generation, output writes or remote filesystem operations. */
class V2IngestAdapter(connection: V2ScheduleConnection, transport: HttpTransport, secrets: SecretStore) {
    private val client=V2DispatchClient(connection,transport,secrets,PROTOCOL,"local-ingest",
        setOf("capabilities","getJob","requestStatus"),setOf("beginUpload","uploadChunk","finishUpload","createJobs"),4_000_000)
    suspend fun dispatch(operation:String,payload:JsonObject=buildJsonObject {},key:String?=null)=client.dispatch(operation,payload,key)
    companion object {
        const val PROTOCOL="agent-v2-local-ingest-v1"
        fun job(value:JsonElement,expected:String):IngestResult {
            val row=value.jsonObject; require(row.getValue("id").jsonPrimitive.content==expected)
            val status=row.getValue("acquisition").jsonObject.getValue("transcribing").jsonObject.getValue("status").jsonPrimitive.content
            val revision=row["currentRevisionId"]?.jsonPrimitive?.contentOrNull
            val current=row.getValue("revisions").jsonArray.firstOrNull {it.jsonObject["id"]?.jsonPrimitive?.contentOrNull==revision}
            val text=current?.jsonObject?.get("segments")?.jsonArray?.joinToString("\n") {it.jsonObject.getValue("text").jsonPrimitive.content}.orEmpty()
            require(text.length<=100_000)
            return IngestResult(status,text)
        }
    }
}
data class IngestResult(val status:String,val text:String)
