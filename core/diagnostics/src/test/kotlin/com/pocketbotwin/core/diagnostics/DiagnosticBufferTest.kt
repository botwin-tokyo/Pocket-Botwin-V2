package com.pocketbotwin.core.diagnostics
import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test
class DiagnosticBufferTest {
    private val event=DiagnosticEvent(timestampEpochMillis=1,feature="chat",operation="probe",severity=Severity.INFO,outcomeCode="OK",traceId="trace-1")
    @Test fun `buffer enforces bounds and rejects arbitrary payload labels`() {
        val buffer=DiagnosticBuffer(2)
        buffer.append(event);buffer.append(event.copy(traceId="trace-2"));buffer.append(event.copy(traceId="trace-3"))
        assertEquals(listOf("trace-2","trace-3"),buffer.snapshot().map { it.traceId })
        listOf(event.copy(operation="Bearer private"),event.copy(traceId="https://private.test?token=x"),event.copy(outcomeCode="raw response body"),event.copy(durationMillis=-1)).forEach(buffer::append)
        assertEquals(2,buffer.snapshot().size)
        buffer.clear();assertTrue(buffer.snapshot().isEmpty())
    }
    @Test fun `invalid capacity is rejected`() { assertTrue(runCatching { DiagnosticBuffer(0) }.isFailure) }
}
