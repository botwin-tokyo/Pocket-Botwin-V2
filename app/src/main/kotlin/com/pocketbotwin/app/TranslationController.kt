package com.pocketbotwin.app

import android.content.Context
import android.util.AtomicFile
import com.pocketbotwin.core.contracts.SecretStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

@Serializable data class TranslationResult(val digest:String="",val source:String="Chinese",val target:String="English",val extracted:String="",val translated:String="")
data class TranslationState(val ready:Boolean=false,val busy:Boolean=true,val status:String="",val error:String?=null,val result:TranslationResult=TranslationResult())
/** Application-owned requests survive page navigation; saved output is bound to image bytes. */
class TranslationController(context:Context,secrets:SecretStore,private val api:LocalTranslationApi=ServiceAddresses(context).translationApi(secrets)) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val disk=AtomicFile(File(context.noBackupFilesDir,"translation/result.json").also {it.parentFile?.mkdirs()})
    private val mutable=MutableStateFlow(TranslationState())
    val state=mutable.asStateFlow()
    private var job:Job?=null
    init { job=scope.launch {
        val saved=withContext(Dispatchers.IO){runCatching {Json.decodeFromString<TranslationResult>(disk.openRead().bufferedReader().use {it.readText()})}.getOrDefault(TranslationResult())}
        mutable.value=mutable.value.copy(ready=api.configured(),result=saved,busy=false)
    } }
    fun close(){scope.cancel()}
    fun cancel(){job?.cancel();mutable.value=mutable.value.copy(status="Cancelled. You can retry.")}
    fun invalidate(){cancel();mutable.value=mutable.value.copy(result=TranslationResult(),status="",error=null);disk.delete()}
    fun configure(ocr:String,translation:String)=launch {api.configure(ocr,translation);mutable.value=mutable.value.copy(ready=true,status="Model keys saved securely")}
    fun checkHealth()=launch {mutable.value=mutable.value.copy(status=api.health())}
    fun translate(file:File,source:String,target:String)=launch {
        val bytes=withContext(Dispatchers.IO){file.readBytes()}
        val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val previous=mutable.value.result
        val extracted=if(previous.digest==digest && previous.extracted.isNotBlank())previous.extracted else {
            mutable.value=mutable.value.copy(status="Reading image with OCR...")
            api.ocr(bytes).text
        }
        mutable.value=mutable.value.copy(result=TranslationResult(digest,source,target,extracted),status="Translating text...")
        save()
        val translated=api.translate(extracted,source,target).text
        mutable.value=mutable.value.copy(result=mutable.value.result.copy(translated=translated),status="Translation complete")
        save()
    }
    private suspend fun save()=withContext(Dispatchers.IO){
        val text=Json.encodeToString(TranslationResult.serializer(),mutable.value.result)
        val output=disk.startWrite()
        try {output.write(text.toByteArray());disk.finishWrite(output)}catch(t:Throwable){disk.failWrite(output);throw t}
    }
    private fun launch(action:suspend ()->Unit) {
        if(mutable.value.busy)return
        job=scope.launch {
            mutable.value=mutable.value.copy(busy=true,error=null)
            try {action()}catch(c:CancellationException){throw c}
            catch(e:Exception){mutable.value=mutable.value.copy(error=(e as? TranslationFailure)?.userMessage ?: "Could not reach the models or save the result. Check your connection and retry.")}
            finally {mutable.value=mutable.value.copy(busy=false)}
        }
    }
}
