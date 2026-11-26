package com.pocketbotwin.adapter.ring

/** Caller must establish device/connection attribution before supplying a captured notification. */
data class RingCaptureProvenance(
    val captureSha256: String,
    val frame: Long,
    val captureTimeEpoch: String,
    val ringAddress: String,
) {
    init {
        require(captureSha256.matches(Regex("[0-9a-fA-F]{64}")))
        require(frame > 0)
        require(captureTimeEpoch.matches(Regex("[0-9]+(?:\\.[0-9]+)?")))
        require(ringAddress.matches(Regex("(?:[0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}")))
    }
}

/** Imported evidence, not a live reading. Capture time is uncorrected and is not sensor time. */
data class ImportedRingHeartRate(
    val beatsPerMinute: Int,
    val sequence: Int,
    val sessionId: Long?,
    val rawFlag: Int?,
    val provenance: RingCaptureProvenance,
    val rawPacketHex: String,
) {
    val decoderVersion: String = RingCaptureDecoder.VERSION
    val measurementTimeEpochMillis: Long? = null
    val quality: String = "signal_quality_unverified"
    val appResultStatus: String = if (rawFlag == 1) "accepted_if_current_session_matches" else if (rawFlag != null) "error_flag" else "flag_missing"
    val appSessionMatch: Boolean? = null
    val clockStatus: String = "uncorrected_capture_clock"
    val acquisitionMode: String = "imported_on_demand_result"
}

sealed interface RingCaptureResult {
    data class Measurement(val reading: ImportedRingHeartRate) : RingCaptureResult
    data object NotHeartRateResult : RingCaptureResult
    data class Rejected(val reason: String) : RingCaptureResult
}

/** Protocol fields without any acquisition/source claim. */
data class ParsedRingHeartRate(val beatsPerMinute: Int, val sequence: Int, val sessionId: Long?, val rawFlag: Int?)
sealed interface RingPacketResult {
    data class Measurement(val reading: ParsedRingHeartRate) : RingPacketResult
    data class Acknowledgment(val session:Long?,val accepted:Boolean,val protocolVersion:Int?) : RingPacketResult
    data object NotHeartRateResult : RingPacketResult
    data class Rejected(val reason: String) : RingPacketResult
}

/** Narrow incoming schema verified against Samsung ring plugin; see this module's README. */
object RingCaptureDecoder {
    const val VERSION = "ring-capture-kotlin-v1"
    private val widths = mapOf(0x80 to 1, 0x81 to 1, 0x83 to 1, 0x87 to 2,
        0x9a to 1, 0x9b to 1, 0x9c to 1, 0x9d to 1, 0x9e to 1,
        0xa0 to 8, 0xa1 to 4, 0xa6 to 1, 0xa7 to 1)

    fun decodeIncoming(valueHex: String, provenance: RingCaptureProvenance): RingCaptureResult =
        when (val result = decodePacket(valueHex)) {
            is RingPacketResult.Measurement -> result.reading.let { RingCaptureResult.Measurement(
                ImportedRingHeartRate(it.beatsPerMinute, it.sequence, it.sessionId, it.rawFlag, provenance, valueHex.lowercase())) }
            is RingPacketResult.Rejected -> RingCaptureResult.Rejected(result.reason)
            is RingPacketResult.Acknowledgment -> RingCaptureResult.NotHeartRateResult
            RingPacketResult.NotHeartRateResult -> RingCaptureResult.NotHeartRateResult
        }

    fun decodePacket(valueHex: String): RingPacketResult {
        if (valueHex.length > 1024 || valueHex.length % 2 != 0 ||
            !valueHex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
            return RingPacketResult.Rejected("invalid or oversized packet hex")
        val bytes = valueHex.chunked(2).map { it.toInt(16) }
        if (bytes.size < 2 || bytes[0] != 0x0a || bytes[1] != 0x0a)
            return RingPacketResult.NotHeartRateResult
        if (bytes.size < 3) return RingPacketResult.Rejected("truncated message header")
        if (bytes[2] and 0x3f != 4) return RingPacketResult.NotHeartRateResult
        return try {
            val cursor = Cursor(bytes, 3)
            require(cursor.take() == 0xe0) { "unsupported sequence layout" }
            val sequence = cursor.littleEndian(2).toInt()
            require(sequence > 0) { "invalid sequence" }
            require(cursor.take() == 0x19) { "missing incoming header" }
            val header = mutableMapOf<Int, Long>()
            repeat(3) {
                val tag = cursor.take()
                require(tag in setOf(0x85, 2, 3) && tag !in header) { "unknown or repeated header field" }
                header[tag] = cursor.littleEndian(if (tag == 0x85) 1 else 2)
            }
            require(cursor.take() == 0x1a) { "missing body" }
            val length = cursor.take()
            require(cursor.position + length == bytes.size) { "body length mismatch or trailing data" }
            val body = mutableMapOf<Int, Long>()
            while (cursor.position < bytes.size) {
                val tag = cursor.take()
                val width = widths[tag] ?: throw IllegalArgumentException("unknown body field")
                require(tag !in body) { "repeated body field" }
                body[tag] = cursor.littleEndian(width)
            }
            if(header[0x85]==6L && (body[0x9b]==null || body[0x9b]==0L) && body[0x80]==7L && body[0x9a] in listOf(0L,1L))
                RingPacketResult.Acknowledgment(body[0xa0],body[0x9a]==1L,body[0x87]?.toInt())
            else if (header[0x85] != 6L || body[0x9b] != 0L || body[0x80] != 9L)
                RingPacketResult.NotHeartRateResult
            else {
                val rate = requireNotNull(body[0x9d]) { "result has no value" }.toInt()
                val flag = body[0x9e]?.toInt()?.let { if (it > 127) it - 256 else it }
                RingPacketResult.Measurement(ParsedRingHeartRate(rate, sequence, body[0xa0], flag))
            }
        } catch (failure: IllegalArgumentException) {
            RingPacketResult.Rejected(failure.message ?: "invalid packet")
        }
    }

    private class Cursor(private val bytes: List<Int>, var position: Int) {
        fun take(): Int {
            require(position < bytes.size) { "truncated field" }
            return bytes[position++]
        }
        fun littleEndian(width: Int): Long {
            var value = 0L
            repeat(width) { index ->
                val next = take()
                require(width != 8 || index != 7 || next < 128) { "session exceeds signed Long range" }
                value = value or (next.toLong() shl (8 * index))
            }
            return value
        }
    }
}
