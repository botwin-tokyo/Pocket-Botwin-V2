package com.pocketbotwin.adapter.companion

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpTransport
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable data class CompanionFile(val id:String,val name:String,val mime:String,val size:Long)
data class CompanionFilePage(val items:List<CompanionFile>,val next:Map<String,String>?,val scanned:Int,val unavailable:Int)
data class CompanionText(val text:String,val truncated:Boolean)
class CompanionFiles(profile:ConnectionProfile,transport:HttpTransport,secrets:SecretStore) {
    private val wire=CompanionWire(profile,transport,secrets)
    suspend fun list(session:String,cursor:Map<String,String>?=null):Outcome<CompanionFilePage> {
        require(cursor==null || cursor.all {(k,v)->(k in offsets && v.toLongOrNull()?.let {it in 0..10_000_000}==true) || (k in flags && v in setOf("true","false"))})
        val r=wire.request("files","/api/sessions/${safeId(session)}/files",queryParameters=cursor.orEmpty())
        if(r !is Outcome.Success)return r.castFailure()
        if(r.value.status!=200)return httpFailure("files",r.value.status)
        return decode("files") {
            val row=r.value.json();val items=row.getValue("items").jsonArray;require(items.size<=1000)
            val next=(row["next"] as? JsonObject)?.let {n->
                require(n.keys.all {it in offsets || it in flags})
                n.mapValues {(key,v)->if(key in offsets)v.jsonPrimitive.long.also {require(it in 0..10_000_000)}.toString() else v.jsonPrimitive.boolean.toString()}
            }
            require(next==null || next!=cursor)
            CompanionFilePage(items.map {parse(it.jsonObject)},next,row.getValue("scanned").jsonPrimitive.int.also {require(it>=0)},row.getValue("unavailable").jsonPrimitive.int.also {require(it>=0)})
        }
    }
    suspend fun info(id:String):Outcome<CompanionFile> {
        require(validId(id));val r=wire.request("file_info","/api/media/$id/info")
        if(r !is Outcome.Success)return r.castFailure()
        if(r.value.status!=200)return httpFailure("file_info",r.value.status)
        return decode("file_info") {parse(r.value.json()).also {require(it.id==id)}}
    }
    suspend fun download(file:CompanionFile):Outcome<ByteArray> {
        require(validId(file.id) && file.size in 0..MAX_BYTES.toLong())
        val checked=info(file.id);if(checked !is Outcome.Success)return checked.castFailure()
        if(checked.value.mime!=file.mime || checked.value.size!=file.size)return Outcome.Unsupported("The attachment changed. Refresh the file list.")
        val r=wire.request("file_download","/api/media/${file.id}",maxBytes=MAX_BYTES,queryParameters=mapOf("download" to "true"))
        if(r !is Outcome.Success)return r.castFailure()
        if(r.value.status!=200)return httpFailure("file_download",r.value.status)
        return decode("file_download") {r.value.body.also {require(it.size.toLong()==file.size && hash(it)==file.id)}}
    }
    suspend fun text(id:String):Outcome<CompanionText> {
        require(validId(id));val r=wire.request("file_text","/api/media/$id/text",maxBytes=2_000_000)
        if(r !is Outcome.Success)return r.castFailure()
        if(r.value.status!=200)return httpFailure("file_text",r.value.status)
        return decode("file_text") {val row=r.value.json();CompanionText(row.string("text").also {require(it.length<=262144)},row.getValue("truncated").jsonPrimitive.boolean)}
    }
    companion object {
        const val MAX_BYTES=10*1024*1024
        private val offsets=setOf("offset","deliveries_offset","sources_offset")
        private val flags=setOf("messages_done","deliveries_done")
        fun validId(id:String)=id.matches(Regex("[0-9a-f]{64}"))
        fun hash(bytes:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        fun safeName(name:String)=name.substringAfterLast('/').substringAfterLast('\\').filter {it>=' ' && it !in "<>:\"/\\|?*"}.take(180).trim().takeUnless {it.isBlank() || it in setOf(".","..")} ?: "attachment"
        private fun parse(row:JsonObject)=CompanionFile(row.string("id").also {require(validId(it))},safeName(row.string("name")),row.string("mime").also {require(it.matches(Regex("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+")))},row.getValue("size").jsonPrimitive.long.also {require(it in 0..MAX_BYTES.toLong())})
    }
}
