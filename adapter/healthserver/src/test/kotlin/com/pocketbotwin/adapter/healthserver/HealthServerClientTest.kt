package com.pocketbotwin.adapter.healthserver
import org.junit.Assert.*
import org.junit.Test
class HealthServerClientTest {
    private val id="ce6d62c0-5a66-4aef-9bb9-f2cfc9049461"
    @Test fun receiptCannotMoveCredential() {
        val origin="https://health.example.test"
        assertEquals("$origin/api/v1/ingestion/batches/$id",HealthServerClient.safeReceipt(origin,"/api/v1/ingestion/batches/$id",id))
        listOf("https://evil.test/api/v1/ingestion/batches/$id","//evil.test/x","/api/v1/ingestion/batches/$id?key=x","/api/v1/ingestion/config").forEach {
            assertTrue(runCatching {HealthServerClient.safeReceipt(origin,it,id)}.isFailure)
        }
    }
    @Test fun readinessIsNotAuthentication() {
        val c=HealthServerClient.json.decodeFromString<ServerConfiguration>("""{"device_id":"test","schedule":"00:00","timezone":"UTC","source_capabilities":{},"ingestion_ready":false}""")
        assertFalse(c.ingestion_ready);assertTrue(c.source_capabilities.isEmpty())
    }
}
