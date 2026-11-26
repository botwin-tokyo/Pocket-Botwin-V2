package com.pocketbotwin.app

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class SpO2HistoryBody(
    val start: Long, val end: Long, val offsetRaw: Int?, val updated: Long?,
    val uuidHex: String?, val tag: Int?, val summaryByte: Int?, val heartRateByte: Int?,
    val channels: List<SpO2ChannelSample>,
) {
    companion object {
        const val DECODER_VERSION = "ring-spo2-channel-v1"

        /** One E2 record body, after the consolidated record length has been removed. */
        fun decode(bytes: ByteArray): SpO2HistoryBody {
            require(bytes.size in 1..1_000_000) { "SpO2 body size outside bounds" }
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun take(count: Int) { require(count >= 0 && b.remaining() >= count) { "Truncated SpO2 field" } }
            fun uint(): Long { take(4); return b.int.toLong() and 0xffffffffL }
            fun time(): Long {
                val seconds = uint()
                require(seconds != 0L && seconds != 0xffffffffL) { "Missing SpO2 timestamp" }
                return seconds * 1000 + 631152000000L
            }
            fun byte(): Int { take(1); return b.get().toInt() and 255 }
            var start: Long? = null
            var end: Long? = null
            var offset: Int? = null
            var updated: Long? = null
            var uuid: String? = null
            var tag: Int? = null
            var summary: Int? = null
            var hr: Int? = null
            val channels = ArrayList<SpO2ChannelSample>()
            val seen = mutableSetOf<Int>()
            while (b.hasRemaining()) {
                val field = byte()
                require(seen.add(field)) { "Duplicate SpO2 field $field" }
                when (field) {
                    1 -> start = time()
                    2 -> end = time()
                    3 -> { take(4); offset = b.int }
                    5 -> updated = time()
                    0x25 -> { take(2); tag = b.short.toInt() and 65535 }
                    0x75 -> {
                        take(16)
                        uuid = ByteArray(16).also { b.get(it) }.joinToString("") { "%02x".format(it) }
                    }
                    0xa9 -> summary = byte()
                    0xae -> hr = byte()
                    0xad -> {
                        val length = uint()
                        require(length <= b.remaining() && length <= 1_000_000) { "Truncated SpO2 channels" }
                        val limit = b.position() + length.toInt()
                        while (b.position() < limit) {
                            require(limit - b.position() >= 6) { "Truncated SpO2 channel block" }
                            val blockEnd = time()
                            val count = b.short.toInt() and 65535
                            require(count > 0 && count * 2 <= limit - b.position()) { "Invalid SpO2 channel sample count" }
                            require(channels.size + count <= SpO2NativeInputs.MAX_SAMPLES)
                            repeat(count) { index ->
                                val stamp = blockEnd - (count - index - 1) * 1000L
                                channels.add(SpO2ChannelSample(stamp, byte(), byte()))
                            }
                        }
                        require(b.position() == limit)
                    }
                    else -> throw IllegalArgumentException("Unsupported SpO2 field $field")
                }
            }
            val first = requireNotNull(start) { "SpO2 start missing" }
            val last = requireNotNull(end) { "SpO2 end missing" }
            require(last >= first && last - first <= 48L * 3600000)
            // Retained ring fixtures contain overlapping blocks and samples beyond the summary end.
            // Keep exact channel timestamps; do not trim them to summary metadata or reorder them.
            require(channels.all { it.timeMillis > 0 })
            if (channels.isNotEmpty()) require(channels.maxOf { it.timeMillis } - channels.minOf { it.timeMillis } <= 48L * 3600000)
            return SpO2HistoryBody(first, last, offset, updated, uuid, tag, summary, hr, channels)
        }
    }
}
