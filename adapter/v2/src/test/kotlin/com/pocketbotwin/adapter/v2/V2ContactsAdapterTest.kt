package com.pocketbotwin.adapter.v2

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class V2ContactsAdapterTest {
    private val bindings = mutableListOf<CredentialBinding>()
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> { bindings += binding; return Outcome.Success(SecretMaterial("synthetic".toByteArray())) }
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
    }
    private fun adapter(block: suspend (HttpRequest) -> HttpResponse) = V2ContactsAdapter(V2ScheduleConnection(EndpointIdentity("https://example.test"),SecretRef("read"),SecretRef("write")),HttpTransport(block),secrets)
    private fun response(result: String) = HttpResponse(200, emptyMap(), "{\"result\":$result}".toByteArray())
    @Test fun catalogIsNotMistakenForEditableDetail() = runTest {
        val result = adapter { response("""{"contacts":[{"id":"c_one","revision":3,"displayName":"Person","altName":null,"subtitle":null,"search":{"phone":"123"}}],"total":1,"catalogRevision":4}""") }.list() as Outcome.Success
        assertEquals(listOf("123"),result.value.contacts.single().search)
        assertEquals("read",bindings.single().secretRef.value)
        assertEquals(V2ContactsAdapter.PROTOCOL,bindings.single().protocol)
        assertTrue(adapter { response("""{"contacts":[],"total":1,"catalogRevision":4}""") }.list() is Outcome.Failure)
    }
    @Test fun fullEditPreservesPortraitWalletsAndOriginalRevision() = runTest {
        val portrait = buildJsonObject { put("id","p_0123456789abcdef0123456789abcdef"); put("focusX",0.5); put("focusY",0.5); put("zoom",1) }
        val base = SharedContact("c_one",3,SharedContactValues("Person",phone="123",eth="address",portrait=portrait),"now")
        val draft = SharedContactDraft("draft",base,base.values.copy(phone=""))
        val payload = V2ContactsAdapter.save(draft)
        assertEquals(JsonNull,payload.getValue("patch").jsonObject["phone"])
        assertEquals(portrait,payload.getValue("patch").jsonObject["portrait"])
        assertEquals(3,payload.getValue("baseRevision").jsonPrimitive.int)
        val requests = mutableListOf<ByteArray>(); val a = adapter { requests += it.body!!; response("{}") }
        repeat(2) { a.dispatch("updateContact",payload,"contacts-stable-key-0001") }
        assertArrayEquals(requests[0],requests[1]); assertEquals("write",bindings.last().secretRef.value)
        assertTrue(V2ContactsAdapter.delete(base).getValue("confirm").jsonPrimitive.boolean)
    }
    @Test fun invalidIdentityAndMismatchedDetailFailClosed() = runTest {
        assertThrows(IllegalArgumentException::class.java) { V2ContactsAdapter.identity("../secret") }
        assertTrue(adapter { response("""{"id":"c_other","revision":1,"displayName":"Other"}""") }.get("c_one") is Outcome.Failure)
    }
    @Test fun linkedPortraitUsesExactVariantAndScopedKey()=runTest {
        val id="p_"+"a".repeat(32)
        val a=adapter {r->val body=Json.parseToJsonElement(r.body!!.decodeToString()).jsonObject
            assertEquals("portrait",body.getValue("operation").jsonPrimitive.content)
            assertEquals(buildJsonObject {put("id",id);put("variant","thumb")},body["payload"])
            response("""{"mime":"image/webp","width":32,"height":32,"base64":"AQID"}""")}
        assertArrayEquals(byteArrayOf(1,2,3),(a.portrait(id,true) as Outcome.Success).value)
        assertEquals("read",bindings.single().secretRef.value)
        assertTrue(a.portrait("../outside",true) is Outcome.Unsupported)
    }
    @Test fun catalogRetainsLinkedPortraitFrame()=runTest {
        val id="p_"+"a".repeat(32)
        val a=adapter {response("""{"contacts":[{"id":"c_one","revision":1,"displayName":"Person","portrait":{"id":"$id","focusX":0.3,"focusY":0.6,"zoom":2},"search":{}}],"total":1,"catalogRevision":1}""")}
        assertEquals(id,(a.list() as Outcome.Success).value.contacts.single().portrait!!.getValue("id").jsonPrimitive.content)
    }

}
