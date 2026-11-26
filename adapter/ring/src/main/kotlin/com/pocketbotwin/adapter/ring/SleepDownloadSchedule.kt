package com.pocketbotwin.adapter.ring

import java.time.LocalTime
import java.time.ZonedDateTime

/** A download preference only: never trims acquired history or labels a person asleep. */
data class SleepWindow(val bedtime: LocalTime = LocalTime.of(21, 0), val wake: LocalTime = LocalTime.of(4, 0)) {
    init { require(bedtime != wake) { "Bedtime and wake time must differ" } }
}

object SleepDownloadSchedule {
    const val MAX_ATTEMPTS = 1440
    const val RETRY_MILLIS = 15 * 60 * 1000L
    /** Poll during sleep too: finalized sessions can arrive before the preferred wake time. */
    fun opportunity(now: ZonedDateTime, window: SleepWindow): ZonedDateTime? =
        now.toLocalDate().atTime(window.wake).atZone(now.zone)

    fun mayAttempt(now: ZonedDateTime, window: SleepWindow, lastSuccess: Long?, attemptDay: String?, attempts: Int, lastAttempt: Long, awakeCue: Boolean = false): Boolean {
        val epoch = now.toInstant().toEpochMilli()
        val interval = if (awakeCue) 60_000L else RETRY_MILLIS
        if (lastSuccess != null && epoch - lastSuccess in 0 until interval) return false
        if (epoch - lastAttempt in 0 until interval) return false
        return attemptDay != now.toLocalDate().toString() || attempts < MAX_ATTEMPTS
    }
}
