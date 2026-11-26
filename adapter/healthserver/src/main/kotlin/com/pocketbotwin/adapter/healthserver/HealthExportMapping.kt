package com.pocketbotwin.adapter.healthserver

import com.pocketbotwin.core.contracts.HealthExportRecord
import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.time.*

data class HealthMappedItem(val identity:String,val payload:JsonObject,val kind:String="scalar_observation",val deleted:Boolean=false)
data class HealthMapping(val items:List<HealthMappedItem> = emptyList(),val reasons:Map<String,Int> = emptyMap(),val deletedSource:Boolean=false)

/** Explicit endpoint registry mappings. Native JSON is never sent as a scalar payload. */
object HealthExportMapping {
    private val json=Json {ignoreUnknownKeys=true}
    fun hash(text:String)=MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString(""){"%02x".format(it)}
    fun sourceKey(row:HealthExportRecord)=row.source+":"+hash(row.identity)
    private val units=mapOf("heart_rate" to "beats/min","heart_rate_min" to "beats/min","heart_rate_max" to "beats/min",
        "hr_sample_min" to "beats/min","hr_sample_max" to "beats/min","hr_sample_mean" to "beats/min",
        "rmssd" to "ms","sdnn" to "ms","respiration_rate" to "breaths/min","oxygen_saturation" to "%",
        "oxygen_interval_min" to "%","oxygen_interval_max" to "%","stress_score" to "score","stress_min" to "score","stress_max" to "score",
        "skin_temperature_processed" to "°C","skin_nightly_median" to "°C","skin_baseline" to "°C","skin_deviation" to "°C",
        "steps" to "count","walking_steps" to "count","running_steps" to "count","ring_step_subtotal" to "count","hr_sample_count" to "count",
        "observed_awakenings" to "count","sleep_score" to "points","sleep_efficiency" to "%")
    private val pulmonary=mapOf("fvc" to "L","fev1" to "L","fev6" to "L","vext" to "L","fivc" to "L","pef" to "L/min",
        "fef2575" to "L/s","fef25" to "L/s","fef50" to "L/s","fef75" to "L/s","pif" to "L/s","fev1_fvc" to "%","fet" to "s")
    private fun decimal(value:Double)=java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    private fun scalar(metric:String,value:String,unit:String,source:String)=buildJsonObject {
        put("metric_id",metric);put("value",value);put("unit",unit);put("source_type",source);put("validity","valid")
    }
    private fun timed(base:JsonObject,start:Long,end:Long?,offset:Int,zone:String?=null)=JsonObject(base+buildJsonObject {
        require(offset%60==0 && offset in -64800..64800)
        val time=Instant.ofEpochMilli(start).atOffset(ZoneOffset.ofTotalSeconds(offset))
        put("clinical_date",time.toLocalDate().toString());put("time_precision","second");put("measured_start",time.toString())
        if(end!=null && end>start)put("measured_end",Instant.ofEpochMilli(end).atOffset(ZoneOffset.ofTotalSeconds(offset)).toString())
        put("original_offset_minutes",offset/60);put("timezone",zone ?: "Etc/UTC");put("timezone_provenance",if(zone==null)"offset_only" else "source")
    })
    private fun native(value:JsonElement):JsonElement=when(value) {
        is JsonObject -> JsonObject(value.mapValues {native(it.value)})
        is JsonArray -> JsonArray(value.map(::native))
        is JsonPrimitive -> if(!value.isString && value.doubleOrNull!=null && value.longOrNull==null)JsonPrimitive(java.math.BigDecimal(value.content).stripTrailingZeros().toPlainString()) else value
    }
    fun map(row:HealthExportRecord):HealthMapping {
        if(row.deleted)return HealthMapping(deletedSource=true)
        val key=sourceKey(row);val items=mutableListOf<HealthMappedItem>();val reasons=linkedMapOf<String,Int>()
        fun skip(reason:String,n:Int=1){reasons[reason]=(reasons[reason]?:0)+n}
        fun emit(metric:String,payload:JsonObject){items+=HealthMappedItem("$key:$metric",payload)}
        when(row.source) {
            "blood_pressure" -> {
                val p=json.parseToJsonElement(row.payload).jsonObject
                val measured=p["measuredAt"]?.jsonPrimitive?.longOrNull
                val at=measured?:p.getValue("receivedAt").jsonPrimitive.long
                val zone=p.getValue("zone").jsonPrimitive.content
                val offset=ZoneId.of(zone).rules.getOffset(Instant.ofEpochMilli(at)).totalSeconds
                val flags=listOf("bodyMovement","cuffLoose","irregularHeartbeat").filter {p[it]?.jsonPrimitive?.booleanOrNull==true}
                val quality=p.getValue("timeQuality").jsonPrimitive.content
                val qualification=buildList {
                    add(if(measured==null)"Measurement time unknown; timestamp is phone reception time" else "Measurement time: $quality")
                    if(flags.isNotEmpty())add("Monitor flags: "+flags.joinToString(", "))
                }.joinToString("; ")
                for((field,metric,unit) in listOf(
                    Triple("systolic","blood_pressure_systolic","mmHg"),
                    Triple("diastolic","blood_pressure_diastolic","mmHg"),
                    Triple("pulse","blood_pressure_pulse","beats/min"))) {
                    val value=p.getValue(field).jsonPrimitive.int
                    require(value>=0)
                    emit(metric,JsonObject(timed(scalar(metric,value.toString(),unit,"direct_device"),at,null,offset,zone)+buildJsonObject {
                        put("device_id",p.getValue("device"));put("device_model","KN-550LT")
                        put("decoder_version","kn550lt-v1");put("measurement_group_id",row.identity)
                        put("timestamp_basis",if(measured==null)"phone_received" else "measurement")
                        put("measurement_time_verified",measured!=null)
                        put("validity",if(measured==null || flags.isNotEmpty())"unqualified" else "valid")
                        put("qualification",qualification);put("native_record",native(p))
                    }))
                }
            }
            "phone_steps" -> {
                val p=json.parseToJsonElement(row.payload).jsonObject
                val intervals=p.getValue("intervals").jsonArray
                val total=intervals.fold(0L){sum,v->Math.addExact(sum,v.jsonObject.getValue("count").jsonPrimitive.long)}
                require(total>=0)
                emit("phone_steps",JsonObject(scalar("phone_steps",total.toString(),"count","phone_recording")+buildJsonObject {
                    put("clinical_date",p.getValue("date"));put("time_precision","day")
                }))
            }
            "heart" -> {
                val v=json.decodeFromString<HealthEvent>(row.payload)
                if(v.bpm!=null) {
                    run {
                        // Host receive time is an actual UTC instant; preserve its measurement qualification.
                        emit("bpm",JsonObject(timed(scalar("bpm",v.bpm.toString(),"beats/min",if(v.source in setOf(HeartRateSource.INDEPENDENT_RING,HeartRateSource.STANDARD_BLE))"direct_device" else v.source.name.lowercase()),v.measurementAt?:v.receivedAt,null,0)+buildJsonObject {
                            put("decoder_version",v.decoderVersion);put("qualification",if(v.measurementAt==null)"Phone reception time; ${v.quality}" else v.quality)
                            v.deviceId?.let {put("device_id",it)}
                        }))
                    }
                }
            }
            "metric" -> {
                val v=json.decodeFromString<HealthMetricObservation>(row.payload)
                val unit=units[v.kind]?:v.unit.orEmpty()
                val normalizeBpm=unit=="beats/min" && v.unit=="bpm"
                // Preserve unsupported/unqualified native values and their qualification; the endpoint owns acceptance.
                val offset=v.offsetSeconds?:0
                val source=if(v.decoderVersion.contains("native"))"native_derived" else "direct_device"
                emit(v.kind,JsonObject(timed(scalar(v.kind,decimal(v.value),if(normalizeBpm)unit else v.unit.orEmpty(),source),v.start,v.end,offset)+buildJsonObject {
                    put("validity",if(v.qualified)"valid" else "unqualified")
                    put("qualification",v.qualification);put("statistic",v.statistic);put("decoder_version",v.decoderVersion);put("device_id",v.device)
                    put("original_offset_available",v.offsetSeconds!=null)
                    if(normalizeBpm){put("original_value",decimal(v.value));put("original_unit","bpm");put("unit_normalization_version","bpm-to-beats-per-minute-v1")}
                    put("processing_receipt",buildJsonObject {put("decoder_version",v.decoderVersion);put("raw_digest",v.rawDigest);put("source_record_id",v.identity);put("qualification",v.qualification)})
                    put("native_record",native(json.parseToJsonElement(row.payload)))
                }))
            }

            "body_circumference","body_profile","body_goals" -> {
                val p=json.parseToJsonElement(row.payload).jsonObject
                val at=(p["at"]?:p["updatedAt"])!!.jsonPrimitive.long
                val zone=p["zone"]?.jsonPrimitive?.content
                val offset=zone?.let {ZoneId.of(it).rules.getOffset(Instant.ofEpochMilli(at)).totalSeconds}?:0
                items+=HealthMappedItem("$key:record",timed(buildJsonObject {
                    put("source_type","manual");put("native_record",native(p))
                },at,null,offset,zone),row.source)
            }
            "body" -> {
                val v=json.decodeFromString<BodyMeasurement>(row.payload);val o=v.observation
                val zone=ZoneId.of(o.zone);val offset=zone.rules.getOffset(Instant.ofEpochMilli(o.at)).totalSeconds
                for((metric,value) in v.values) {
                    val name=metric.name.lowercase()
                    val source=when(o.source){BodySource.DIRECT_SCALE->"direct_scale";BodySource.MANUAL->"manual";BodySource.IMPORTED->"imported_file"}
                    emit(name,JsonObject(timed(scalar(name,decimal(value.value),metric.unit,source),o.at,null,offset,o.zone)+buildJsonObject {
                        put("decoder_version",o.decoder);put("device_id",o.device);put("profile_revision",v.profile.revision)
                        put("algorithm_version",value.algorithm);put("estimated",value.estimated);put("qualification",value.qualification)
                        put("stable",o.stable);put("native_record",native(json.parseToJsonElement(row.payload)))
                    }))
                }
            }
            "breathing" -> {
                val v=json.decodeFromString<BreathSession>(row.payload)
                val selected=v.trials.filter {it.complete}.maxByOrNull {(it.metrics["fvc"]?:0.0)+(it.metrics["fev1"]?:0.0)}?:v.trials.firstOrNull()
                val offset=ZoneId.of(v.zone).rules.getOffset(Instant.ofEpochMilli(v.at)).totalSeconds
                val payload=timed(buildJsonObject {
                    put("source_type",when(v.source){"MIR_BLE"->"direct_device";"MANUAL"->"manual";else->"imported_file"})
                    put("status",v.status);put("device_id",v.device);put("firmware",v.firmware)
                    put("values",buildJsonObject {selected?.metrics?.forEach {(k,n)->put(k,decimal(n))}})
                    put("native_record",native(json.parseToJsonElement(row.payload)))
                },v.at,null,offset,v.zone)
                items+=HealthMappedItem("$key:session",payload,"pulmonary_session")
            }
            "sleep" -> {
                val v=json.decodeFromString<SleepRecord>(row.payload)
                val payload=timed(buildJsonObject {
                    put("source_type",v.source.name.lowercase());put("device_id",v.device);put("complete",v.complete)
                    v.sleepMillis?.let {put("sleep_seconds",decimal(it/1000.0))}
                    put("decoder_version",v.decoderVersion)
                    put("stages",buildJsonArray {v.stages.forEach {stage->add(buildJsonObject {
                        put("start",Instant.ofEpochMilli(stage.start).atOffset(ZoneOffset.ofTotalSeconds(v.offsetSeconds)).toString())
                        put("end",Instant.ofEpochMilli(stage.end).atOffset(ZoneOffset.ofTotalSeconds(v.offsetSeconds)).toString())
                        put("stage",stage.stage.name.lowercase())
                    })}})
                    put("native_record",native(json.parseToJsonElement(row.payload)))
                },v.start,v.end,v.offsetSeconds)
                items+=HealthMappedItem("$key:session",payload,"sleep_session")
            }
            "workout" -> {
                val v=json.decodeFromString<Workout>(row.payload)
                if(v.state==WorkoutState.DISCARDED)return HealthMapping(deletedSource=true)
                val payload=timed(buildJsonObject {
                    put("activity",v.activity);put("state",v.state.name.lowercase());put("source_type",v.source)
                    v.durationMillis?.let {put("duration_seconds",decimal(it/1000.0))}
                    put("clock_discontinuity",v.clockChanged);put("native_record",native(json.parseToJsonElement(row.payload)))
                },v.startedAt,v.endedAt,0)
                items+=HealthMappedItem("$key:session",payload,"workout")
            }
            else -> skip("Unsupported source ${row.source}")
        }
        return HealthMapping(items,reasons)
    }
}
