package com.pocketbotwin.runtime.sync
import com.pocketbotwin.core.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
class RecoveryManifestTest {
    private val sample=RecoveryPackage(createdAtEpochMillis=1,assistant=AssistantProfile(),preferences=Preferences(),notes=listOf(Note(RecordId("n"),"Title","private text")))
    @Test fun `new envelope declares counts IDs exclusions hash and roundtrips content`() {
        val bytes=RecoveryCodec.encode(sample);val root=Json.parseToJsonElement(String(bytes)).jsonObject
        assertEquals(2,root.getValue("schemaVersion").jsonPrimitive.int)
        val manifest=root.getValue("manifest").jsonObject
        assertEquals("n",manifest.getValue("recordIds").jsonObject.getValue("notes").jsonArray.single().jsonPrimitive.content)
        assertEquals(64,manifest.getValue("contentSha256").jsonPrimitive.content.length)
        assertEquals(sample,RecoveryCodec.preview(bytes).packageData)
    }
    @Test fun `legacy version one content remains readable without inventing attachments`() {
        val bytes=RecoveryCodec.json.encodeToString(sample).toByteArray()
        assertEquals(sample,RecoveryCodec.preview(bytes).packageData)
        assertTrue(RecoveryCodec.preview(bytes).warnings.first().contains("attachments"))
    }
    @Test fun `changed content hash counts identifiers or media claims fail before writes`() {
        val encoded=String(RecoveryCodec.encode(sample))
        for(changed in listOf(encoded.replace("private text","tampered"),encoded.replace("\"Notes\":1","\"Notes\":2"),encoded.replace("\"attachmentHashes\":{}","\"attachmentHashes\":{\"../escape\":\"hash\"}"))) {
            assertTrue(runCatching {RecoveryCodec.preview(changed.toByteArray())}.isFailure)
        }
    }
    @Test fun `deep malformed JSON and archive input cannot reach feature stores`() {
        assertTrue(runCatching {RecoveryCodec.preview(("[".repeat(1000)+"]".repeat(1000)).toByteArray())}.isFailure)
        assertTrue(runCatching {RecoveryCodec.preview(byteArrayOf(80,75,3,4))}.isFailure)
    }
}
