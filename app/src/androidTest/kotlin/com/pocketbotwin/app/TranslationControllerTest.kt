package com.pocketbotwin.app

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class TranslationControllerTest {
    private class Secrets:SecretStore {
        override suspend fun store(binding:CredentialBinding,material:SecretMaterial):Outcome<Unit> = Outcome.Success(Unit)
        override suspend fun read(binding:CredentialBinding):Outcome<SecretMaterial> = Outcome.Success(SecretMaterial("synthetic-test-key-only".toByteArray()))
        override suspend fun delete(ref:SecretRef):Outcome<Unit> = Outcome.Success(Unit)
    }
    private suspend fun idle(controller:TranslationController){withTimeout(10000){while(controller.state.value.busy)delay(20)}}
    @Test fun retryCachesOcrPersistsAndInvalidates()=runBlocking {
        val base=ApplicationProvider.getApplicationContext<Context>()
        val dir=File(base.cacheDir,"translation-controller-${UUID.randomUUID()}").also {it.mkdirs()}
        val context=object:ContextWrapper(base){override fun getNoBackupFilesDir()=dir}
        var ocrCalls=0;var translationCalls=0
        val secrets=Secrets()
        val api=LocalTranslationApi(secrets,"https://ocr.example","https://translate.example",HttpTransport {request->
            val body=if(request.url.endsWith("/ocr")){ocrCalls++;"{\"text\":\"source\"}"} else {
                translationCalls++;if(translationCalls==1)return@HttpTransport HttpResponse(503,emptyMap(),byteArrayOf())
                "{\"translation\":\"result\"}"
            }
            HttpResponse(200,emptyMap(),body.toByteArray())
        })
        val controller=TranslationController(context,secrets,api)
        var reopened:TranslationController?=null
        try {
            idle(controller)
            val image=File(dir,"image.jpg").also {it.writeBytes(byteArrayOf(1,2,3))}
            withContext(Dispatchers.Main){controller.translate(image,"Chinese","English")};idle(controller)
            assertNotNull(controller.state.value.error)
            assertEquals("source",controller.state.value.result.extracted)
            withContext(Dispatchers.Main){controller.translate(image,"Chinese","English")};idle(controller)
            assertEquals(1,ocrCalls);assertEquals(2,translationCalls)
            assertEquals("result",controller.state.value.result.translated)
            reopened=TranslationController(context,secrets,api);idle(reopened)
            assertEquals(controller.state.value.result,reopened.state.value.result)
            withContext(Dispatchers.Main){controller.invalidate()}
            assertEquals("",controller.state.value.result.translated)
            image.writeBytes(byteArrayOf(9))
            withContext(Dispatchers.Main){controller.translate(image,"Japanese","English")};idle(controller)
            assertEquals(2,ocrCalls)
        }finally {controller.close();reopened?.close();dir.deleteRecursively()}
    }
    @Test fun cancellationDoesNotPublishLateResult()=runBlocking {
        val base=ApplicationProvider.getApplicationContext<Context>()
        val dir=File(base.cacheDir,"translation-cancel-${UUID.randomUUID()}").also {it.mkdirs()}
        val context=object:ContextWrapper(base){override fun getNoBackupFilesDir()=dir}
        val entered=CompletableDeferred<Unit>()
        val secrets=Secrets()
        val api=LocalTranslationApi(secrets,"https://ocr.example","https://translate.example",HttpTransport {entered.complete(Unit);awaitCancellation()})
        val controller=TranslationController(context,secrets,api)
        try {
            idle(controller)
            val input=File(dir,"image.jpg").also {it.writeBytes(byteArrayOf(1))}
            withContext(Dispatchers.Main){controller.translate(input,"Chinese","English")}
            withTimeout(10000){entered.await()}
            withContext(Dispatchers.Main){controller.cancel()};idle(controller)
            assertEquals("",controller.state.value.result.translated)
            assertNull(controller.state.value.error)
        }finally {controller.close();dir.deleteRecursively()}
    }
}
