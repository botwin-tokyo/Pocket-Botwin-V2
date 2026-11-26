package com.pocketbotwin.app

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.UUID

class SharedContactsControllerTest {
    private val app=ApplicationProvider.getApplicationContext<Context>()
    private val dir=File(app.cacheDir,"contacts-test-${UUID.randomUUID()}").apply {mkdirs()}
    private val context=object:ContextWrapper(app){override fun getFilesDir()=dir}
    private val keys=mutableMapOf<SecretRef,ByteArray>()
    private val secrets=object:SecretStore {
        override suspend fun store(binding:CredentialBinding,material:SecretMaterial):Outcome<Unit>{keys[binding.secretRef]=material.bytes.copyOf();return Outcome.Success(Unit)}
        override suspend fun read(binding:CredentialBinding)=Outcome.Success(SecretMaterial(keys[binding.secretRef]!!.copyOf()))
        override suspend fun delete(ref:SecretRef):Outcome<Unit>{keys.remove(ref);return Outcome.Success(Unit)}
    }
    private fun detail(revision:Int=3,name:String="Person")="""{"id":"c_test","revision":$revision,"displayName":"$name","updatedAt":"now","wallets":{"eth":"wallet"}}"""
    private val catalog="""{"contacts":[{"id":"c_test","revision":3,"displayName":"Person","search":{}}],"total":1,"catalogRevision":3}"""
    private fun response(value:String)=HttpResponse(200,emptyMap(),"{\"result\":$value}".toByteArray())
    private fun body(r:HttpRequest)=Json.parseToJsonElement(r.body!!.decodeToString()).jsonObject
    private suspend fun configured(t:HttpTransport)=SharedContactsController(context,secrets,t).also {assertTrue(it.configure("https://example.test","key") is Outcome.Success)}
    @After fun cleanup(){dir.deleteRecursively()}
    @Test fun draftAndOriginalRevisionSurviveRestartOffline()=runBlocking {
        var offline=false
        val t=HttpTransport {if(offline)throw java.io.IOException() else if(body(it)["operation"]==JsonPrimitive("list"))response(catalog) else response(detail())}
        val c=configured(t); c.open("c_test"); c.edit(c.state.value.draft!!.values.copy(notes="Keep draft")); c.checkpoint()
        val restored=SharedContactsController(context,secrets,t); offline=true
        assertTrue(restored.refresh() is Outcome.Failure)
        assertEquals("Keep draft",restored.state.value.draft!!.values.notes); assertEquals(3L,restored.state.value.draft!!.base!!.revision)
        assertEquals(1,restored.state.value.catalog!!.contacts.size)
    }
    @Test fun conflictKeepsDraftAndDoesNotRebase()=runBlocking {
        val t=HttpTransport {when(body(it)["operation"]!!.jsonPrimitive.content){"list"->response(catalog);"get"->response(detail());else->HttpResponse(409,emptyMap(),"""{"error":{"code":"revision_conflict"}}""".toByteArray())}}
        val c=configured(t); c.open("c_test"); c.edit(c.state.value.draft!!.values.copy(displayName="Edited")); assertTrue(c.save() is Outcome.Failure)
        assertEquals("Edited",c.state.value.draft!!.values.displayName);assertEquals(3L,c.state.value.draft!!.base!!.revision);assertEquals("rejected",c.state.value.pending!!.state)
    }
    @Test fun uncertainCreateRestoresExactRequestAndRetainsNewerDraft()=runBlocking {
        val writes=mutableListOf<ByteArray>(); var lose=true
        val t=HttpTransport {when(body(it)["operation"]!!.jsonPrimitive.content){"list"->response(catalog);else->{writes+=it.body!!;if(lose)throw java.io.IOException() else response(detail(4,"Created"))}}}
        val c=configured(t);c.newDraft();c.edit(SharedContactValues("Created"));assertTrue(c.save() is Outcome.Failure)
        val restored=SharedContactsController(context,secrets,t); restored.edit(SharedContactValues("Newer unsent text"));restored.checkpoint();lose=false
        assertTrue(restored.retryPending() is Outcome.Success); assertArrayEquals(writes[0],writes[1])
        assertEquals("Newer unsent text",restored.state.value.draft!!.values.displayName);assertEquals("c_test",restored.state.value.draft!!.base!!.id)
    }
    @Test fun confirmedWriteStaysSuccessfulWhenRefreshFails()=runBlocking {
        var saved=false
        val t=HttpTransport {when(body(it)["operation"]!!.jsonPrimitive.content){"list"->if(saved)throw java.io.IOException() else response(catalog);else->{saved=true;response(detail(4,"Created"))}}}
        val c=configured(t);c.newDraft();c.edit(SharedContactValues("Created"));assertTrue(c.save() is Outcome.Success);assertEquals("succeeded",c.state.value.pending!!.state)
    }
    @Test fun statusReadReconcilesLostResponseWithoutResubmission()=runBlocking {
        var writes=0
        val t=HttpTransport {when(body(it)["operation"]!!.jsonPrimitive.content){"list"->response(catalog);"requestStatus"->response("""{"state":"done","result":${detail(4,"Created")}}""");else->{writes++;throw java.io.IOException()}}}
        val c=configured(t);c.newDraft();c.edit(SharedContactValues("Created"));c.save();assertTrue(c.checkPending() is Outcome.Success);assertEquals(1,writes)
    }
}
