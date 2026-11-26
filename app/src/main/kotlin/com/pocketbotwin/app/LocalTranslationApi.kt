package com.pocketbotwin.app

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.util.UUID

class TranslationFailure(val userMessage:String):Exception(userMessage)
data class ModelText(val text:String,val model:String)

/** Fixed node contracts. Credentials are bound separately and never cross node origins. */
class LocalTranslationApi(private val secrets:SecretStore,private val ocrOrigin:String,private val translationOrigin:String,private val transport:HttpTransport=SafeHttpTransport(),
    private val ocrRef:String="translation-ocr", private val translationRef:String="translation-text") {
    companion object {
        val LANGUAGES=setOf("Chinese","English","Japanese","Korean","Spanish","French","German")
    }
    private fun binding(origin:String, ref:String, protocol:String):CredentialBinding {
        val endpoint = EndpointPolicy.validate(origin).valueOrNull()
            ?: throw TranslationFailure("Enter both service URLs in Settings.")
        return CredentialBinding(SecretRef(ref), protocol, endpoint)
    }
    private val ocrBinding get() = binding(ocrOrigin, ocrRef, "got-ocr2-v1")
    private val translateBinding get() = binding(translationOrigin, translationRef, "hymt2-v1")
    suspend fun configured():Boolean {
        if (ocrOrigin.isBlank() || translationOrigin.isBlank()) return false
        for(binding in listOf(ocrBinding,translateBinding)) {
            val material=(secrets.read(binding) as? Outcome.Success)?.value ?: return false
            material.close()
        }
        return true
    }
    suspend fun configure(ocrKey:String,translationKey:String) {
        for((binding,key) in listOf(ocrBinding to ocrKey,translateBinding to translationKey)) {
            if(key.isBlank()) {
                ((secrets.read(binding) as? Outcome.Success)?.value ?: throw TranslationFailure("Enter both model API keys.")).close()
            } else {
                if(key.length !in 16..8192 || key.any {it.code !in 33..126})throw TranslationFailure("Enter valid model API keys.")
                SecretMaterial(key.toByteArray(Charsets.US_ASCII)).use {
                    if(secrets.store(binding,it) !is Outcome.Success)throw TranslationFailure("The model key could not be saved securely.")
                }
            }
        }
    }
    suspend fun health():String {
        for((binding,stage) in listOf(ocrBinding to "OCR", translateBinding to "Translation")) {
            val response=transport.execute(HttpRequest(binding.endpoint.origin + binding.endpoint.pathScope.trimEnd('/') + "/health",headers=mapOf("User-Agent" to "PocketBotwin/1.0"),timeoutMillis=20_000,maxResponseBytes=16_384))
            val data=response(response,stage)
            if(data["status"]?.jsonPrimitive?.contentOrNull!="ok")throw TranslationFailure("A model is warming up. Try again shortly.")
        }
        return "Both models are ready"
    }
    suspend fun ocr(image:ByteArray):ModelText {
        if(image.isEmpty() || image.size>20*1024*1024)throw TranslationFailure("Choose an image smaller than 20 MB.")
        val boundary="PocketBotwin-"+UUID.randomUUID()
        val body=ByteArrayOutputStream().apply {
            fun text(value:String){write(value.toByteArray(Charsets.UTF_8))}
            text("--$boundary\r\nContent-Disposition: form-data; name=\"image\"; filename=\"source.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n")
            write(image);text("\r\n")
            for((name,value) in mapOf("format" to "false","crop_to_patches" to "false","max_patches" to "3","max_new_tokens" to "4096"))
                text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
            text("--$boundary--\r\n")
        }.toByteArray()
        val data=post(ocrBinding,"/ocr",body,"multipart/form-data; boundary=$boundary","OCR")
        val text=data["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if(text.isBlank())throw TranslationFailure("No text was found. Try a clearer photo or a tighter crop.")
        if(text.length>20_000)throw TranslationFailure("Extracted text is too long. Crop a smaller section and try again.")
        return ModelText(text,data["model"]?.jsonPrimitive?.contentOrNull ?: "GOT-OCR 2.0")
    }
    suspend fun translate(text:String,source:String,target:String):ModelText {
        if(text.isBlank() || text.length>20_000)throw TranslationFailure("Text must contain 1 to 20,000 characters.")
        require(source in LANGUAGES || source=="Auto detect")
        require(target in LANGUAGES)
        val body=buildJsonObject {
            put("text",text)
            if(source!="Auto detect")put("source_lang",source)
            put("target_lang",target);put("max_new_tokens",4096)
        }.toString().toByteArray(Charsets.UTF_8)
        val data=post(translateBinding,"/translate",body,"application/json","Translation")
        val result=data["translation"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if(result.isBlank())throw TranslationFailure("The translation model returned no text. Try again.")
        return ModelText(result,data["model"]?.jsonPrimitive?.contentOrNull ?: "Hy-MT2-1.8B")
    }
    private suspend fun post(binding:CredentialBinding,path:String,body:ByteArray,contentType:String,stage:String):JsonObject {
        val url=binding.endpoint.origin + binding.endpoint.pathScope.trimEnd('/') + path
        check(CredentialBindingValidator.mayUse(binding,binding.protocol,url,null))
        val material=(secrets.read(binding) as? Outcome.Success)?.value ?: throw TranslationFailure("Configure the $stage API key in Model connection.")
        return material.use { key ->
            response(transport.execute(HttpRequest(url,"POST",mapOf("Content-Type" to contentType,"User-Agent" to "PocketBotwin/1.0","X-API-Key" to key.bytes.toString(Charsets.US_ASCII)),body,120_000,1_000_000)),stage)
        }
    }
    private fun response(response:HttpResponse,stage:String):JsonObject {
        if(response.status !in 200..299)throw TranslationFailure(when(response.status) {
            401,403 -> "$stage access was denied. Check its API key and service access."
            413 -> "$stage input is too large. Crop a smaller section."
            429 -> "$stage is busy. Please wait and retry."
            502,503,504,524 -> "$stage is unavailable or warming up. Please wait and retry."
            else -> "$stage request failed (HTTP ${response.status}). Try again."
        })
        return try {Json.parseToJsonElement(response.text()).jsonObject}
        catch(c:CancellationException){throw c}catch(_:Exception){throw TranslationFailure("$stage returned an unreadable response. Try again.")}
    }
}
