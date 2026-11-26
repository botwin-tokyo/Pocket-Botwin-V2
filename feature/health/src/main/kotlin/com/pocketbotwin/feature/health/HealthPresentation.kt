package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.*

/** Display revisions together without deleting or conflating independent sources. */
data class SleepSessionView(val selected: SavedSleep, val revisions: List<SavedSleep>)

fun sleepSessions(records: List<SavedSleep>): List<SleepSessionView> = records
    .groupBy { listOf(it.record.source.name, it.record.device, it.record.sourceId) }
    .values.map { revisions ->
        val ranked = revisions.sortedWith(compareByDescending<SavedSleep> { it.record.stages.isNotEmpty() }
            .thenByDescending { it.receivedAt }.thenBy { it.id })
        SleepSessionView(ranked.first(), ranked)
    }.sortedByDescending { it.selected.record.end }

data class SleepNightView(val wakeDate: String, val sessions: List<SleepSessionView>) {
    val start get() = sessions.minOf { it.selected.record.start }
    val end get() = sessions.maxOf { it.selected.record.end }
    val overlapping: Boolean get() = sessions.sortedBy { it.selected.record.start }
        .zipWithNext().any { (a, b) -> a.selected.record.end > b.selected.record.start }
    // Ambiguous source overlaps must never inflate the night's total.
    val asleepMillis: Long? get() = if (overlapping || sessions.any { it.selected.record.sleepMillis == null }) null
        else sessions.sumOf { requireNotNull(it.selected.record.sleepMillis) }
    val knownStageMillis get() = if (overlapping) null else sessions.sumOf { it.selected.record.stagedMillis }
}

fun sleepNights(records: List<SavedSleep>): List<SleepNightView> = sleepSessions(records)
    .groupBy { it.selected.record.wakeDate }
    .map { (date, sessions) -> SleepNightView(date, sessions.sortedBy { it.selected.record.start }) }
    .sortedByDescending { it.wakeDate }

/** Display-only combined night. Gaps remain separate from measured/estimated source stages. */
data class SleepNightTimeline(val start: Long, val end: Long, val offsetSeconds: Int,
    val stages: List<SleepStageInterval>, val gaps: List<SleepStageInterval>)

fun SleepNightView.timeline(): SleepNightTimeline? {
    if (overlapping) return null
    val records=sessions.map {it.selected.record}.sortedBy {it.start}
    return SleepNightTimeline(start,end,records.first().offsetSeconds,records.flatMap {it.stages},
        records.zipWithNext().mapNotNull {(a,b) ->
            if(a.end<b.start) SleepStageInterval(a.end,b.start,SleepStage.UNKNOWN) else null
        })
}
