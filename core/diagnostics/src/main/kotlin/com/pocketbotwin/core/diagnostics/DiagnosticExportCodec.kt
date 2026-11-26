package com.pocketbotwin.core.diagnostics
import com.pocketbotwin.core.model.DiagnosticEvent
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
@Serializable data class DiagnosticExport(val schemaVersion:Int=1,val events:List<DiagnosticEvent>,val exclusions:List<String> = listOf("prompts","messages","contacts","transcripts","coordinates","media","credentials","endpoints","raw_errors"))
object DiagnosticExportCodec {
    private val json=Json {prettyPrint=true;encodeDefaults=true}
    fun preview(events:List<DiagnosticEvent>):String {
        require(events.size<=2000 && events.all(DiagnosticPolicy::isSafe))
        return json.encodeToString(DiagnosticExport(events=events)).also {require(it.toByteArray().size<=1_000_000)}
    }
}
