package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.*

data class HealthCoverage(val successful:Int,val eligible:Int,val missed:Int,val longestSuccessGap:Long?)
fun healthCoverage(attempts:List<HealthAttempt>):HealthCoverage {
    val slots=attempts.filter {it.runId!=null && it.origin=="automatic" && it.terminal && it.outcome!=HealthAttemptOutcome.CANCELLED}
        .distinctBy {Triple(it.runId,it.generation,it.slotIndex)}
    val gaps=slots.groupBy {it.runId to it.generation}.values.flatMap {group ->
        group.filter {it.outcome==HealthAttemptOutcome.SUCCESS}.sortedBy {it.dueElapsed}
            .zipWithNext {a,b -> b.dueElapsed-a.dueElapsed}
    }
    return HealthCoverage(slots.count {it.outcome==HealthAttemptOutcome.SUCCESS},slots.size,
        slots.count {it.outcome==HealthAttemptOutcome.MISSED},gaps.maxOrNull())
}
