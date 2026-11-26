package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.HealthMetricRange

data class RingActivitySummary(val steps:Long?,val intervals:Int,val excluded:Int,val reason:String)

/** A conservative recorded subtotal, never a complete daily total or a proportional split. */
fun ringActivitySummary(range:HealthMetricRange,start:Long,end:Long):RingActivitySummary {
    if(range.total!=range.observations.size.toLong()) return RingActivitySummary(null,0,0,"Load the complete day before calculating recorded steps.")
    val candidates=range.observations.filter {it.kind=="steps" && it.qualified && it.flags["history_feature"]==7L && it.statistic=="record_count"}.distinctBy {it.identity}
    if(candidates.map {it.device}.distinct().size>1) return RingActivitySummary(null,0,candidates.size,"Multiple devices: totals are not merged.")
    val eligible=candidates.filter {it.start>=start && it.end<end && it.value>=0 && it.value%1.0==0.0}.sortedBy {it.start}
    var total=0L;var count=0;var excluded=candidates.size-eligible.size
    var index=0
    while(index<eligible.size) {
        val first=index;var lastEnd=eligible[index].end;index++
        while(index<eligible.size && eligible[index].start<=lastEnd) {lastEnd=maxOf(lastEnd,eligible[index].end);index++}
        if(index-first==1) {total+=eligible[first].value.toLong();count++} else excluded+=index-first
    }
    return RingActivitySummary(total.takeIf {count>0},count,excluded,"Wholly contained, non-overlapping ring intervals only. Cross-midnight or overlapping records are excluded; missing intervals are unknown.")
}
