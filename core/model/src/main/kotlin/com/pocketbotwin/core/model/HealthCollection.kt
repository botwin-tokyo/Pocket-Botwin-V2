package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

@Serializable enum class HealthRunState { ACTIVE, PAUSED, STOPPED, INTERRUPTED }
@Serializable enum class HealthAttemptOutcome {
    PENDING, REQUESTING, SUCCESS, UNAVAILABLE, OFF_BODY, BUSY, TIMEOUT, REJECTED, INTERRUPTED, MISSED, CANCELLED, DELETED
}
@Serializable data class HealthRun(
    val id:String, val startedAt:Long, val intervalMinutes:Int=15,
    val generation:Long=0, val anchorAt:Long, val anchorElapsed:Long, val bootId:String,
    val nextIndex:Long=0, val state:HealthRunState=HealthRunState.ACTIVE,
    val updatedAt:Long=startedAt, val reason:String="",
) {
    init {require(id.isNotBlank() && id.length<=100 && intervalMinutes in listOf(15,30,60));require(startedAt>0 && anchorAt>0 && anchorElapsed>=0 && generation>=0 && nextIndex>=0);require(reason.length<=1000)}
}
@Serializable data class HealthAttempt(
    val id:String, val runId:String?=null, val generation:Long=0, val slotIndex:Long?=null,
    val dueAt:Long, val dueElapsed:Long, val bootId:String,
    val origin:String="automatic", val outcome:HealthAttemptOutcome=HealthAttemptOutcome.PENDING,
    val startedAt:Long?=null, val startedElapsed:Long?=null, val completedAt:Long?=null,
    val protocolSession:Long?=null, val readingId:String?=null, val reason:String="",
) {
    init {
        require(id.isNotBlank() && id.length<=200 && (runId==null || runId.length<=100))
        require(generation>=0 && (slotIndex==null || slotIndex>=0) && dueAt>0 && dueElapsed>=0)
        require(origin in listOf("automatic","manual") && reason.length<=1000)
        require((slotIndex==null)==(runId==null))
    }
    val terminal:Boolean get()=outcome!=HealthAttemptOutcome.PENDING && outcome!=HealthAttemptOutcome.REQUESTING
}

sealed interface RingMeasurementOutcome {
    data class Result(val event:HealthEvent):RingMeasurementOutcome
    data class Failure(val outcome:HealthAttemptOutcome,val reason:String):RingMeasurementOutcome
}
