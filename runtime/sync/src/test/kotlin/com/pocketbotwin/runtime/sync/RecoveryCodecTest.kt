package com.pocketbotwin.runtime.sync
import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test
class RecoveryCodecTest {
 private fun sample()=RecoveryPackage(createdAtEpochMillis=1,assistant=AssistantProfile(),preferences=Preferences(),notes=listOf(Note(RecordId("n1"),"Note","Private text")))
 @Test fun roundTripAndNoSecrets() { val bytes=RecoveryCodec.encode(sample());val preview=RecoveryCodec.preview(bytes);assertEquals(sample(),preview.packageData);assertFalse(bytes.toString(Charsets.UTF_8).contains("secretRef"));assertEquals(1,preview.counts["Notes"]) }
 @Test(expected=IllegalArgumentException::class) fun rejectsFutureVersion() { RecoveryCodec.encode(sample().copy(schemaVersion=99)) }
 @Test(expected=IllegalArgumentException::class) fun rejectsDuplicateIds() { val s=sample();RecoveryCodec.encode(s.copy(notes=s.notes+s.notes)) }
 @Test(expected=IllegalArgumentException::class) fun rejectsOrphanItem() { RecoveryCodec.encode(sample().copy(items=listOf(ListItem(RecordId("i"),RecordId("missing"),"Orphan")))) }
 @Test fun conflictsPreserveBoth() { assertEquals(ConflictPolicy.Decision.PRESERVE_BOTH,ConflictPolicy.decide(3,1,4,false,false));assertEquals(ConflictPolicy.Decision.KEEP_TOMBSTONE,ConflictPolicy.decide(3,1,4,true,false)) }
}

class RecoveryValidationTest {
 private fun sample()=RecoveryPackage(createdAtEpochMillis=1,assistant=AssistantProfile(),preferences=Preferences())
 @Test(expected=IllegalArgumentException::class) fun rejectsDuplicateDrafts() { val c=ConversationId("c"); RecoveryCodec.encode(sample().copy(conversations=listOf(Conversation(c,"C")),drafts=listOf(Draft(c),Draft(c)))) }
 @Test(expected=IllegalArgumentException::class) fun rejectsOperationalMessageReferences() { val c=ConversationId("c"); RecoveryCodec.encode(sample().copy(conversations=listOf(Conversation(c,"C")),messages=listOf(Message(MessageId("m"),c,MessageRole.USER,"Text",requestId=RequestId("run"))))) }
 @Test(expected=IllegalArgumentException::class) fun rejectsUnknownFields() { RecoveryCodec.preview(RecoveryCodec.encode(sample()).toString(Charsets.UTF_8).replaceFirst("{","{\"apiKey\":\"forbidden\",").toByteArray()) }
 @Test(expected=IllegalArgumentException::class) fun rejectsInvalidPreferences() { RecoveryCodec.encode(sample().copy(preferences=Preferences(dateTime=DateTimePreferences(firstDayOfWeek=8)))) }
 @Test(expected=IllegalArgumentException::class) fun rejectsOversizedInputBeforeDecode() { RecoveryCodec.preview(ByteArray(RecoveryCodec.MAX_BYTES+1)) }
 @Test fun rejectsMalformedUtf8() { try { RecoveryCodec.preview(byteArrayOf(0xc3.toByte(),0x28)); fail("Malformed UTF8") } catch (_: java.nio.charset.CharacterCodingException) {} }
 @Test fun identicalHigherIncomingRevisionIsDuplicate() { assertEquals(ConflictPolicy.Decision.DUPLICATE,ConflictPolicy.decide(1,1,99,false,true)) }
}
