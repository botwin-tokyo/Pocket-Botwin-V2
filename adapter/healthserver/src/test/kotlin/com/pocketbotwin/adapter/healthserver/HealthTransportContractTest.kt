package com.pocketbotwin.adapter.healthserver
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
class HealthTransportContractTest {
    private val c=HealthServerConnection("https://health.example.test","test","device",SecretRef("test"))
    private val secrets=object:SecretStore {
        override suspend fun store(binding:CredentialBinding,material:SecretMaterial)=Outcome.Success(Unit)
        override suspend fun delete(ref:SecretRef)=Outcome.Success(Unit)
        override suspend fun read(binding:CredentialBinding)=Outcome.Success(SecretMaterial("fixture-only".toByteArray()))
    }
    @Test fun retryAfterAndAuthErrorsAreDistinct()=runBlocking {
        val unavailable=HealthServerClient(c,secrets,HealthHttp {_,_,_,_,_->HealthHttpResponse(503,"""{"code":"busy"}""".toByteArray(),"30")},{1000})
        val error=runCatching {unavailable.config()}.exceptionOrNull() as HealthServerFailure
        assertTrue(error.retryable);assertEquals(31000L,error.retryAt)
        val unauthorized=HealthServerClient(c,secrets,HealthHttp {_,_,_,_,_->HealthHttpResponse(401,"{}".toByteArray())})
        assertFalse((runCatching {unauthorized.config()}.exceptionOrNull() as HealthServerFailure).retryable)
    }
    @Test fun retryKeepsExactBatchAndReceiptIdentity()=runBlocking {
        val id="ce6d62c0-5a66-4aef-9bb9-f2cfc9049461";val sent=mutableListOf<ByteArray>()
        val client=HealthServerClient(c,secrets,HealthHttp {url,key,body,_,headers ->
            assertEquals("fixture-only",key);assertFalse(headers.containsKey("Authorization"));assertTrue(url.endsWith("/batches"))
            sent+=body!!.copyOf()
            HealthHttpResponse(if(sent.size==1)202 else 200,"""{"batch_id":"$id","state":"received","receipt_url":"/api/v1/ingestion/batches/$id"}""".toByteArray())
        })
        val body="immutable fixture bytes".toByteArray();client.submit(id,body);client.submit(id,body)
        assertArrayEquals(sent[0],sent[1])
    }
    @Test fun mismatchedDeviceFailsBeforeUploading()=runBlocking {
        val client=HealthServerClient(c,secrets,HealthHttp {_,_,_,_,_->HealthHttpResponse(200,"""{"device_id":"wrong","schedule":"00:00","timezone":"UTC"}""".toByteArray())})
        assertTrue(runCatching {client.config()}.isFailure)
    }
}
