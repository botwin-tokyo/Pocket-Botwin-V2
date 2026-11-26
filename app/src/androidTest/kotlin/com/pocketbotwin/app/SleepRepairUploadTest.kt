package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.adapter.healthserver.*
import com.pocketbotwin.core.contracts.HealthExportRecord
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** Explicit owner-requested correction only; never part of normal test execution. */
class SleepRepairUploadTest {
    private class SleepSnapshotComplete:RuntimeException()

    @Test fun uploadRepairedSessions()=runBlocking(Dispatchers.IO) {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("sleepRepairUpload")=="owner-authorized")
        val after=requireNotNull(args.getString("receivedAfter")).toLong()
        val expected=requireNotNull(args.getString("expectedSessions")).toInt()
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val root=app.root
        val rows=mutableListOf<HealthExportRecord>()
        try {
            root.health.serverExport.snapshot { row ->
                if(row.source!="sleep")throw SleepSnapshotComplete()
                if(!row.deleted) {
                    val p=Json.parseToJsonElement(row.payload).jsonObject
                    if(p["acquisition"]?.jsonPrimitive?.content=="LOCAL_MODEL_ANALYSIS" &&
                        (p["receivedAt"]?.jsonPrimitive?.long?:0)>=after &&
                        p["stages"]!!.jsonArray.isNotEmpty())rows+=row
                }
            }
        }catch(_:SleepSnapshotComplete) { }
        assertEquals("Exact repaired-session scope",expected,rows.size)
        val mappings=rows.map { row -> row to HealthExportMapping.map(row).also { mapping ->
            assertEquals(1,mapping.items.size)
            assertEquals("sleep_session",mapping.items.single().kind)
            assertTrue(mapping.reasons.isEmpty())
        } }
        val connection=requireNotNull(HealthServerSettings(app,root.secrets).read())
        val client=HealthServerClient(connection,root.secrets)
        RandomAccessFile(File(app.noBackupFilesDir,"health-server-drain.lock"),"rw").use { file ->
            val lock=requireNotNull(file.channel.tryLock()) { "Another upload is running" }
            lock.use {
                HealthServerOutbox(app).use { q ->
                    q.bind(connection)
                    assertEquals("Existing uploads must finish first",0,q.summary().pending)
                    assertFalse("Do not mix unrelated staged records",q.hasDirty())
                    assertTrue(client.config().ingestion_ready)
                    q.stagePage(mappings)
                    q.prepareAssets { id,kind,bytes -> client.asset(id,kind,"application/octet-stream",bytes).id }
                    while(q.createBatch(connection.namespace)) { }
                    var acknowledged=0
                    withTimeout(120000) {
                        while(q.summary().pending>0) {
                            val batch=q.next(System.currentTimeMillis())
                            if(batch==null){delay(2000);continue}
                            try {
                                if(batch.state!="received") {
                                    client.submit(batch.id,batch.bytes)
                                    q.update(batch.id,"received")
                                }
                                val receipt=client.receipt(batch.id)
                                q.receipt(receipt,System.currentTimeMillis())
                                if(receipt.state=="processed") {
                                    assertTrue(receipt.durably_retained)
                                    assertTrue(receipt.items.all {it.outcome in setOf("accepted","duplicate")})
                                    acknowledged+=receipt.items.size
                                }
                            }finally{batch.bytes.fill(0)}
                        }
                    }
                    assertFalse(q.hasDirty())
                    assertEquals(expected,acknowledged)
                    q.setting("message","Corrected sleep stages synced: $acknowledged sessions")
                    InstrumentationRegistry.getInstrumentation().sendStatus(0,android.os.Bundle().apply {
                        putString("sleepCorrection","$acknowledged corrected sleep sessions acknowledged; pending=0")
                    })
                }
            }
        }
        root.healthServerSync.refresh()
    }
}
