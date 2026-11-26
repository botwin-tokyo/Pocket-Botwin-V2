package com.pocketbotwin.app

import android.content.Context
import android.os.Build
import com.samsung.skintemperature.sleepskintemperaturedataprocessing.PersonalRange
import com.samsung.skintemperature.sleepskintemperaturedataprocessing.SessionStats
import com.samsung.skintemperature.sleepskintemperaturedataprocessing.STPRLibManager

/** Private native implementation, not an independently reproduced or clinically validated algorithm. */
internal object NativeTemperatureProcessor {
    const val ALGORITHM = "samsung-stpr-private-b646fd5b-wrapper-1"
    data class Result(val samples: List<Float?>, val session: SessionStats, val personalRange: PersonalRange)

    /** Ordered object-temperature samples for one session, prior sessions from the SAME device only.
     * No ambient channel, resampling, baseline invention or silent gap removal is performed here.
     * Native minimum/maximum counts and missing sentinel are queried from the pinned binary.
     */
    @Synchronized
    fun process(context: Context, objectSamples: FloatArray, previous: List<SessionStats> = emptyList()): Result {
        require(objectSamples.isNotEmpty() && objectSamples.size <= 1500 && objectSamples.all { it.isFinite() })
        require(previous.size <= 366 && previous.all { it.n >= 0 && listOf(it.t_m1,it.t_m2,it.t_stats_min,it.t_stats_max).all { value -> value.isFinite() } })
        // The recovered watch branch performs an additional detrend. This phone-only wrapper must
        // not silently substitute its plain-input path on those watch models.
        require(listOf("SM-L320","SM-L325","SM-L330","SM-L335","SM-L500","SM-L505").none { Build.MODEL.contains(it) })
        NativeTemperaturePack.load(context)
        val minimum=STPRLibManager.ST_TMPR_ARRAY_MIN_SIZE()
        val maximum=STPRLibManager.ST_TMPR_ARRAY_MAX_SIZE()
        require(minimum in 0..1500 && maximum in minimum..1500 && objectSamples.size in minimum..maximum) { "Unsupported temperature sample count ${objectSamples.size}; native bounds $minimum..$maximum" }
        val output=FloatArray(1500)
        val session=SessionStats()
        val range=PersonalRange()
        STPRLibManager.stpr_proc(objectSamples.copyOf(),objectSamples.size,previous.toTypedArray(),previous.size,range,session,output)
        val missing=STPRLibManager.ST_MIN_MAX_NA_VAL()
        val samples=output.take(objectSamples.size).map { it.takeIf { value -> value.isFinite() && value != missing && value != 0f } }
        return Result(samples,session,range)
    }
}

