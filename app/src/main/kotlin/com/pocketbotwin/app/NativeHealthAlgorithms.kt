package com.pocketbotwin.app

import android.content.Context
import com.samsung.spo2postprocessor.SpO2PostProcessor

/** Native output with explicit provenance; publication still requires the replay qualification gate. */
internal data class NativeSpO2ResearchResult(
    val algorithm: String,
    val librarySha256: String,
    val seconds: List<Pair<Long, Int>>,
    val minutes: List<NativeSpO2Minute>,
    val coverageReported: Float,
    val secondsBelow90Reported: Int,
)
internal data class NativeSpO2Minute(val endMillis: Long, val min: Int, val max: Int, val mean: Int)
internal data class ProcessedSpO2History(
    val body: SpO2HistoryBody,
    val native: NativeSpO2ResearchResult,
    val meanPercent: Int?,
    val minPercent: Int?,
    val maxPercent: Int?,
    val validSecondCount: Int,
    val coveragePercent: Int,
    val minutes: List<NativeSpO2Minute>,
)

/** Exact JNI boundary for private reference replay, not a recovered independent algorithm.
 * Global native state requires serialization of init/process/coverage/deinit as one operation.
 * The archive pipeline labels outputs experimental after retained ARM64 replay qualification.
 */
internal object NativeHealthAlgorithms {
    /** Experimental private Samsung-native processing. Does not claim independently recovered math. */
    fun processSpO2(context: Context, bytes: ByteArray): ProcessedSpO2History {
        val body = SpO2HistoryBody.decode(bytes)
        require(body.tag != 31000) { "On-demand SpO2 is a separate unqualified path" }
        val result = replaySpO2(context, body.channels)
        return summarizeSpO2(body, result)
    }

    internal fun summarizeSpO2(body: SpO2HistoryBody, result: NativeSpO2ResearchResult): ProcessedSpO2History {
        require(result.coverageReported in 0f..100f) { "SpO2 coverage outside percent bounds" }
        require(result.secondsBelow90Reported >= 0 && result.secondsBelow90Reported <= body.channels.size)
        require(result.seconds.size <= body.channels.size)
        val inputStart = body.channels.minOf { it.timeMillis }
        val inputEnd = body.channels.maxOf { it.timeMillis }
        require(result.seconds.all { (time, value) -> time in inputStart..inputEnd && value in 0..100 })
        val positive = result.seconds.map { it.second }.filter { it > 0 }
        val minutes = result.minutes.filter { it.max > 0 }
        require(minutes.all { it.min in 0..it.max && it.max <= 100 && it.mean in it.min..it.max })
        // These are Samsung's Java downstream rules. No valid sample means absent, never 0%.
        return ProcessedSpO2History(
            body, result, positive.takeIf { it.isNotEmpty() }?.let { it.sum() / it.size },
            positive.minOrNull(), positive.maxOrNull(), positive.size,
            result.coverageReported.toInt(), minutes,
        )
    }

    @Synchronized
    fun replaySpO2(context: Context, samples: List<SpO2ChannelSample>): NativeSpO2ResearchResult {
        val input = SpO2NativeInputs.pack(samples)
        NativeHealthPack.loadSpO2(context)
        val native = SpO2PostProcessor()
        val secondTimes = LongArray(input.samples)
        val secondValues = IntArray(input.samples)
        val secondCount = IntArray(1)
        val minuteCapacity = input.samples / 60 + 1
        val minuteTimes = LongArray(minuteCapacity)
        val minuteMin = IntArray(minuteCapacity)
        val minuteMax = IntArray(minuteCapacity)
        val minuteMean = IntArray(minuteCapacity)
        val minuteCount = IntArray(1)
        val secondsBelow90 = IntArray(1)
        native.nativeSpO2PostAlgoInit()
        try {
            val versionChars = CharArray(10)
            native.nativeGetPostSpO2Version(versionChars)
            native.nativeSpO2PostAlgoRunProc(
                input.values.size, 4, input.times, input.values,
                secondTimes, secondValues, secondCount,
                minuteTimes, minuteMax, minuteMin, minuteMean, minuteCount, secondsBelow90,
            )
            require(secondCount[0] in 0..input.samples && minuteCount[0] in 0..minuteCapacity) {
                "Native SpO2 output count outside allocated bounds"
            }
            val coverage = native.nativeGetSecCoverage()
            require(coverage.isFinite()) { "Native SpO2 coverage is not finite" }
            // Keep zero/sentinel outputs intact for qualification rather than invent validity rules.
            return NativeSpO2ResearchResult(
                algorithm = "Samsung native SpO2 ${String(versionChars).trim { it <= ' ' }} (experimental)",
                librarySha256 = NativeHealthPack.SPO2_LIBRARY_SHA256,
                seconds = (0 until secondCount[0]).map { secondTimes[it] to secondValues[it] },
                minutes = (0 until minuteCount[0]).map {
                    NativeSpO2Minute(minuteTimes[it], minuteMin[it], minuteMax[it], minuteMean[it])
                },
                coverageReported = coverage,
                secondsBelow90Reported = secondsBelow90[0],
            )
        } finally {
            native.nativeSpO2PostAlgoDeinit()
        }
    }
}
