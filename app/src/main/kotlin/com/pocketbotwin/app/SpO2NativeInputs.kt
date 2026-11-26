package com.pocketbotwin.app

/** Packed ring channels are NOT oxygen percentages. */
internal data class SpO2ChannelSample(val timeMillis: Long, val firstByte: Int, val lastByte: Int)
internal data class SpO2NativeInput(val times: LongArray, val values: IntArray, val samples: Int)

internal object SpO2NativeInputs {
    const val MAX_SAMPLES = 48 * 60 * 60

    fun pack(samples: List<SpO2ChannelSample>): SpO2NativeInput {
        require(samples.size in 1..MAX_SAMPLES) { "SpO2 channel count outside bounds" }
        // Real ring records contain overlapping channel blocks. Preserve Samsung's input order;
        // sorting or deduplicating here changes the native algorithm's input sequence.
        require(samples.maxOf { it.timeMillis } - samples.minOf { it.timeMillis } <= 48L * 3600000)
        val times = LongArray(samples.size * 4)
        val values = IntArray(samples.size * 4)
        samples.forEachIndexed { index, sample ->
            require(sample.timeMillis > 0 && sample.firstByte in 0..255 && sample.lastByte in 0..255)
            // Match Java floatToIntBits(intBitsToFloat(...)), including canonicalization of NaN.
            val bits = java.lang.Float.floatToIntBits(Float.fromBits((sample.firstByte shl 24) or sample.lastByte))
            repeat(4) { channel ->
                times[index * 4 + channel] = sample.timeMillis
                values[index * 4 + channel] = (bits ushr (24 - channel * 8)) and 255
            }
        }
        return SpO2NativeInput(times, values, samples.size)
    }
}
