package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

@Serializable enum class WorkoutState { ACTIVE, PAUSED, COMPLETED, INTERRUPTED, DISCARDED }
@Serializable data class Workout(
    val id: String, val activity: String = "assault_bike", val startedAt: Long,
    val startedElapsed: Long, val bootId: String, val state: WorkoutState = WorkoutState.ACTIVE,
    val endedAt: Long? = null, val durationMillis: Long? = null, val notes: String = "",
    val source: String = "manual", val version: String = "workout-v1",
    val clockChanged: Boolean = false,
    val details: WorkoutDetails? = null,
) {
    val running: Boolean get() = state == WorkoutState.ACTIVE || state == WorkoutState.PAUSED
    fun elapsed(nowElapsed: Long, currentBoot: String): Long? = durationMillis ?: if (details!=null && running && bootId==currentBoot) details.activeMillis(nowElapsed) else if (
        state == WorkoutState.ACTIVE && bootId == currentBoot && nowElapsed >= startedElapsed
    ) nowElapsed - startedElapsed else null
}

enum class MetricAcquisition { LIVE, HISTORY_ONLY, UNVERIFIED, UNSUPPORTED }
data class HealthCapability(val metric: String, val acquisition: MetricAcquisition)
val ringHealthCapabilities = listOf(
    HealthCapability("Heart rate", MetricAcquisition.LIVE),
    HealthCapability("Blood oxygen", MetricAcquisition.HISTORY_ONLY),
    HealthCapability("Skin temperature", MetricAcquisition.HISTORY_ONLY),
    HealthCapability("HRV", MetricAcquisition.HISTORY_ONLY),
    HealthCapability("Respiration", MetricAcquisition.HISTORY_ONLY),
    HealthCapability("Stress", MetricAcquisition.HISTORY_ONLY),
    HealthCapability("Blood pressure", MetricAcquisition.UNSUPPORTED),
)
