package com.pocketbotwin.app

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LocalTranslationApiTest {
    private class Secrets:SecretStore {
        val values=mutableMapOf<CredentialBinding,ByteArray>()
        override suspend fun store(binding:CredentialBinding,material:SecretMaterial):Outcome<Unit>{values[binding]=material.bytes.copyOf();return Outcome.Success(Unit)}
        override suspend fun read(binding:CredentialBinding):Outcome<SecretMaterial> = values[binding]?.let {Outcome.Success(SecretMaterial(it.copyOf()))} ?: Outcome.Unsupported("absent")
        override suspend fun delete(ref:SecretRef):Outcome<Unit>{values.keys.removeAll {it.secretRef==ref};return Outcome.Success(Unit)}
    }
    @Test fun blankModelAddressesStayDisconnected()=runBlocking {
        var requests = 0
        val api = LocalTranslationApi(Secrets(), "", "", HttpTransport { requests++; error("Unexpected request") })
        assertFalse(api.configured())
        assertTrue(runCatching { api.health() }.exceptionOrNull() is TranslationFailure)
        assertEquals(0,requests)
    }
    @Test fun pipelineUsesSeparateBoundKeysAndDocumentedContracts()=runBlocking {
        val requests=mutableListOf<HttpRequest>()
        val api=LocalTranslationApi(Secrets(),"https://ocr.example","https://translate.example",HttpTransport {request->requests+=request
            HttpResponse(200,emptyMap(),(if(request.url.endsWith("/ocr"))"{\"text\":\"library\",\"model\":\"ocr\"}" else "{\"translation\":\"Library\",\"model\":\"translate\"}").toByteArray())})
        api.configure("ocr-test-key-not-a-secret","translation-test-key-not-a-secret")
        assertTrue(api.configured())
        val text=api.ocr(byteArrayOf(1,2,3))
        assertEquals("Library",api.translate(text.text,"Chinese","English").text)
        assertEquals("https://ocr.example"+"/ocr",requests[0].url)
        assertEquals("ocr-test-key-not-a-secret",requests[0].headers["X-API-Key"])
        assertTrue(requests[0].body!!.toString(Charsets.UTF_8).contains("name=\"image\""))
        assertEquals("https://translate.example"+"/translate",requests[1].url)
        assertEquals("translation-test-key-not-a-secret",requests[1].headers["X-API-Key"])
        val body=Json.parseToJsonElement(requests[1].body!!.toString(Charsets.UTF_8)).jsonObject
        assertEquals("Chinese",body["source_lang"]!!.jsonPrimitive.content)
        assertEquals("English",body["target_lang"]!!.jsonPrimitive.content)
        assertEquals(120000,requests[0].timeoutMillis)
    }
    @Test fun autoSourceIsOmittedAndOversizedTextDoesNotSend()=runBlocking {
        val requests=mutableListOf<HttpRequest>()
        val api=LocalTranslationApi(Secrets(),"https://ocr.example","https://translate.example",HttpTransport {requests+=it;HttpResponse(200,emptyMap(),"{\"translation\":\"ok\"}".toByteArray())})
        api.configure("ocr-test-key-not-a-secret","translation-test-key-not-a-secret")
        api.translate("hello","Auto detect","English")
        assertFalse(Json.parseToJsonElement(requests.single().body!!.toString(Charsets.UTF_8)).jsonObject.containsKey("source_lang"))
        assertTrue(runCatching {api.translate("a".repeat(20001),"Chinese","English")}.exceptionOrNull() is TranslationFailure)
        assertEquals(1,requests.size)
    }
    @Test fun deniedAccessDoesNotExposeResponseOrSendToAnotherNode()=runBlocking {
        var calls=0
        val api=LocalTranslationApi(Secrets(),"https://ocr.example","https://translate.example",HttpTransport {calls++;HttpResponse(401,emptyMap(),"private upstream details".toByteArray())})
        api.configure("ocr-test-key-not-a-secret","translation-test-key-not-a-secret")
        val error=runCatching {api.ocr(byteArrayOf(1))}.exceptionOrNull() as TranslationFailure
        assertFalse(error.userMessage.contains("private"));assertEquals(1,calls)
    }
    @Test fun emptyOcrIsNotTreatedAsSuccessfulText()=runBlocking {
        val api=LocalTranslationApi(Secrets(),"https://ocr.example","https://translate.example",HttpTransport {HttpResponse(200,emptyMap(),"{\"text\":\"  \"}".toByteArray())})
        api.configure("ocr-test-key-not-a-secret","translation-test-key-not-a-secret")
        assertTrue(runCatching {api.ocr(byteArrayOf(1))}.exceptionOrNull() is TranslationFailure)
    }
}
