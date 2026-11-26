package com.pocketbotwin.adapter.healthserver

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

@Serializable data class HealthServerConnection(val origin:String, val namespace:String, val deviceId:String, val secretRef:SecretRef) {
    fun validate() {
        val u=origin.toHttpUrl()
        require(u.isHttps && u.username.isEmpty() && u.password.isEmpty() && u.encodedPath=="/" && u.query==null && u.fragment==null)
        require(origin==u.toString().trimEnd('/'))
        require(namespace.isNotBlank() && namespace.length<=200 && namespace.none {it.code<32})
        require(deviceId.isNotBlank())
    }
    fun binding()=CredentialBinding(secretRef,HealthServerClient.PROTOCOL,EndpointIdentity(origin,"/api/v1/ingestion"))
}
@Serializable data class ServerConfiguration(val device_id:String,val schedule:String,val timezone:String,
    val command_ids:List<String> = emptyList(),val source_capabilities:JsonObject=JsonObject(emptyMap()),val ingestion_ready:Boolean=false)
@Serializable data class ServerIntake(val batch_id:String,val state:String,val receipt_url:String?=null)
@Serializable data class ServerItemReceipt(val ordinal:Int,val outcome:String,val reason:String?=null,
    val record_id:String?=null,val revision_id:String?=null)
@Serializable data class ServerReceipt(val batch_id:String,val state:String,val items:List<ServerItemReceipt> = emptyList(),
    val durably_retained:Boolean=false,val clinical_acceptance:Boolean=false)
@Serializable data class ServerAsset(val id:String,val state:String)
class HealthServerFailure(val status:Int,val code:String,val retryAt:Long=0):Exception("Health server: $status $code") {
    val retryable get()=status==0 || status==429 || status>=500
}
data class HealthHttpResponse(val status:Int,val bytes:ByteArray,val retryAfter:String?=null)
fun interface HealthHttp { suspend fun execute(url:String,key:String,body:ByteArray?,contentType:String,headers:Map<String,String>):HealthHttpResponse }
class OkHealthHttp:HealthHttp {
    private val client=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(20,TimeUnit.SECONDS).readTimeout(30,TimeUnit.SECONDS).callTimeout(60,TimeUnit.SECONDS).build()
    override suspend fun execute(url:String,key:String,body:ByteArray?,contentType:String,headers:Map<String,String>) = withContext(Dispatchers.IO) {
        val request=Request.Builder().url(url).header("X-API-Key",key).header("User-Agent","PocketBotwin/health-sync-1")
            .header("Accept","application/json").header("Cache-Control","no-store")
        headers.forEach { (k,v)->request.header(k,v) }
        if(body!=null)request.post(body.toRequestBody(contentType.toMediaType()))
        val call=client.newCall(request.build())
        val completion=currentCoroutineContext()[Job]?.invokeOnCompletion {if(it!=null)call.cancel()}
        try {call.execute().use { response ->
            val bytes=response.body?.byteStream()?.use { input ->
                val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                while(true){val n=input.read(buffer);if(n<0)break;require(output.size()+n<=2*1024*1024){"Response too large"};output.write(buffer,0,n)}
                output.toByteArray()
            } ?: ByteArray(0)
            HealthHttpResponse(response.code,bytes,response.header("Retry-After"))
        }} finally {completion?.dispose()}
    }
}
class HealthServerClient(private val connection:HealthServerConnection,private val secrets:SecretStore,
    private val http:HealthHttp=OkHealthHttp(),private val now:()->Long=System::currentTimeMillis) {
    companion object {
        const val PROTOCOL="pb-health-export-1"
        const val ROOT="/api/v1/ingestion"
        val json=Json {ignoreUnknownKeys=true;encodeDefaults=true}
        fun safeReceipt(origin:String,receipt:String,batch:String):String {
            val expected="$origin$ROOT/batches/${uuid(batch)}"
            val actual=origin.toHttpUrl().resolve(receipt)?.toString()
            require(actual==expected){"Unexpected receipt location"};return expected
        }
        fun uuid(value:String):String {require(value.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")));return value}
    }
    init {connection.validate()}
    private suspend fun request(path:String,body:ByteArray?=null,type:String="application/json",headers:Map<String,String> = emptyMap()):String {
        val material=(secrets.read(connection.binding()) as? Outcome.Success)?.value ?: throw HealthServerFailure(401,"credential_unavailable")
        val response=try {material.use {
            val key=it.bytes.toString(Charsets.UTF_8);require(key.isNotBlank() && key.length<=8192 && key.all {c->c.code in 33..126})
            http.execute(connection.origin+ROOT+path,key,body,type,headers)
        }}catch(c:CancellationException){throw c}catch(_:java.io.IOException){throw HealthServerFailure(0,"network_unavailable")}
        try {
            if(response.status !in 200..299) {
                val code=runCatching {val o=json.parseToJsonElement(response.bytes.decodeToString()).jsonObject
                    (o["error"] as? JsonObject)?.get("code")?.jsonPrimitive?.content ?: o["code"]?.jsonPrimitive?.content}.getOrNull()
                    ?.takeIf {it.matches(Regex("[A-Za-z0-9_.-]{1,100}"))} ?: "http_error"
                val delay=response.retryAfter?.toLongOrNull()?.coerceIn(0,604800)?.times(1000)
                    ?: runCatching {ZonedDateTime.parse(response.retryAfter,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()-now()}.getOrNull() ?: 0
                throw HealthServerFailure(response.status,code,if(delay>0)now()+delay else 0)
            }
            return response.bytes.decodeToString()
        } finally {response.bytes.fill(0)}
    }
    suspend fun config():ServerConfiguration=json.decodeFromString<ServerConfiguration>(request("/config")).also {
        require(it.device_id==connection.deviceId){"Health device identity mismatch"}
        require(it.schedule=="00:00" && it.timezone=="UTC"){"Unsupported server schedule"}
    }
    suspend fun submit(batch:String,bytes:ByteArray):ServerIntake {
        require(bytes.size in 1..5*1024*1024)
        return json.decodeFromString<ServerIntake>(request("/batches",bytes)).also {
            require(it.batch_id==uuid(batch));it.receipt_url?.let {url->safeReceipt(connection.origin,url,batch)}
        }
    }
    suspend fun receipt(batch:String):ServerReceipt=json.decodeFromString<ServerReceipt>(request("/batches/${uuid(batch)}")).also {require(it.batch_id==batch)}
    suspend fun ack(command:String,state:String) {
        require(state in setOf("syncing","completed","failed","device_unavailable"))
        request("/commands/${uuid(command)}/ack",buildJsonObject {put("state",state)}.toString().toByteArray())
    }
    suspend fun asset(record:String,kind:String,type:String,bytes:ByteArray):ServerAsset {
        require(bytes.size in 1..25*1024*1024 && record.length in 1..200 && record.none {it.code<32})
        return json.decodeFromString<ServerAsset>(request("/assets",bytes,type,mapOf("X-Source-Namespace" to connection.namespace,"X-Source-Record-ID" to record,"X-Source-Kind" to kind))).also {require(it.state=="ready")}
    }
}
