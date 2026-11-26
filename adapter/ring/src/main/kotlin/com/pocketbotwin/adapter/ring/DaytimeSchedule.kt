package com.pocketbotwin.adapter.ring

/** Pure monotonic scheduling. Due slots are inclusive; old slots are never replayed. */
object DaytimeSchedule {
    const val MIN_SPACING_MS = 5 * 60_000L
    const val ATTEMPT_BUDGET_MS = 120_000L
    data class Due(val newest: Long, val missed: LongRange, val nextElapsed: Long)
    fun due(anchor: Long, interval: Long, nextIndex: Long, now: Long): Due? {
        require(anchor >= 0 && interval >= 15 * 60_000L && nextIndex >= 0)
        if(now < anchor || (now-anchor)/interval < nextIndex)return null
        val newest=(now-anchor)/interval
        return Due(newest,nextIndex until newest,Math.addExact(anchor,Math.multiplyExact(newest+1,interval)))
    }
    fun spacingRemaining(now:Long,lastStart:Long?):Long =
        if(lastStart==null)0 else (MIN_SPACING_MS-(now-lastStart)).coerceAtLeast(0)
}
