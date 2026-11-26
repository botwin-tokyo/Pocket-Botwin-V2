package com.pocketbotwin.core.model

import java.math.BigDecimal
import java.math.RoundingMode

/** Presentation compatibility only; never changes the captured kg or native calculator output. */
object FitIndexPresentation {
    const val VERSION = "fitindex-presentation-v1"
    data class MetabolicAge(val value: Int, val nativeValue: Int, val algorithm: String, val qualification: String)

    // No default: the original profile flag must be supplied deliberately.
    fun metabolicAge(nativeAge: Int, newBodyAgeLogic: Boolean): MetabolicAge {
        require(nativeAge >= 0)
        val displayed = if (newBodyAgeLogic && nativeAge >= 2) nativeAge - 2 else nativeAge
        return MetabolicAge(displayed, nativeAge,
            "$VERSION-${if (newBodyAgeLogic) "new-body-age" else "native-body-age"}",
            if (newBodyAgeLogic) "FitIndex profile compatibility adjustment: subtract two years from the native estimate; not a measured age."
            else "Native algorithm estimate, not a measured age. FitIndex may separately subtract two years using its profile display flag; that flag has not been imported.")
    }

    /** FitIndex's default pounds formatter. Optional 0.1 lb mode is not implied here. */
    fun poundsAtPointTwo(kg: Double): Double {
        require(kg.isFinite() && kg >= 0.0)
        if (kg == 0.0) return 0.0
        // Decimal arithmetic matches the shipped JS helper's decimal-safe operations.
        return BigDecimal.valueOf(kg).multiply(BigDecimal("11.023"))
            .add(BigDecimal("0.5")).setScale(0,RoundingMode.FLOOR)
            .multiply(BigDecimal("0.2")).toDouble().coerceAtLeast(0.1)
    }
}
