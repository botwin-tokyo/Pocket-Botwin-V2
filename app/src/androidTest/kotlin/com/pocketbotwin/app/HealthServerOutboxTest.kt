package com.pocketbotwin.app

import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.adapter.healthserver.*
import com.pocketbotwin.core.contracts.HealthExportRecord
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class HealthServerOutboxTest {
    @Test fun receiptSurvivesQueueCleanupAndAppliesOnlyToItsRevision() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "receipt-test-${UUID.randomUUID()}.db"
        val row = HealthExportRecord("metric", "reading", "{}")
        fun mapping(value: Int) = HealthMapping(listOf(HealthMappedItem("metric:r", buildJsonObject { put("value", value) })))
        try {
            HealthServerOutbox(context, name).use { q ->
                q.stage(row, mapping(1))
                q.createBatch("test", 1)
                assertEquals(1, q.coverage()["metric: queued"])
                q.receipt(ServerReceipt(q.next(1)!!.id, "processed", listOf(ServerItemReceipt(0, "accepted"))), 2)
                q.discardUploads()
            }
            HealthServerOutbox(context, name).use { q ->
                assertEquals(mapOf("metric: accepted" to 1), q.coverage())
                assertEquals(0, q.summary().pending)
                q.stage(row, mapping(2))
                assertEquals(mapOf("metric: queued" to 1), q.coverage())
                q.discardUploads()
                assertEquals(mapOf("metric: receipt unavailable" to 1), q.coverage())
            }
        } finally { context.deleteDatabase(File(context.noBackupFilesDir, name).absolutePath) }
    }
    @Test fun purgeDeletesEveryUploadButKeepsStableRevisionForOneDayResend() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="health-purge-test-${UUID.randomUUID()}.db"
        val row=HealthExportRecord("metric","yesterday","{}")
        val mapping=HealthMapping(listOf(HealthMappedItem("day:metric",buildJsonObject {put("value","72")})))
        try {HealthServerOutbox(context,name).use {q->
            q.stage(row,mapping);q.createBatch("test-namespace",1)
            q.setting("historyAuthorized","true")
            q.discardUploads()
            assertNull(q.setting("historyAuthorized"))
            assertNull(q.next(2));assertFalse(q.hasDirty());assertEquals(0,q.summary().pending)
            q.readableDatabase.rawQuery("SELECT COUNT(*) FROM records WHERE LENGTH(payload)>0",null).use {it.moveToFirst();assertEquals(0,it.getInt(0))}
            q.stage(row,mapping);assertTrue(q.createBatch("test-namespace",3))
            val item=Json.parseToJsonElement(q.next(3)!!.bytes.decodeToString()).jsonObject.getValue("items").jsonArray.single().jsonObject
            assertEquals(1L,item.getValue("source_revision").jsonPrimitive.long)
        }}finally {context.deleteDatabase(File(context.noBackupFilesDir,name).absolutePath)}
    }
    @Test fun largeEvidenceUsesAssetsWithoutChangingRevisionOnRescan()=kotlinx.coroutines.runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="health-assets-test-${UUID.randomUUID()}.db"
        val row=HealthExportRecord("breathing","large","{}")
        val mapping=HealthMapping(listOf(HealthMappedItem("large:session",buildJsonObject {
            put("values",buildJsonObject {put("fvc","3.2")})
            put("native_record",buildJsonObject {put("raw", "a".repeat(600000))})
        },"pulmonary_session")))
        try {HealthServerOutbox(context,name).use {q->
            q.stage(row,mapping)
            var uploads=0
            q.prepareAssets {id,kind,bytes->
                assertEquals("large:session",id);assertEquals("pulmonary_session",kind)
                assertTrue(bytes.size>524288);uploads++;"asset-fixture"
            }
            assertEquals(1,uploads)
            q.stage(row,mapping)
            q.prepareAssets {_,_,_->error("Unchanged evidence uploaded twice")}
            assertTrue(q.createBatch("test-namespace",1))
            val b=q.next(1)!!
            val item=Json.parseToJsonElement(b.bytes.decodeToString()).jsonObject.getValue("items").jsonArray.single().jsonObject
            assertEquals(1L,item.getValue("source_revision").jsonPrimitive.long)
            assertEquals("asset-fixture",item.getValue("payload").jsonObject.getValue("asset_ids").jsonArray.single().jsonPrimitive.content)
            assertTrue(b.bytes.size<2000)
        }}finally {context.deleteDatabase(File(context.noBackupFilesDir,name).absolutePath)}
    }
    @Test fun sessionKindSurvivesReopenAndDeletion() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="health-kind-test-${UUID.randomUUID()}.db"
        val row=HealthExportRecord("sleep","night","{}")
        try {
            HealthServerOutbox(context,name).use {q->q.stage(row,HealthMapping(listOf(HealthMappedItem("night:session",buildJsonObject {put("complete",true)},"sleep_session"))))}
            HealthServerOutbox(context,name).use {q->
                assertTrue(q.createBatch("test-namespace",1))
                val b=q.next(1)!!
                val item=Json.parseToJsonElement(b.bytes.decodeToString()).jsonObject.getValue("items").jsonArray.single().jsonObject
                assertEquals("sleep_session",item.getValue("kind").jsonPrimitive.content)
                q.receipt(ServerReceipt(b.id,"processed",listOf(ServerItemReceipt(0,"accepted"))),2)
                q.stage(row.copy(deleted=true),HealthMapping(deletedSource=true))
                assertTrue(q.createBatch("test-namespace",3))
                val deleted=Json.parseToJsonElement(q.next(3)!!.bytes.decodeToString()).jsonObject.getValue("items").jsonArray.single().jsonObject
                assertEquals("sleep_session",deleted.getValue("kind").jsonPrimitive.content)
                assertEquals("tombstone",deleted.getValue("operation").jsonPrimitive.content)
            }
        } finally {context.deleteDatabase(File(context.noBackupFilesDir,name).absolutePath)}
    }
    @Test fun encryptedQueueSurvivesReopenRetriesEditsAndDeletion() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="health-sync-test-${UUID.randomUUID()}.db"
        fun open()=HealthServerOutbox(context,name)
        val row=HealthExportRecord("phone_steps","test-session/day/zone","""{"date":"2026-11-09","intervals":[{"count":7}]}""")
        try {
            val first=open().use {q ->
                q.stage(row,HealthExportMapping.map(row));assertTrue(q.createBatch("test-namespace",1))
                val b=q.next(1)!!
                q.stage(row,HealthExportMapping.map(row));assertFalse(q.createBatch("test-namespace",2))
                b
            }
            open().use {q ->
                assertArrayEquals(first.bytes,q.next(2)!!.bytes)
                q.receipt(ServerReceipt(first.id,"processed",listOf(ServerItemReceipt(0,"quarantined","adapter_not_verified")),true,false),3)
                assertEquals(1,q.summary().quarantined);assertNull(q.next(4))
                q.resendQuarantined();assertTrue(q.createBatch("test-namespace",5))
                val resend=q.next(5)!!;assertNotEquals(first.id,resend.id)
                fun revision(b:HealthQueueBatch)=Json.parseToJsonElement(b.bytes.decodeToString()).jsonObject.getValue("items").jsonArray.first().jsonObject.getValue("source_revision").jsonPrimitive.long
                assertEquals(1L,revision(resend))
                q.receipt(ServerReceipt(resend.id,"processed",listOf(ServerItemReceipt(0,"accepted")),true,true),6)
                q.resendQuarantined();assertFalse(q.createBatch("test-namespace",6))
                val edited=row.copy(payload=row.payload.replace(":7",":8"))
                q.stage(edited,HealthExportMapping.map(edited));q.createBatch("test-namespace",7)
                val edit=q.next(7)!!;assertEquals(2L,revision(edit))
                q.receipt(ServerReceipt(edit.id,"processed",listOf(ServerItemReceipt(0,"accepted")),true,true),8)
                val deleted=row.copy(deleted=true)
                q.stage(deleted,HealthExportMapping.map(deleted));q.createBatch("test-namespace",9)
                val tombstone=q.next(9)!!;assertEquals(3L,revision(tombstone))
                assertTrue(tombstone.bytes.decodeToString().contains("\"operation\":\"tombstone\""))
                q.stage(row,HealthExportMapping.map(row));assertFalse(q.createBatch("test-namespace",10))
            }
            assertFalse(File(context.noBackupFilesDir,name).readBytes().decodeToString().contains("test-namespace"))
        } finally {context.deleteDatabase(File(context.noBackupFilesDir,name).absolutePath)}
    }
    @Test fun paginationAndMalformedReceiptDoNotLoseItems() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="health-sync-test-${UUID.randomUUID()}.db"
        try {HealthServerOutbox(context,name).use {q ->
            repeat(1001) {i->val row=HealthExportRecord("phone_steps","id-$i","""{"date":"2026-11-09","intervals":[{"count":7}]}""");q.stage(row,HealthExportMapping.map(row))}
            assertTrue(q.createBatch("test",1));assertTrue(q.createBatch("test",2));assertFalse(q.createBatch("test",3))
            assertEquals(2,q.summary().pending)
            val batch=q.next(3)!!
            assertTrue(runCatching {q.receipt(ServerReceipt(batch.id,"processed",listOf(ServerItemReceipt(0,"accepted"))),4)}.isFailure)
            assertEquals(2,q.summary().pending)
        }} finally {context.deleteDatabase(File(context.noBackupFilesDir,name).absolutePath)}
    }
    @Test fun explicitRetryIncludesFailedBatchesButNotActiveWork() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="health-sync-test-${UUID.randomUUID()}.db"
        val row=HealthExportRecord("phone_steps","retry-fixture","""{"date":"2026-11-09","intervals":[{"count":7}]}""")
        try {HealthServerOutbox(context,name).use {q ->
            q.stage(row,HealthExportMapping.map(row));q.createBatch("test",1)
            val first=q.next(1)!!
            q.resendQuarantined();assertFalse(q.createBatch("test",2))
            q.update(first.id,"failed")
            q.resendQuarantined();assertTrue(q.createBatch("test",3))
            val retry=q.next(3)!!
            assertNotEquals(first.id,retry.id)
            val item=Json.parseToJsonElement(retry.bytes.decodeToString()).jsonObject.getValue("items").jsonArray.single().jsonObject
            assertEquals(1L,item.getValue("source_revision").jsonPrimitive.long)
        }}finally {context.deleteDatabase(File(context.noBackupFilesDir,name).absolutePath)}
    }
}
