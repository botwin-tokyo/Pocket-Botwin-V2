package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class HeartRateSource { SAMSUNG_NOTIFICATION, STANDARD_BLE, IMPORTED_OBSERVER, INDEPENDENT_RING }

@Serializable
data class HealthEvent(
    val id: String,
    val sessionId: String,
    val ordinal: Long,
    val receivedAt: Long,
    val elapsedNanos: Long,
    val source: HeartRateSource,
    val kind: String,
    val detail: String,
    val deviceAlias: String = "Galaxy Ring",
    val deviceId: String? = null,
    val bootId: String = "unknown",
    val bpm: Int? = null,
    val measurementAt: Long? = null,
    val sequence: Int? = null,
    val protocolSession: Long? = null,
    val rawFlag: Int? = null,
    val quality: String = "unverified",
    val decoderVersion: String = "health-v1",
    val serviceUuid: String? = null,
    val characteristicUuid: String? = null,
    val rawHex: String? = null,
) {
    init {
        require(id.isNotBlank() && id.length <= 200 && sessionId.isNotBlank() && sessionId.length <= 100)
        require(ordinal >= 0 && receivedAt > 0 && elapsedNanos >= 0)
        require(bpm == null || bpm in 1..65535)
        require(detail.length <= 1000 && deviceAlias.length <= 100 && (deviceId == null || deviceId.length <= 100))
        require(rawHex == null || (rawHex.length <= 1024 && rawHex.length % 2 == 0 && rawHex.all { it in "0123456789abcdefABCDEF" }))
    }
}

data class HealthDaySummary(val count: Long = 0, val minimum: Int? = null, val maximum: Int? = null, val mean: Double? = null)
data class HealthDay(val samples: List<HealthEvent> = emptyList(), val summary: HealthDaySummary = HealthDaySummary(), val gaps: List<HealthEvent> = emptyList())
data class HealthImportResult(val added: Int, val ignored: Int, val rejected: Int, val partialTail: Boolean)
