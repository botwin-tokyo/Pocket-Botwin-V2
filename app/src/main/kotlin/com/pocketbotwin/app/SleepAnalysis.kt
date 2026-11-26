package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.adapter.ring.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.health.RoomSleepRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

data class SleepAnalysisState(val running:Boolean=false,val ready:Boolean=false,val message:String="Local classifier requires a private model pack",val failedRecords:Int=0)

/** Independently executed reconstruction, using privately supplied Samsung-trained weights. */
class SleepAnalysis(context:Context,private val repository:RoomSleepRepository,private val score:(suspend (SleepRecord)->Unit)?=null) {
    private val root=File(context.noBackupFilesDir,"sleep-analysis").apply{mkdirs()}
    private val raw=File(root,"records").apply{mkdirs()}
    private val model=File(root,MODEL)
    private val quantiles=File(root,QUANTILES)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutable=MutableStateFlow(SleepAnalysisState(ready=ready(),message=if(ready())"Local model installed; ready to analyze saved sleep data" else "Local classifier requires a private model pack"))
    val state=mutable.asStateFlow()
    private var job:Job?=null
    private fun ready()=model.isFile && quantiles.isFile
    companion object {
        const val MODEL="tcn_ibi_t2v_stages_sum_214_l8_db6.tflite"
        const val QUANTILES="quantiles_db6_vertical.txt"
        const val ALGORITHM="pb-reconstructed-tcn-8acc-v1-samsung-weights-experimental"
        val hashes=mapOf(MODEL to "6c620fd0763898e08c5409def88be4e232abe8764f185415ce7ad68d5d8965ee",QUANTILES to "ac4ccfb0faa579ef851beb7a2101684bf892256d75fa607b35308c622f450ae5")
    }
    private fun write(target:File,bytes:ByteArray) {
        require(bytes.size<=4*1024*1024)
        require(root.walkTopDown().filter{it.isFile}.sumOf{it.length()}+bytes.size<64L*1024*1024){"Analysis storage full"}
        val temp=File(target.parentFile,target.name+".tmp")
        FileOutputStream(temp).use{it.write(bytes);it.fd.sync()}
        check(temp.renameTo(target)){"Could not save analysis data"}
    }
    private fun save(value:JsonObject) {
        val bytes=value.toString().toByteArray()
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val file=File(raw,"$hash.json");if(!file.exists())write(file,bytes)
    }
    /** Normalized data is supplemental to the byte-exact history journal. Persist before ACK. */
    @Synchronized fun capture(batch:RingHistoryBatch,device:String) {
        batch.summaries.forEach { (s,_) ->
            if((s.end ?: Long.MAX_VALUE)>System.currentTimeMillis()+300000)return@forEach
            val id=RingHistoryCodec.uuid(requireNotNull(s.uuidHex).chunked(2).map{it.toInt(16).toByte()}.toByteArray())
            save(buildJsonObject {
                put("kind","summary");put("id",id);put("source",SleepSource.DIRECT_RING.name);put("device",device)
                put("start",requireNotNull(s.start));put("end",requireNotNull(s.end));put("offset",requireNotNull(s.offsetRaw)/1000)
                put("bedDelay",requireNotNull(s.bedtimeDelayMillis));put("wakeDelay",requireNotNull(s.wakeDelayMillis))
            })
        }
        batch.rawSleep.forEach { r ->save(buildJsonObject {
            put("kind","raw");put("id",requireNotNull(r.sleepId));put("version",r.version ?: -1)
            put("source",SleepSource.DIRECT_RING.name);put("device",device)
            put("bins",JsonArray(r.bins.map { b->buildJsonObject {
                put("acc",JsonArray(b.motion.map{JsonPrimitive(it)}));put("rri_info",JsonArray(b.intervals.map{JsonArray(it.map{JsonPrimitive(it)})}))
            }}))
        })}
    }
    /** No arbitrary file paths from ZIP. Fixed pinned assets and bounded JSONL records only. */
    suspend fun importPack(input:InputStream)=withContext(Dispatchers.IO) {
        check(!state.value.running){"Analysis is running"}
        val entries=linkedMapOf<String,ByteArray>();var total=0
        ZipInputStream(input).use { zip ->
            while(true) {
                val entry=zip.nextEntry ?: break
                require(!entry.isDirectory && entry.name in listOf(MODEL,QUANTILES,"records.jsonl") && entry.name !in entries){"Unsupported pack entry"}
                val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                while(true){val n=zip.read(buffer);if(n<0)break;total+=n;require(total<=12*1024*1024){"Pack too large"};output.write(buffer,0,n)}
                entries[entry.name]=output.toByteArray()
            }
        }
        for((name,hash) in hashes)entries[name]?.let { bytes ->
            require(java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}==hash){"Unsupported model version"}
        }
        val records=entries["records.jsonl"]?.decodeToString()?.lineSequence()?.filter{it.isNotBlank()}?.map{Json.parseToJsonElement(it).jsonObject}?.toList().orEmpty()
        require(records.size<=100)
        records.forEach{require(it["source"]?.jsonPrimitive?.content==SleepSource.SAMSUNG_EXPORT.name){"Reference pack must retain export provenance"};validate(it)}
        for((name,_)in hashes)entries[name]?.let{write(File(root,name),it)}
        records.forEach{save(it)}
        mutable.value=SleepAnalysisState(ready=ready(),message="Private pack saved: ${records.size} reference components. Ready to analyze.")
    }
    private fun validate(v:JsonObject) {
        require(v["id"]!!.jsonPrimitive.content.length in 1..200)
        require(v["device"]!!.jsonPrimitive.content.length in 1..200)
        require(v["kind"]!!.jsonPrimitive.content in listOf("summary","raw"))
        SleepSource.valueOf(v["source"]!!.jsonPrimitive.content)
        if(v["kind"]!!.jsonPrimitive.content=="raw")require(v["bins"]!!.jsonArray.size in 2 until 2880)
        else {val start=v["start"]!!.jsonPrimitive.long;val end=v["end"]!!.jsonPrimitive.long;require(start>0 && end>start && end-start<=86400000);require(v["bedDelay"]!!.jsonPrimitive.long in 0..86400000);require(v["wakeDelay"]!!.jsonPrimitive.long in 0..86400000)}
    }
    @Synchronized fun analyze() {
        if(job?.isActive==true)return
        mutable.value=mutable.value.copy(running=true,message="Analyzing saved motion and interval data locally",failedRecords=0)
        job=scope.launch {
            try {
                require(ready()){"Import a private model pack first"}
                hashes.forEach{(name,hash)->require(SleepModelRunner.sha256(File(root,name))==hash){"Model integrity check failed"}}
                val q=quantiles.readLines().map{it.toDouble()}
                val files=raw.listFiles().orEmpty().filter{it.extension=="json"}.sortedWith(compareBy<File>{it.lastModified()}.thenBy{it.name})
                // A bad saved segment must not prevent later nights from being classified.
                // Keep originals and count failed files once, including malformed summaries.
                val failed=mutableSetOf<String>()
                val summaries=mutableMapOf<String,JsonObject>()
                for(file in files) {
                    ensureActive()
                    try {
                        val value=Json.parseToJsonElement(file.readText()).jsonObject
                        if(value["kind"]!!.jsonPrimitive.content=="summary")summaries[key(value)]=value
                    }catch(c:CancellationException){throw c}catch(_:Exception){failed+=file.name}
                }
                var saved=0;var skipped=0
                for(file in files) {
                    ensureActive()
                    if(file.name in failed)continue
                    try {
                    val r=Json.parseToJsonElement(file.readText()).jsonObject
                    if(r["kind"]!!.jsonPrimitive.content!="raw")continue
                    val s=summaries[key(r)]
                    if(s==null || r["version"]!!.jsonPrimitive.int!=2){skipped++;continue}
                    validate(s);validate(r)
                    val bins=r["bins"]!!.jsonArray.map { b ->val o=b.jsonObject;RingSleepBin(o["acc"]!!.jsonArray.map{it.jsonPrimitive.long},o["rri_info"]!!.jsonArray.map{it.jsonArray.map{it.jsonPrimitive.int}}) }
                    val start=s["start"]!!.jsonPrimitive.long;val end=s["end"]!!.jsonPrimitive.long
                    if(end>System.currentTimeMillis()+300000){skipped++;continue}
                    val bed=s["bedDelay"]!!.jsonPrimitive.long;val wake=s["wakeDelay"]!!.jsonPrimitive.long
                    val inputs=SleepModelInputs.prepare(bins,start+bed,end+wake-30000,q)
                    // Missing interval coverage remains visibly unclassified instead of a confident stage chart.
                    if(inputs.zeros>bins.size*60/2 || inputs.padded>bins.size*60/4){skipped++;continue}
                    val scores=SleepModelRunner.infer(model,inputs.tensors,bins.size)
                    val stages=align(scores,start,end,bed,wake)
                    val duration=stages.filter{it.stage in listOf(SleepStage.LIGHT,SleepStage.DEEP,SleepStage.REM)}.sumOf{it.end-it.start}
                    val record=SleepRecord(SleepSource.valueOf(s["source"]!!.jsonPrimitive.content),s["id"]!!.jsonPrimitive.content,s["device"]!!.jsonPrimitive.content,start,end,s["offset"]!!.jsonPrimitive.int,
                        sleepMillis=duration,stages=stages,stageAlgorithm=ALGORITHM,complete=stages.sumOf{it.end-it.start}==end-start,decoderVersion="pb-sleep-analysis-v1")
                    val savedResult=repository.saveAnalysis(listOf(record))
                    saved+=savedResult.added
                    if(savedResult.deleted==0) score?.invoke(record)
                    }catch(c:CancellationException){throw c}catch(_:Exception){failed+=file.name}
                }
                mutable.value=mutable.value.copy(failedRecords=failed.size,message="Local analysis complete: $saved new results; $skipped missing/unsupported records; ${failed.size} records could not be analyzed and were retained. Experimental Samsung-weight reconstruction.")
            }catch(c:CancellationException){throw c}catch(e:Exception){mutable.value=mutable.value.copy(message="Analysis incomplete: ${e.message}")}
            finally{mutable.value=mutable.value.copy(running=false,ready=ready())}
        }
    }
    private fun key(v:JsonObject)=listOf("source","device","id").joinToString("|"){v[it]!!.jsonPrimitive.content}
    internal fun align(scores:FloatArray,start:Long,end:Long,bed:Long,wake:Long):List<SleepStageInterval> {
        val n=scores.size/4;require(n>0 && scores.size%4==0)
        val total=((end-start)/30000).toInt();val expected=((end-start+wake-bed)/30000).toInt()
        require(total in 1..2880 && expected in 1..2880)
        val raw=IntArray(n){i->(0..3).maxBy{scores[i*4+it]}}
        val ratio=n.toFloat()/expected
        val sampled=IntArray(expected){raw[kotlin.math.floor((it.toFloat()*ratio).toDouble()+.5).toInt().coerceIn(0,n-1)]}
        var prefix=(bed/30000).toInt();if(total>sampled.size+prefix)prefix+=total-sampled.size-prefix
        require(total<=sampled.size+prefix)
        val aligned=IntArray(total){if(it<prefix)0 else sampled[it-prefix]}
        val tail=aligned.reversed().takeWhile{it==3}.size
        val kept=if(tail>10)total-(tail-2)else total
        val mapping=listOf(SleepStage.LIGHT,SleepStage.DEEP,SleepStage.REM,SleepStage.AWAKE)
        val result=mutableListOf<SleepStageInterval>()
        repeat(kept) {i->val stage=mapping[aligned[i]];val t=start+i*30000L;val last=result.lastOrNull()
            if(last?.stage==stage)result[result.lastIndex]=last.copy(end=t+30000)else result.add(SleepStageInterval(t,t+30000,stage))
        }
        return result
    }
}
