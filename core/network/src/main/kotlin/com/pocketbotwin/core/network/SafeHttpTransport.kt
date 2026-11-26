package com.pocketbotwin.core.network

import com.pocketbotwin.core.model.EndpointPolicy
import com.pocketbotwin.core.model.ValidationResult
import java.io.ByteArrayOutputStream
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*

data class HttpRequest(val url:String,val method:String="GET",val headers:Map<String,String> = emptyMap(),val body:ByteArray?=null,val timeoutMillis:Int=30_000,val maxResponseBytes:Int=2_000_000,
    /** Fixed protocol metadata only; the credential binding remains the query-free URL. */
    val queryParameters:Map<String,String> = emptyMap(),val allowNotModified:Boolean=false) {
    override fun toString()="HttpRequest(method=$method, [destination and payload redacted])"
}
data class HttpResponse(val status:Int,val headers:Map<String,List<String>>,val body:ByteArray) {
    fun text():String=body.toString(Charsets.UTF_8)
    override fun toString()="HttpResponse(status=$status, bytes=${body.size})"
}
fun interface HttpTransport { suspend fun execute(request:HttpRequest):HttpResponse }
interface StreamingHttpTransport:HttpTransport { fun stream(request:HttpRequest):Flow<HttpStreamEvent> }
sealed interface HttpStreamEvent {
    data class Headers(val status:Int,val headers:Map<String,List<String>>):HttpStreamEvent { override fun toString()="HttpStreamEvent.Headers(status=$status)" }
    class Bytes(val data:ByteArray):HttpStreamEvent { override fun toString()="HttpStreamEvent.Bytes(${data.size})" }
}
class TransportException(val safeCode:String):Exception(safeCode)
/** No redirects, cookies, logging, trust overrides or provider-specific state. System TLS/hostname verification is retained. */
class SafeHttpTransport internal constructor(private val openConnection:(URL)->HttpsURLConnection):StreamingHttpTransport {
    constructor():this({ it.openConnection() as HttpsURLConnection })
    override suspend fun execute(request:HttpRequest):HttpResponse {
        var status=0;var headers:Map<String,List<String>> = emptyMap();val body=ByteArrayOutputStream()
        stream(request).collect { when(it) { is HttpStreamEvent.Headers->{status=it.status;headers=it.headers}; is HttpStreamEvent.Bytes->body.write(it.data) } }
        return HttpResponse(status,headers,body.toByteArray())
    }
    override fun stream(request:HttpRequest):Flow<HttpStreamEvent> = channelFlow {
        val url=SafeRequestPolicy.url(request)
        val connection=openConnection(URL(url))
        val reader=launch(Dispatchers.IO) {
            try {
                connection.instanceFollowRedirects=false
                connection.requestMethod=request.method
                connection.connectTimeout=request.timeoutMillis.coerceIn(1_000,120_000)
                connection.readTimeout=request.timeoutMillis.coerceIn(1_000,120_000)
                connection.useCaches=false
                request.headers.forEach { (name,value)->connection.setRequestProperty(name,value) }
                ensureActive()
                request.body?.let { body->connection.doOutput=true;connection.setFixedLengthStreamingMode(body.size);connection.outputStream.use { output->var offset=0;while(offset<body.size){ensureActive();val n=minOf(8192,body.size-offset);output.write(body,offset,n);offset+=n} } }
                ensureActive()
                val status=connection.responseCode
                if(status in 300..399 && !(status==304 && request.allowNotModified))throw TransportException("REDIRECT_REJECTED")
                send(HttpStreamEvent.Headers(status,connection.headerFields.entries.mapNotNull {entry->val name:String?=entry.key;if(name==null)null else name to entry.value}.toMap()))
                var total=0L
                (if(status<400)connection.inputStream else connection.errorStream)?.use { input->
                    val buffer=ByteArray(8192)
                    while(true) {
                        ensureActive();val n=input.read(buffer);if(n<0)break
                        total+=n;if(total>request.maxResponseBytes)throw TransportException("RESPONSE_TOO_LARGE")
                        send(HttpStreamEvent.Bytes(buffer.copyOf(n)))
                    }
                }
                close()
            } catch(cancelled:CancellationException) { close(cancelled);throw cancelled }
              catch(error:Exception) { close(error) }
            finally { connection.disconnect() }
        }
        // Cancellation closes a blocking socket immediately instead of waiting for read timeout.
        awaitClose { connection.disconnect();reader.cancel() }
    }.buffer(4)
}
object SafeRequestPolicy {
    private val queryKeys=setOf("limit","offset","order","include_compacted","inline_images","include_children","cursor","output_format","optimize_streaming_latency","download","deliveries_offset","sources_offset","messages_done","deliveries_done")
    fun url(request:HttpRequest):String {
        require(EndpointPolicy.validate(request.url) is ValidationResult.Valid) { "HTTPS endpoint required" }
        require(request.method in setOf("GET","POST","PUT","PATCH","DELETE","HEAD")) { "Unsupported method" }
        require(request.body==null || request.body.size<=24*1024*1024) { "Request too large" }
        require(request.maxResponseBytes in 1..64*1024*1024) { "Invalid response limit" }
        require(request.headers.size<=32) { "Too many headers" }
        request.headers.forEach { (name,value)->require(name.matches(Regex("[A-Za-z0-9-]+")) && value.length<=16_384 && value.none { it=='\r' || it=='\n' || it=='\u0000' }) { "Invalid header" } }
        require(request.headers.keys.none { it.equals("Host",true) || it.equals("Cookie",true) || it.equals("Proxy-Authorization",true) }) { "Unsafe header" }
        require(request.queryParameters.keys.all { it in queryKeys }) { "Unsupported query parameter" }
        require(request.queryParameters.values.all { it.length<=2048 && it.none(Char::isISOControl) }) { "Invalid query parameter" }
        return request.url+if(request.queryParameters.isEmpty())"" else request.queryParameters.entries.joinToString("&","?") { URLEncoder.encode(it.key,"UTF-8")+"="+URLEncoder.encode(it.value,"UTF-8") }
    }
}
/** SSE framing; callers cap individual frames and never treat event text as executable actions. */
data class SseFrame(val event:String?,val id:String?,val data:String)
class SseDecoder(private val maxFrameCharacters:Int=262_144) {
    private var event:String?=null;private var id:String?=null;private val data=StringBuilder()
    fun line(line:String):SseFrame? {
        require(line.length+data.length<=maxFrameCharacters) { "SSE frame exceeds limit" }
        if(line.isEmpty()) {
            val result=if(data.isNotEmpty())SseFrame(event,id,data.toString().removeSuffix("\n")) else null
            event=null;id=null;data.clear();return result
        }
        if(line.startsWith(':'))return null
        val key=line.substringBefore(':');val value=line.substringAfter(':',"").removePrefix(" ")
        when(key) { "event"->event=value;"id"->if(!value.contains('\u0000'))id=value;"data"->data.append(value).append('\n') }
        return null
    }
}
