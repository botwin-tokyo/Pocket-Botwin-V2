package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneOffset

@Serializable enum class SleepSource { SAMSUNG_EXPORT, DIRECT_RING, SYNTHETIC }
@Serializable enum class SleepStage { AWAKE, LIGHT, DEEP, REM, UNKNOWN }
@Serializable data class SleepStageInterval(val start: Long, val end: Long, val stage: SleepStage)

/** Original source record. Imported archives retain source; acquisition is stored separately. */
@Serializable data class SleepRecord(
    val source: SleepSource,
    val sourceId: String,
    val device: String,
    val start: Long,
    val end: Long,
    val offsetSeconds: Int,
    val sleepMillis: Long? = null,
    val stages: List<SleepStageInterval> = emptyList(),
    val stageAlgorithm: String? = null,
    val firmware: String? = null,
    val complete: Boolean = false,
    val decoderVersion: String = "sleep-archive-v1",
    val rawHex: String? = null,
) {
    fun validate() {
        require(sourceId.isNotBlank() && sourceId.length <= 200)
        require(device.isNotBlank() && device.length <= 200)
        require(start > 0 && end > start && end - start <= 48L * 3600000)
        require(offsetSeconds in -64800..64800)
        require(sleepMillis == null || sleepMillis in 0..(end - start))
        require(stages.size <= 5760 && decoderVersion.length in 1..100)
        require(firmware == null || firmware.length <= 100)
        require(stageAlgorithm == null || stageAlgorithm.length in 1..200)
        require(stages.isEmpty() || stageAlgorithm != null) { "Stage source/version required" }
        var previous = start
        stages.forEach { require(it.start >= previous && it.end > it.start && it.end <= end); previous = it.end }
        require(rawHex == null || (rawHex.length <= 2 * 1024 * 1024 && rawHex.length % 2 == 0 && rawHex.all { it in "0123456789abcdef" }))
    }
    val wakeDate: String get() = Instant.ofEpochMilli(end).atOffset(ZoneOffset.ofTotalSeconds(offsetSeconds)).toLocalDate().toString()
    val spanMillis: Long get() = end - start
    val stagedMillis: Long get() = stages.filter { it.stage != SleepStage.UNKNOWN }.sumOf { it.end - it.start }
}

data class SavedSleep(val id: String, val record: SleepRecord, val receivedAt: Long, val acquisition: String)
data class SleepImportReport(val added: Int, val duplicate: Int, val deleted: Int)
data class SleepPreview(val count: Int, val oldest: String?, val latest: String?, val sources: Set<SleepSource>)
