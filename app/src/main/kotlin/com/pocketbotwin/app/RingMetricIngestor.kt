package com.pocketbotwin.app

import com.pocketbotwin.adapter.ring.*
import com.pocketbotwin.core.contracts.HealthMetricRepository
import com.pocketbotwin.core.model.*
import java.security.MessageDigest

/** Runs after original archive durability; decoding failure cannot destroy other metric bodies. */
class RingMetricIngestor(private val store:HealthMetricRepository,private val context:android.content.Context?=null) {
    suspend fun ingest(batch:RingHistoryBatch,device:String) {
        for(original in batch.records) {
            if(original.feature==0xe2 && context!=null) {NativeMetricProcessing(context,store).oxygen(original.body,device);continue}
            val digest=sha(original.body)
            val key=sha("$device/${original.feature}/$digest/${RingMetricDecoder.VERSION}".toByteArray())
            val result=try {RingMetricDecoder.decode(original.feature,original.body)}
                catch(e:IllegalArgumentException) {
                    store.saveMetrics(MetricReceipt(key,original.feature,RingMetricDecoder.VERSION,"malformed",(e.message ?: "Malformed record").take(1000),System.currentTimeMillis()),emptyList())
                    continue
                }
            val observations=result.records.flatMap {record -> record.values.map {value ->
                val identity=sha("$device/${original.feature}/${record.sourceId ?: digest}/${record.startTimeMillis}/${record.endTimeMillis}/${value.name}/${value.statistic}".toByteArray())
                HealthMetricObservation(identity,value.name,value.value,value.unit,record.startTimeMillis,record.endTimeMillis,
                    record.offsetSeconds,device,record.sourceId,value.statistic,value.qualified,value.qualification,
                    record.decoderVersion,digest,record.flags + ("history_feature" to original.feature.toLong()))
            } }
            val status=when {
                observations.isEmpty() -> if(result.issues.isEmpty()) "empty" else "unsupported"
                observations.any {!it.qualified} || result.issues.isNotEmpty() -> "partial"
                else -> "decoded"
            }
            store.saveMetrics(MetricReceipt(key,original.feature,RingMetricDecoder.VERSION,status,
                result.issues.joinToString("; ").take(1000),System.currentTimeMillis()),observations)
            if(original.feature==0xe1 && context!=null) {
                var failure:String?=null
                val processed=try {NativeTemperatureMetrics.observations(context,NativeTemperatureMetrics.decodeRecords(original.body),digest,device)}
                    catch(c:kotlinx.coroutines.CancellationException){throw c}
                    catch(e:Exception){failure=e.message ?: "Temperature processing unavailable";emptyList()}
                    catch(e:LinkageError){failure=e.message ?: "Native temperature pack unavailable";emptyList()}
                store.saveMetrics(MetricReceipt(key+"/"+NativeTemperatureProcessor.ALGORITHM,original.feature,NativeTemperatureProcessor.ALGORITHM,
                    if(failure!=null)"processing_unavailable" else if(processed.isEmpty())"empty" else "experimental",
                    failure?.take(1000) ?: "Private native skin temperature; no personal baseline.",System.currentTimeMillis()),processed)
            }
        }
    }
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
}
