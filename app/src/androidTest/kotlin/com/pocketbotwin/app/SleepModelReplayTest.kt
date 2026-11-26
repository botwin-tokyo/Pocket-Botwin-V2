package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.json.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class SleepModelReplayTest {
    @Test fun invalidEarlierSegmentDoesNotBlockLaterStageResults() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sleepReplay")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val directory=File(app.cacheDir,"sleep-failure-test-${java.util.UUID.randomUUID()}").apply{mkdirs()}
        val isolated=object:android.content.ContextWrapper(app){override fun getNoBackupFilesDir()=directory}
        val db=androidx.room.Room.inMemoryDatabaseBuilder(app,com.pocketbotwin.feature.health.HealthDatabase::class.java).build()
        try {
            val repository=com.pocketbotwin.feature.health.RoomSleepRepository(db)
            val analysis=SleepAnalysis(isolated,repository)
            File(app.filesDir,"sleep-analysis-private.zip").inputStream().use{analysis.importPack(it)}
            val rawDir=File(directory,"sleep-analysis/records")
            val components=rawDir.listFiles()!!.map{Json.parseToJsonElement(it.readText()).jsonObject}
            val raw=components.first{it["kind"]!!.jsonPrimitive.content=="raw"}
            val summary=components.first{it["kind"]!!.jsonPrimitive.content=="summary" && it["id"]==raw["id"]}
            val invalid=JsonObject(raw.toMutableMap().apply {
                put("id",JsonPrimitive("invalid-timing"))
                put("bins",JsonArray(raw["bins"]!!.jsonArray.map { bin ->
                    JsonObject(bin.jsonObject.toMutableMap().apply {
                        // Advancing ticks exceed the real per-epoch timing limit.
                        put("rri_info",JsonArray(List(4){JsonArray(listOf(JsonPrimitive(0),JsonPrimitive(255),JsonPrimitive(900)))}))
                    })
                }))
            })
            val badRaw=File(rawDir,"earlier-invalid.json").apply{writeText(invalid.toString());setLastModified(1)}
            File(rawDir,"earlier-summary.json").apply {
                writeText(JsonObject(summary.toMutableMap().apply{put("id",JsonPrimitive("invalid-timing"))}).toString())
                setLastModified(1)
            }
            // A malformed archived file must also be isolated during the summary scan.
            val malformed=File(rawDir,"malformed.json").apply{writeText("{");setLastModified(1)}
            analysis.analyze()
            val done=withTimeout(60000){analysis.state.first{!it.running}}
            assertEquals(done.message,2,done.failedRecords)
            assertTrue(done.message,done.message.contains("4 new results"))
            val records=repository.observeSleep(100).first()
            assertEquals(4,records.size)
            assertTrue(records.all{it.record.stages.isNotEmpty()})
            assertTrue(badRaw.isFile && malformed.isFile)
            analysis.analyze()
            val repeat=withTimeout(60000){analysis.state.first{!it.running}}
            assertEquals(2,repeat.failedRecords)
            assertTrue(repeat.message,repeat.message.contains("0 new results"))
            assertEquals(4,repository.observeSleep(100).first().size)
        } finally {db.close();directory.deleteRecursively()}
    }

    @Test fun reanalyzeOwnerSavedSleep() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sleepRepair")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        assertTrue(app.root.sleepAnalysis.state.value.ready)
        app.root.sleepSync.setAutomatic(true)
        app.root.sleepAnalysis.analyze()
        val done=withTimeout(180000){app.root.sleepAnalysis.state.first{!it.running}}
        assertTrue(done.message,done.message.startsWith("Local analysis complete:"))
        assertTrue(app.root.sleepSync.state.value.automatic)
        val result=android.os.Bundle().apply {
            putString("sleepAnalysis",done.message)
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0,result)
    }

    @Test fun privatePackProducesFourLocalResultsAndRepeatIsIdempotent() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sleepReplay")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val isolated=object:android.content.ContextWrapper(app){override fun getNoBackupFilesDir()=File(app.cacheDir,"sleep-analysis-test-${java.util.UUID.randomUUID()}").apply{mkdirs()}}
        val db=androidx.room.Room.inMemoryDatabaseBuilder(app,com.pocketbotwin.feature.health.HealthDatabase::class.java).build()
        try {
            val repository=com.pocketbotwin.feature.health.RoomSleepRepository(db)
            val analysis=SleepAnalysis(isolated,repository)
            File(app.filesDir,"sleep-analysis-private.zip").inputStream().use{analysis.importPack(it)}
            analysis.analyze()
            val done=withTimeout(30000){analysis.state.first{!it.running}}
            assertTrue(done.message,done.message.contains("4 new results"))
            val records=repository.observeSleep(100).first()
            assertEquals(4,records.size)
            assertTrue(records.all{it.acquisition=="LOCAL_MODEL_ANALYSIS" && it.record.stages.isNotEmpty() && it.record.source==com.pocketbotwin.core.model.SleepSource.SAMSUNG_EXPORT})
            analysis.analyze()
            val again=withTimeout(30000){analysis.state.first{!it.running}}
            assertTrue(again.message,again.message.contains("0 new results"))
            assertEquals(4,repository.observeSleep(100).first().size)
            val components=java.util.zip.ZipFile(File(app.filesDir,"sleep-analysis-private.zip")).use{z->z.getInputStream(z.getEntry("records.jsonl")).bufferedReader().readLines().map{Json.parseToJsonElement(it).jsonObject}}
            val summaries=components.filter{it["kind"]!!.jsonPrimitive.content=="summary"}.map{s ->
                val id=s["id"]!!.jsonPrimitive.content.replace("-","").chunked(2).reversed().joinToString("")
                com.pocketbotwin.adapter.ring.RingSleepSummary(s["start"]!!.jsonPrimitive.long,s["end"]!!.jsonPrimitive.long,null,s["offset"]!!.jsonPrimitive.int*1000,id,null,1,null,s["bedDelay"]!!.jsonPrimitive.long,s["wakeDelay"]!!.jsonPrimitive.long) to byteArrayOf()
            }
            val raws=components.filter{it["kind"]!!.jsonPrimitive.content=="raw"}.map{r ->
                val bins=r["bins"]!!.jsonArray.map{v->val b=v.jsonObject;com.pocketbotwin.adapter.ring.RingSleepBin(b["acc"]!!.jsonArray.map{it.jsonPrimitive.long},b["rri_info"]!!.jsonArray.map{it.jsonArray.map{it.jsonPrimitive.int}})}
                com.pocketbotwin.adapter.ring.RingRawSleep(r["id"]!!.jsonPrimitive.content,null,null,2,bins,byteArrayOf())
            }
            analysis.capture(com.pocketbotwin.adapter.ring.RingHistoryBatch(1,summaries,raws,true,0,emptyList()),"private-replay-device")
            analysis.analyze()
            val direct=withTimeout(30000){analysis.state.first{!it.running}}
            assertTrue(direct.message,direct.message.contains("4 new results"))
            assertEquals(4,repository.observeSleep(100).first().count{it.record.source==com.pocketbotwin.core.model.SleepSource.DIRECT_RING})
        }finally{db.close()}
    }
    @Test fun privateReferenceInference() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sleepReplay")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val root=File(app.filesDir,"sleep-model-replay")
        val manifest=Json.parseToJsonElement(File(root,"manifest.json").readText()).jsonObject
        val model=File(root,"tcn_ibi_t2v_stages_sum_214_l8_db6.tflite")
        assertEquals(manifest["assets"]!!.jsonObject[model.name]!!.jsonPrimitive.content,SleepModelRunner.sha256(model))
        for(record in manifest["records"]!!.jsonArray) {
            val meta=record.jsonObject;val dir=File(root,meta["sleep_uuid"]!!.jsonPrimitive.content)
            val epochs=meta["epochs"]!!.jsonPrimitive.int
            val inputs=(0..2).map { i ->val b=ByteBuffer.wrap(File(dir,"input$i.f32").readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();FloatArray(b.remaining()).also{b.get(it)} }
            val probabilities=SleepModelRunner.infer(model,inputs,epochs)
            val bytes=ByteBuffer.allocate(probabilities.size*4).order(ByteOrder.LITTLE_ENDIAN).apply{asFloatBuffer().put(probabilities)}.array()
            File(dir,"output.f32").writeBytes(bytes)
            assertEquals(epochs*4,probabilities.size)
            val start=meta["bed_time"]!!.jsonPrimitive.long
            val aligned=app.root.sleepAnalysis.align(probabilities,start,meta["wake_time"]!!.jsonPrimitive.long,meta["bed_delay"]!!.jsonPrimitive.long,meta["wake_delay"]!!.jsonPrimitive.long)
            val expected=Json.parseToJsonElement(File(dir,"predicted-stages.json").readText()).jsonObject["external_stages"]!!.jsonArray.map{it.jsonPrimitive.int}
            val mapping=mapOf(com.pocketbotwin.core.model.SleepStage.LIGHT to 40002,com.pocketbotwin.core.model.SleepStage.DEEP to 40003,com.pocketbotwin.core.model.SleepStage.REM to 40004,com.pocketbotwin.core.model.SleepStage.AWAKE to 40001)
            assertEquals(expected.size*30000L,aligned.sumOf{it.end-it.start})
            expected.forEachIndexed{i,label->assertEquals("Aligned stage $i",label,mapping[aligned.first{start+i*30000L in it.start until it.end}.stage])}
        }
    }
}
