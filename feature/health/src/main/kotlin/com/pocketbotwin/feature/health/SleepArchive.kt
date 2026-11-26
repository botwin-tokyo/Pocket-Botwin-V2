package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest

@Serializable data class SleepEnvelope(val format: String = "pocketbotwin-sleep", val version: Int = 1, val record: SleepRecord)

object SleepArchive {
    val json = Json { encodeDefaults = true }
    fun line(record: SleepRecord): String = json.encodeToString(SleepEnvelope(record = record)) + "\n"
    fun parse(bytes: ByteArray): List<SleepRecord> {
        require(bytes.size <= 20 * 1024 * 1024) { "Sleep archive exceeds 20 MiB" }
        val text = bytes.toString(Charsets.UTF_8)
        require(!text.contains('\uFFFD')) { "Invalid UTF-8" }
        val result = mutableListOf<SleepRecord>()
        text.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            require(result.size < 10000 && line.length <= 3 * 1024 * 1024) { "Archive limit exceeded" }
            val envelope = json.decodeFromString<SleepEnvelope>(line)
            require(envelope.format == "pocketbotwin-sleep" && envelope.version == 1) { "Unsupported sleep archive version" }
            envelope.record.validate()
            result += envelope.record
        }
        require(result.isNotEmpty()) { "No sleep records found" }
        return result
    }
    fun preview(records: List<SleepRecord>) = SleepPreview(records.size, records.minOfOrNull { it.wakeDate }, records.maxOfOrNull { it.wakeDate }, records.map { it.source }.toSet())
    fun digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    // Device/source-scoped deletion receipts suppress every revision of a deleted record.
    fun identity(record: SleepRecord) = digest(json.encodeToString(listOf(record.source.name, record.device, record.sourceId)))
    fun id(record: SleepRecord) = digest(line(record))
    fun csv(value: String) = "\"" + (if (value.firstOrNull() in listOf('=', '+', '-', '@')) "'" else "") + value.replace("\"", "\"\"") + "\""
}
