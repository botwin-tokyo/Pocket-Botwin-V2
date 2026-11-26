package com.pocketbotwin.core.diagnostics
import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test
class DiagnosticExportTest {
    @Test fun `export is allowlisted bounded and rejects raw sensitive metadata`() {
        val event=DiagnosticEvent(timestampEpochMillis=1,feature="chat",operation="checkpoint",severity=Severity.INFO,outcomeCode="COMPLETED",traceId="trace-1")
        val output=DiagnosticExportCodec.preview(listOf(event))
        assertTrue(output.contains("raw_errors"));assertTrue(output.contains("trace-1"))
        assertTrue(runCatching {DiagnosticExportCodec.preview(List(2001){event})}.isFailure)
        assertTrue(runCatching {DiagnosticExportCodec.preview(listOf(event.copy(traceId="Bearer private")))}.isFailure)
    }
}
