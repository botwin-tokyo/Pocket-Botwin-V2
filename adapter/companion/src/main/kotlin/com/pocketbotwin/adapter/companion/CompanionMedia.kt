package com.pocketbotwin.adapter.companion

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpTransport
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.util.Base64

data class CompanionImage(val name:String,val mime:String,val bytes:ByteArray,val sha256:String)
fun interface CompanionImageSource { suspend fun read(id:AttachmentId):Outcome<CompanionImage> }

class CompanionMedia(profile:ConnectionProfile,transport:HttpTransport,secrets:SecretStore) {
    private val wire=CompanionWire(profile,transport,secrets)
    suspend fun upload(image:CompanionImage):Outcome<String> {
        if(!valid(image))return Outcome.Unsupported("Choose a PNG, JPEG, GIF or WebP image up to 4 MiB; its saved content must be unchanged.")
        val result=wire.request("upload_image","/api/media","POST",buildJsonObject {
            put("name",image.name.take(120).ifBlank {"image"})
            put("data_url","data:${image.mime};base64,"+Base64.getEncoder().encodeToString(image.bytes))
        })
        if(result !is Outcome.Success)return result.castFailure()
        if(result.value.status!=201)return httpFailure("upload_image",result.value.status)
        return decode("upload_image") {
            val row=result.value.json(); val id=row.string("id")
            require(id==image.sha256 && row.string("mime")==image.mime && row.getValue("size").jsonPrimitive.long==image.bytes.size.toLong())
            id // Server URL is deliberately not used for authenticated requests.
        }
    }
    suspend fun download(id:String):Outcome<CompanionImage> {
        if(!id.matches(Regex("[0-9a-f]{64}")))return Outcome.Unsupported("Invalid image identity")
        val info=wire.request("image_info","/api/media/$id/info")
        if(info !is Outcome.Success)return info.castFailure()
        if(info.value.status!=200)return httpFailure("image_info",info.value.status)
        val metadata=decode("image_info") {val row=info.value.json();require(row.string("id")==id);val mime=row.string("mime");val size=row.getValue("size").jsonPrimitive.long;require(mime in MIME_TYPES && size in 1..MAX_BYTES.toLong());Triple(row.string("name").take(255),mime,size)}
        if(metadata !is Outcome.Success)return metadata.castFailure()
        val bytes=wire.request("image_read","/api/media/$id",maxBytes=MAX_BYTES)
        if(bytes !is Outcome.Success)return bytes.castFailure()
        if(bytes.value.status!=200)return httpFailure("image_read",bytes.value.status)
        return decode("image_read") {
            CompanionImage(metadata.value.first,metadata.value.second,bytes.value.body,id).also {require(it.bytes.size.toLong()==metadata.value.third && valid(it))}
        }
    }
    companion object {
        val MIME_TYPES=setOf("image/png","image/jpeg","image/gif","image/webp")
        const val MAX_BYTES=4*1024*1024
        fun valid(image:CompanionImage):Boolean = image.mime in MIME_TYPES && image.bytes.size in 1..MAX_BYTES &&
            image.sha256.matches(Regex("[0-9a-f]{64}")) && MessageDigest.getInstance("SHA-256").digest(image.bytes).joinToString(""){"%02x".format(it)}==image.sha256
    }
}
