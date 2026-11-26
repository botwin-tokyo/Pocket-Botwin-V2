package com.pocketbotwin.app

import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.adapter.ihealth.Kn550LtProtocol
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.*
import java.util.UUID

class BloodPressureDeviceTest {
    @Test fun ownerReadingIncludedInMidnightExportWithoutSending()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bpExport")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val rows=mutableListOf<com.pocketbotwin.core.contracts.HealthExportRecord>()
        app.root.bloodPressureStore.serverExport.snapshot {rows+=it}
        assertTrue("Saved monitor reading required",rows.isNotEmpty())
        val name="bp-export-test-${UUID.randomUUID()}.db"
        try {
            HealthServerOutbox(app,name).use {q ->
                rows.forEach {row ->
                    val p=Json.parseToJsonElement(row.payload).jsonObject
                    val at=p["measuredAt"]?.jsonPrimitive?.longOrNull?:p.getValue("receivedAt").jsonPrimitive.long
                    val day=Instant.ofEpochMilli(at).atZone(com.pocketbotwin.adapter.healthserver.HealthExportDay.zone).toLocalDate()
                    val midnight=day.plusDays(1).atStartOfDay(com.pocketbotwin.adapter.healthserver.HealthExportDay.zone).toInstant().toEpochMilli()
                    assertTrue(com.pocketbotwin.adapter.healthserver.HealthExportDay.includes(row,com.pocketbotwin.adapter.healthserver.HealthExportDay.previous(midnight)))
                    val mapping=com.pocketbotwin.adapter.healthserver.HealthExportMapping.map(row)
                    q.stage(row,mapping);q.stage(row,mapping)
                }
                assertTrue(q.createBatch("local-test",System.currentTimeMillis()))
                val batch=q.next(System.currentTimeMillis())!!.bytes
                File(app.cacheDir,"bp-export-validation.json").writeBytes(batch)
                val items=Json.parseToJsonElement(batch.decodeToString()).jsonObject.getValue("items").jsonArray
                assertEquals(rows.size*3,items.size)
                items.forEach {assertEquals(1,it.jsonObject.getValue("source_revision").jsonPrimitive.int)}
            }
            HealthServerOutbox(app).use {assertEquals("true",it.setting("automatic"));assertTrue(it.setting("nextMidnight")!!.toLong()>System.currentTimeMillis())}
        }finally{app.deleteDatabase(File(app.noBackupFilesDir,name).absolutePath)}
    }
    private fun bytes(hex:String)=hex.chunked(2).map {it.toInt(16).toByte()}.toByteArray()
    @Test fun changedReadingSurvivesRestartAndConcurrentDateCorrection() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val dir = File(app.cacheDir, "bp-changes-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getNoBackupFilesDir() = dir }
        try {
            val store = BloodPressureStore(context)
            store.save("TEST", Kn550LtProtocol.decodeHistory(bytes("1901010000002846480000")), 1_000L, false)
            val id = store.snapshot().readings.single().id
            val corrected = LocalDateTime.of(2024, 1, 1, 8, 0)
            store.stagePending { page ->
                assertEquals(id, page.single().identity)
                store.confirmTime(id, corrected, ZoneOffset.UTC)
            }
            val reopened = BloodPressureStore(context)
            assertEquals(setOf(id), reopened.snapshot().pendingExportIds)
            var staged = 0
            reopened.stagePending { page ->
                staged += page.size
                assertTrue(page.single().payload.contains("user_confirmed"))
            }
            assertEquals(1, staged)
            BloodPressureStore(context).stagePending { fail("Already staged revision") }
        } finally { dir.deleteRecursively() }
    }
    @Test fun datesStayHonestAndHistorySurvivesReopen() {
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val dir=File(app.cacheDir,"bp-test-${UUID.randomUUID()}").apply {mkdirs()}
        val context=object:ContextWrapper(app){override fun getNoBackupFilesDir()=dir}
        try {
            val raw="1901010000002846480000"
            val old=Kn550LtProtocol.decodeHistory(bytes(raw))
            val store=BloodPressureStore(context)
            assertEquals(1,store.save("TEST",old,System.currentTimeMillis(),false))
            store.save("TEST",old,System.currentTimeMillis(),true,old)
            assertNull("Setting the clock must not date unchanged old readings",store.snapshot().readings.single().measuredAt)
            val repaired=Kn550LtProtocol.decodeHistory(Kn550LtProtocol.timePayload(LocalDateTime.now().minusMinutes(10))+bytes(raw).drop(6).toByteArray())
            assertEquals(0,store.save("TEST",repaired,System.currentTimeMillis(),true,old))
            val record=store.snapshot().readings.single()
            assertEquals(raw,record.originalRawHex)
            assertNull("Rewritten history alone is not date evidence",record.measuredAt)
            val confirmed=LocalDateTime.now().minusHours(1).withNano(0)
            store.confirmTime(record.id,confirmed)
            store.save("TEST",repaired,System.currentTimeMillis(),false)
            val reopened=BloodPressureStore(context).snapshot().readings.single()
            assertEquals("user_confirmed",reopened.timeQuality)
            assertEquals(confirmed.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),reopened.measuredAt)
            assertEquals(2,reopened.aliases.size)
            val baseline=LocalDateTime.now().minusMinutes(5)
            store.clockVerified("TEST",baseline,baseline.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
            val fresh=Kn550LtProtocol.decodeHistory(Kn550LtProtocol.timePayload(LocalDateTime.now().minusMinutes(1))+bytes(raw).drop(6).toByteArray())
            store.save("TEST",fresh,System.currentTimeMillis(),true)
            assertEquals(2,store.snapshot().readings.size)
            assertNotNull(store.snapshot().readings.first {it.rawHex==fresh.single().rawHex}.measuredAt)
        }finally{dir.deleteRecursively()}
    }

    /** Explicit local fixture only; never includes owner data in the test APK. */
    @Test fun importRecoveredReading() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bpImport")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val file=File(app.filesDir,"bp-recovery-private.json")
        val data=Json.parseToJsonElement(file.readText()).jsonObject
        val rows=Kn550LtProtocol.decodeHistory(bytes(data.getValue("raw").jsonPrimitive.content))
        app.root.bloodPressureStore.save(data.getValue("address").jsonPrimitive.content,rows,data.getValue("receivedAt").jsonPrimitive.long,false)
        assertTrue(app.root.bloodPressureStore.snapshot().readings.any {it.rawHex==rows.single().rawHex})
        file.delete()
    }

    @Test fun liveSavedHistoryAndClock()=runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bpLive")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        app.startActivity(Intent(app,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("open_health",true))
        delay(2000)
        val started=System.currentTimeMillis()
        val controller=app.root.bloodPressure
        withContext(Dispatchers.Main){controller.sync()}
        assertTrue(controller.state.value.message,controller.state.value.busy)
        withTimeout(220_000){controller.state.first {!it.busy}}
        assertTrue(controller.state.value.message,(controller.store.snapshot().clockVerifiedAt?:0)>=started)
        assertTrue(controller.state.value.message,controller.state.value.message.contains("Monitor clock verified"))
        assertTrue(controller.store.snapshot().readings.isNotEmpty())
    }
}
