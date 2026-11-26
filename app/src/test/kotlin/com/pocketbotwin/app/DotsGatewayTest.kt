package com.pocketbotwin.app

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class DotsGatewayTest {
    private val profile=ConnectionProfile(ConnectionId("dots"),"Dots",ConnectionMode.DOTS,EndpointIdentity("https://dots.example","/api/v1","dot"),ModelConfig(DotsGateway.PROTOCOL),SecretRef("key"))
    private val secrets=object:SecretStore {
        override suspend fun store(binding:CredentialBinding,material:SecretMaterial):Outcome<Unit> = Outcome.Unsupported("test")
        override suspend fun delete(ref:SecretRef):Outcome<Unit> = Outcome.Unsupported("test")
        override suspend fun read(binding:CredentialBinding):Outcome<SecretMaterial> {assertEquals(profile.endpointIdentity,binding.endpoint);return Outcome.Success(SecretMaterial("synthetic-key".toByteArray()))}
    }
    private fun <T> Outcome<T>.value()=(this as Outcome.Success).value
    @Test fun durableSessionReusePaginationAndReadOnlyRecovery()=runBlocking {
        val dir=Files.createTempDirectory("dots-test").toFile()
        val calls=mutableListOf<HttpRequest>();var accepted=false
        val transport=HttpTransport {r->calls+=r
            assertEquals("Bearer synthetic-key",r.headers["Authorization"])
            val json=when {
                r.url.endsWith("/dots/dot")->"""{"id":"dot","capabilities":{"chat":true,"cancel":true}}"""
                r.url.endsWith("/dots/dot/conversations") || r.url.endsWith("/conversations/thread")->"""{"id":"thread","dotId":"dot"}"""
                r.url.endsWith("/messages") && r.method=="POST"->{accepted=true;"""{"id":"run","threadId":"thread","state":"accepted"}"""}
                r.url.endsWith("/messages") && !accepted->"""{"items":[{"id":"old","role":"assistant","committed":true,"text":"old answer"}],"nextCursor":null}"""
                r.url.endsWith("/messages") && r.queryParameters.isEmpty()->"""{"items":[{"id":"old","role":"assistant","committed":true,"text":"old answer"}],"nextCursor":"opaque/+"}"""
                r.url.endsWith("/messages")->"""{"items":[{"id":"new","role":"assistant","committed":true,"text":"new answer"},{"id":"new","role":"assistant","committed":true,"text":"new answer"}],"nextCursor":null}"""
                r.url.endsWith("/runs/run")->"""{"id":"run","threadId":"thread","state":"completed","createdAt":1}"""
                r.url.endsWith("/runs")->"""{"items":[{"id":"run","createdAt":1}]}"""
                else->error("Unexpected route")
            };HttpResponse(200,emptyMap(),json.toByteArray())
        }
        try {
            val journal=DotsJournal(dir);val api=DotsGateway(profile,transport,secrets,journal)
            assertTrue(api.probe(profile) is Outcome.Success)
            val turn=SubmitTurn(RequestId("request"),ConversationId("local"),profile.id,"hello")
            val mapping=api.prepareSession(turn,null).value()!!
            assertEquals(mapping,api.prepareSession(turn,mapping).value())
            val pending=RunRecord(turn.requestId,turn.conversationId,profile.id,"operation-id","digest",RunState.SUBMITTING,sessionMapping=mapping,submissionAttempted=true)
            val receipt=api.submit(turn,pending).value()
            assertEquals("",receipt.partialText)
            val postCount=calls.count {it.method=="POST"}
            // Simulate process death after the durable receipt but before runtime checkpoint.
            val restored=DotsGateway(profile,transport,secrets,DotsJournal(dir)).reconcile(pending).value()
            assertEquals(RunState.COMPLETED,restored.state);assertEquals("new answer",restored.partialText)
            assertEquals(postCount,calls.count {it.method=="POST"})
            assertTrue(calls.any {it.queryParameters["cursor"]=="opaque/+"})
        }finally{dir.deleteRecursively()}
    }
    @Test fun lostAcknowledgementIsNotAutomaticallyReplayed()=runBlocking {
        val dir=Files.createTempDirectory("dots-lost").toFile();var posts=0
        val transport=HttpTransport {r->
            if(r.method=="POST" && r.url.endsWith("/messages")){posts++;throw java.io.IOException("lost")}
            val body=if(r.url.endsWith("/conversations"))"""{"id":"thread","dotId":"dot"}""" else """{"items":[],"nextCursor":null}"""
            HttpResponse(200,emptyMap(),body.toByteArray())
        }
        try {
            val journal=DotsJournal(dir);val api=DotsGateway(profile,transport,secrets,journal)
            val turn=SubmitTurn(RequestId("request"),ConversationId("local"),profile.id,"hello")
            val mapping=api.prepareSession(turn,null).value()!!
            val run=RunRecord(turn.requestId,turn.conversationId,profile.id,"operation-id","digest",RunState.SUBMITTING,sessionMapping=mapping,submissionAttempted=true)
            assertTrue(api.submit(turn,run) is Outcome.Failure)
            val restored=DotsGateway(profile,transport,secrets,DotsJournal(dir)).reconcile(run).value()
            assertEquals(RunState.UNKNOWN_OUTCOME,restored.state);assertEquals(1,posts)
            val intent=journal.read("dots:run:request")!!
            assertEquals("hello",intent.getValue("body").jsonObject.getValue("text").jsonPrimitive.content)
        }finally {dir.deleteRecursively()}
    }
}
