package com.pocketbotwin.core.diagnostics
import com.pocketbotwin.core.model.DiagnosticEvent
/** Bounded allowlisted metadata only. No Throwable, prompts, media, headers, or free-form payloads. */
class DiagnosticBuffer(private val capacity:Int=200) {
    init { require(capacity in 1..2000) }
    private val events=ArrayDeque<DiagnosticEvent>()
    @Synchronized fun append(event:DiagnosticEvent) {
        if(!DiagnosticPolicy.isSafe(event))return
        if(events.size>=capacity)events.removeFirst()
        events.addLast(event)
    }
    @Synchronized fun snapshot():List<DiagnosticEvent> = events.toList()
    @Synchronized fun clear(){events.clear()}
}
object DiagnosticPolicy {
    private val label=Regex("[A-Za-z0-9_.-]{1,80}")
    private val trace=Regex("[A-Za-z0-9_-]{1,100}")
    fun isSafe(event:DiagnosticEvent):Boolean = event.schemaVersion==1 && event.timestampEpochMillis>=0 &&
        listOf(event.feature,event.operation,event.outcomeCode).all { label.matches(it) } && trace.matches(event.traceId) &&
        (event.durationMillis?.let { it>=0 } ?: true)
}
