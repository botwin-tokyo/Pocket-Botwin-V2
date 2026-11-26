package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.core.contracts.HealthMetricRepository
import com.pocketbotwin.core.model.*
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json

/** Optional private algorithms; failure is receipted without blocking other archive records. */
internal class NativeMetricProcessing(private val context:Context,private val store:HealthMetricRepository) {
    suspend fun oxygen(bytes:ByteArray,device:String) {
        val digest=hash(bytes)
        val key=hash("$device/226/$digest/native-v1/${NativeHealthPack.SPO2_LIBRARY_SHA256}".toByteArray())
        val result=try {NativeHealthAlgorithms.processSpO2(context,bytes)}
            catch(c:CancellationException){throw c}
            catch(e:Exception){unavailable(key,226,e);return}
            catch(e:LinkageError){unavailable(key,226,e);return}
        val body=result.body
        val offset=body.offsetRaw?.takeIf {it%1000==0 && it/1000 in -64800..64800}?.div(1000)
        val values=result.minutes.filter {it.mean>0 && it.min>0}.mapIndexed {index,minute ->
            val identity=hash("$device/226/${body.uuidHex ?: digest}/${minute.endMillis}/$index/mean".toByteArray())
            HealthMetricObservation(identity,"oxygen_saturation",minute.mean.toDouble(),"%",minute.endMillis-60000,minute.endMillis,
                offset,device,body.uuidHex,"native_minute_mean",true,
                "Experimental private Samsung-native processing; not independently validated. Valid seconds ${result.validSecondCount}; reported coverage ${result.coveragePercent}%.",
                "spo2-native-v1/"+result.native.librarySha256,digest,
                mapOf("history_feature" to 226L,"coverage_percent" to result.coveragePercent.toLong(),"minimum" to minute.min.toLong(),"maximum" to minute.max.toLong()))
        }
        store.saveMetrics(MetricReceipt(key,226,"native-spo2-v1",if(values.isEmpty())"empty" else "experimental",
            "Private native replay qualified on retained ARM64 fixtures; prospective comparison remains open.",System.currentTimeMillis()),values)
    }
    suspend fun score(record:SleepRecord) {
        val digest=hash(Json.encodeToString(SleepRecord.serializer(),record).toByteArray())
        val key=hash("${record.device}/${record.source}/${record.sourceId}/score/$digest/${NativeSleepScore.LIBRARY_SHA256}".toByteArray())
        val result=try {NativeSleepScore.score(context,record)}
            catch(c:CancellationException){throw c}
            catch(e:Exception){unavailable(key,-10,e);return}
            catch(e:LinkageError){unavailable(key,-10,e);return}
        val values=listOfNotNull(result.nightScore?.let {"sleep_score" to it},"sleep_efficiency" to result.efficiencyPercent).map {(name,value)->
            HealthMetricObservation(hash("${record.device}/${record.source}/${record.sourceId}/${record.start}/${record.end}/$name".toByteArray()),
                name,value.toDouble(),if(name=="sleep_score")"points" else "%",record.start,record.end,record.offsetSeconds,
                record.device,record.sourceId,"night_summary",true,"Experimental private Samsung-native result from ${record.source}; complete 30-second stages required.",
                "sleep-score-native-v1/"+result.librarySha256,digest,mapOf("history_feature" to -10L))
        }
        store.saveMetrics(MetricReceipt(key,-10,"native-score-v1","experimental","Native scoring is separate from stage classification.",System.currentTimeMillis()),values)
    }
    private suspend fun unavailable(key:String,feature:Int,error:Throwable) {
        store.saveMetrics(MetricReceipt(key,feature,"native-v1","processing_unavailable",(error.message ?: error.javaClass.simpleName).take(1000),System.currentTimeMillis()),emptyList())
    }
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
}
