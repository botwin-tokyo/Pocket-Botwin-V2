package com.pocketbotwin.feature.home.data
import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
class HistoryArchiveCodecTest {
    private val c=Conversation(ConversationId("c"),"History",revision=1,connectionId=ConnectionId("original"))
    @Test fun `history snapshots contain only display text and no pending authority`() {
        val message=Message(MessageId("m"),c.id,MessageRole.ASSISTANT,"Answer",requestId=RequestId("run"),attachmentIds=listOf(AttachmentId("private-media")))
        val payload=HistoryArchiveCodec.snapshot(c,listOf(message,message.copy(id=MessageId("system"),role=MessageRole.SYSTEM,text="untrusted system content")))
        HistoryArchiveCodec.validate(payload,RecordId("c"))
        assertEquals(1,payload.getValue("messages").jsonArray.size)
        listOf("requestId","attachmentIds","connectionId","private-media","untrusted system content").forEach {assertFalse(payload.toString().contains(it))}
    }
    @Test fun `tool fields system roles duplicate IDs and changed record fail closed`() {
        val valid=HistoryArchiveCodec.snapshot(c,listOf(Message(MessageId("m"),c.id,MessageRole.USER,"Text")))
        assertTrue(runCatching {HistoryArchiveCodec.validate(JsonObject(valid+("run" to JsonPrimitive("execute"))),RecordId("c"))}.isFailure)
        assertTrue(runCatching {HistoryArchiveCodec.validate(valid,RecordId("other"))}.isFailure)
        val m=valid.getValue("messages").jsonArray.single().jsonObject
        for(messages in listOf(JsonArray(listOf(m,m)),JsonArray(listOf(JsonObject(m+("role" to JsonPrimitive("SYSTEM"))))))) {
            assertTrue(runCatching {HistoryArchiveCodec.validate(JsonObject(valid+("messages" to messages)),RecordId("c"))}.isFailure)
        }
    }
    @Test fun `oversized local history remains local but is explicitly unsyncable`() {
        val messages=(1..501).map {Message(MessageId("m$it"),c.id,MessageRole.USER,"Text")}
        val snapshot=HistoryArchiveCodec.snapshot(c,messages)
        assertEquals("HISTORY_TOO_LARGE",snapshot.getValue("unsupportedReason").jsonPrimitive.content)
        assertTrue(runCatching {HistoryArchiveCodec.validate(snapshot,RecordId("c"))}.isFailure)
    }
}
