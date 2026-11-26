package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.*
import java.time.Instant

data class ParsedHealthImport(val events: List<HealthEvent>, val rejected: Int, val partialTail: Boolean, val runs:List<HealthRun> = emptyList(), val attempts:List<HealthAttempt> = emptyList())

object HealthImports {
    private const val LIMIT = 20 * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = false }
    private fun lines(bytes: ByteArray): Pair<List<String>, Boolean> {
        require(bytes.size <= LIMIT) { "Import exceeds 20 MiB" }
        val text = bytes.toString(Charsets.UTF_8)
        val partial = text.isNotEmpty() && !text.endsWith('\n')
        return text.split('\n').dropLast(1).filter { it.isNotBlank() } to partial
    }
    fun observer(bytes: ByteArray): ParsedHealthImport {
        val (lines, partial) = lines(bytes)
        val ordinals = mutableMapOf<String, Long>()
        var rejected = 0
        val events = lines.mapNotNull { line ->
            try {
                require(line.length <= 16384)
                val o = json.parseToJsonElement(line).jsonObject
                require(o["source"]?.jsonPrimitive?.content == "android_ble_observer")
                val session = o.getValue("observation_session_id").jsonPrimitive.content
                val ordinal = ordinals.getOrDefault(session, 0)
                ordinals[session] = ordinal + 1
                val hr = o["heart_rate"] as? JsonObject
                fun JsonObject.long(name: String) = this[name]?.jsonPrimitive?.longOrNull
                fun JsonObject.string(name: String) = this[name]?.jsonPrimitive?.contentOrNull
                HealthEvent("legacy/$session/$ordinal", "legacy/$session", ordinal,
                    o.long("received_at_epoch_millis") ?: error("Missing receive time"),
                    o.long("received_at_elapsed_realtime_nanos") ?: 0, HeartRateSource.IMPORTED_OBSERVER,
                    o.string("kind") ?: "unknown", o.string("summary") ?: "Imported observer event",
                    deviceId = o.string("ring_address"), bpm = hr?.get("value")?.jsonPrimitive?.intOrNull,
                    sequence = hr?.get("sequence")?.jsonPrimitive?.intOrNull,
                    protocolSession = hr?.long("session_id"), rawFlag = hr?.get("raw_flag")?.jsonPrimitive?.intOrNull,
                    decoderVersion = o.string("decoder_version") ?: "legacy-unknown",
                    serviceUuid = o.string("service_uuid"), characteristicUuid = o.string("characteristic_uuid"), rawHex = o.string("raw_hex"))
            } catch (_: Exception) { rejected++; null }
        }
        return ParsedHealthImport(events, rejected, partial)
    }
    fun archive(bytes: ByteArray): ParsedHealthImport {
        val (lines, partial) = lines(bytes)
        require(lines.isNotEmpty()) {"Empty Health archive"}
        val version=json.parseToJsonElement(lines.first()).jsonObject["format"]?.jsonPrimitive?.content
        require(version in listOf("pocket-health-v1","pocket-health-v2")) {"Unsupported Health archive"}
        var rejected=0
        val events=mutableListOf<HealthEvent>();val runs=mutableListOf<HealthRun>();val attempts=mutableListOf<HealthAttempt>()
        for(line in lines.drop(1)) {
            try {
                require(line.length<=16384)
                if(version=="pocket-health-v1")events.add(json.decodeFromString(line))
                else {
                    val envelope=json.parseToJsonElement(line).jsonObject
                    val data=envelope.getValue("data")
                    when(envelope.getValue("type").jsonPrimitive.content) {
                        "event" -> events.add(json.decodeFromJsonElement(data))
                        "run" -> runs.add(json.decodeFromJsonElement(data))
                        "attempt" -> attempts.add(json.decodeFromJsonElement(data))
                        else -> error("Unknown record type")
                    }
                }
            } catch(_:Exception){rejected++}
        }
        return ParsedHealthImport(events,rejected,partial,runs,attempts)
    }
}

object HealthExports {
    const val CSV_V2_HEADER="record_type,event_id,received_at_utc,display_timezone,measurement_at_utc,bpm,source,kind,quality,detail,attempt_id,run_id,generation,slot_index,due_at_utc,request_at_utc,completed_at_utc,outcome,reason,origin,protocol_session,boot_id,due_elapsed_ms,request_elapsed_ms,interval_minutes,run_state\n"
    fun csvV2(zone:String,event:HealthEvent?=null,attempt:HealthAttempt?=null,run:HealthRun?=null):String {
        fun utc(value:Long?)=value?.let(Instant::ofEpochMilli)
        return listOf<Any?>(if(event!=null)"event" else if(attempt!=null)"attempt" else "run",
            event?.id,utc(event?.receivedAt),zone,utc(event?.measurementAt),event?.bpm,event?.source?.name,event?.kind,event?.quality,event?.detail,
            attempt?.id,attempt?.runId ?: run?.id,attempt?.generation ?: run?.generation,attempt?.slotIndex,utc(attempt?.dueAt),utc(attempt?.startedAt),utc(attempt?.completedAt),
            attempt?.outcome?.name,attempt?.reason ?: run?.reason,attempt?.origin,attempt?.protocolSession,attempt?.bootId ?: run?.bootId,attempt?.dueElapsed,attempt?.startedElapsed,run?.intervalMinutes,run?.state?.name)
            .joinToString(",") {"\""+(it?.toString() ?: "").replace("\"","\"\"")+"\""}+"\n"
    }

    fun csv(event: HealthEvent, zone: String): String {
        fun cell(value: Any?) = "\"" + (value?.toString() ?: "").replace("\"", "\"\"") + "\""
        return listOf(event.id, Instant.ofEpochMilli(event.receivedAt), zone,
            event.measurementAt?.let(Instant::ofEpochMilli), event.bpm, event.source.name, event.kind, event.quality, event.detail)
            .joinToString(",") { cell(it) } + "\n"
    }
}
