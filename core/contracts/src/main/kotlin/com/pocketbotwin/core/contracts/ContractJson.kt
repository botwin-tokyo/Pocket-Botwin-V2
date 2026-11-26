package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

/** Unknown fields are ignored; unknown executable types and newer major versions fail closed. */
object ContractJson {
    val format = Json { ignoreUnknownKeys = true; encodeDefaults = true; classDiscriminator = "type"; isLenient = false; coerceInputValues = false }

    fun decodeRunEvent(payload: String): Outcome<RunEvent> {
        if (payload.toByteArray(Charsets.UTF_8).size > ContractLimits.MAX_EVENT_BYTES) return invalid("PAYLOAD_TOO_LARGE")
        return try {
            val event = format.decodeFromString<RunEvent>(payload)
            if (event.context.schemaVersion != CONTRACT_VERSION) invalid("UNSUPPORTED_SCHEMA") else Outcome.Success(event)
        } catch (_: SerializationException) { invalid("MALFORMED_PAYLOAD") }
          catch (_: IllegalArgumentException) { invalid("INVALID_FIELD") }
    }
    fun decodeCard(payload: String): CardPresentation {
        if (payload.length > ContractLimits.MAX_CARD_CHARACTERS) return CardPresentation.Text("Content unavailable")
        return try { CardValidator.present(format.decodeFromString<CardEnvelope>(payload)) }
        catch (_: IllegalArgumentException) { CardPresentation.Text("Content unavailable") }
    }
    fun decodeProposal(payload: String): Outcome<ToolProposal> {
        if (payload.length > ContractLimits.MAX_CARD_CHARACTERS) return invalid("PAYLOAD_TOO_LARGE")
        return try {
            val proposal = format.decodeFromString<ToolProposal>(payload)
            if (proposal.schemaVersion != CONTRACT_VERSION) invalid("UNSUPPORTED_SCHEMA") else Outcome.Success(proposal)
        } catch (_: IllegalArgumentException) { invalid("MALFORMED_PAYLOAD") }
    }
    /** Unknown persisted display preferences degrade safely, never enable an executable capability. */
    fun decodeTheme(value: String): ThemeMode = ThemeMode.entries.firstOrNull { it.name == value } ?: ThemeMode.LIGHT
    private fun invalid(code: String): Outcome.Failure = Outcome.Failure(AppError("contracts", "decode", code, "This content could not be read safely"))
}
