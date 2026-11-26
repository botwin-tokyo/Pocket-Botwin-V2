package com.pocketbotwin.adapter.ring

/** A reported state, not necessarily a transition. Unknown raw states remain unknown. */
data class ImportedRingWearState(
    val rawState: Int,
    val provenance: RingCaptureProvenance,
    val rawPacketHex: String,
) {
    val isWorn: Boolean? = when (rawState) { 0 -> false; 1 -> true; else -> null }
    val measurementTimeEpochMillis: Long? = null
    val clockStatus: String = "uncorrected_capture_clock"
    val decoderVersion: String = RingWearCaptureDecoder.VERSION
    val acquisitionMode: String = "imported_wear_state_report"
}

sealed interface RingWearCaptureResult {
    data class Report(val state: ImportedRingWearState) : RingWearCaptureResult
    data object NotWearState : RingWearCaptureResult
    data class Rejected(val reason: String) : RingWearCaptureResult
}

sealed interface RingWearPacketResult {
    data class Report(val rawState: Int) : RingWearPacketResult {
        val isWorn: Boolean? get() = when(rawState) { 0 -> false; 1 -> true; else -> null }
    }
    data object NotWearState : RingWearPacketResult
    data class Rejected(val reason: String) : RingWearPacketResult
}

/** Offline incoming settings subset only. Caller establishes device and direction attribution. */
object RingWearCaptureDecoder {
    const val VERSION = "wear-capture-kotlin-v1"

    fun decodeIncoming(valueHex: String, provenance: RingCaptureProvenance): RingWearCaptureResult =
        when (val result = decodePacket(valueHex)) {
            is RingWearPacketResult.Report -> RingWearCaptureResult.Report(ImportedRingWearState(result.rawState, provenance, valueHex.lowercase()))
            is RingWearPacketResult.Rejected -> RingWearCaptureResult.Rejected(result.reason)
            RingWearPacketResult.NotWearState -> RingWearCaptureResult.NotWearState
        }

    fun decodePacket(valueHex: String): RingWearPacketResult {
        if (valueHex.length > 1024 || valueHex.length % 2 != 0 ||
            !valueHex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
            return RingWearPacketResult.Rejected("invalid or oversized packet hex")
        val bytes = valueHex.chunked(2).map { it.toInt(16) }
        if (bytes.size < 3 || bytes.take(3) != listOf(0x0b, 0x0b, 0x34))
            return RingWearPacketResult.NotWearState
        if (bytes.size != 5 || bytes[3] != 0x37)
            return RingWearPacketResult.Rejected("unsupported wear-status shape")
        return RingWearPacketResult.Report(bytes[4])
    }
}
