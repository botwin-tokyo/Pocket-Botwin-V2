package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class ContractJsonTest {
    private val event = RunEvent.TextDelta(EventContext(RequestId("request"), ConnectionId("profile"), sequence = 1), "Hello")
    @Test fun `events round trip and tolerate added fields`() {
        val encoded = ContractJson.format.encodeToString<RunEvent>(event)
        assertEquals(Outcome.Success(event), ContractJson.decodeRunEvent(encoded))
        val added = encoded.dropLast(1) + ",\"futureMetadata\":true}"
        assertEquals(Outcome.Success(event), ContractJson.decodeRunEvent(added))
    }
    @Test fun `unknown event schemas and oversized payloads fail closed`() {
        val encoded = ContractJson.format.encodeToString<RunEvent>(event)
        assertTrue(ContractJson.decodeRunEvent(encoded.replace("text_delta", "execute_shell")) is Outcome.Failure)
        assertTrue(ContractJson.decodeRunEvent(encoded.replace("\"schemaVersion\":1", "\"schemaVersion\":2")) is Outcome.Failure)
        assertTrue(ContractJson.decodeRunEvent("{") is Outcome.Failure)
        assertTrue(ContractJson.decodeRunEvent("x".repeat(ContractLimits.MAX_EVENT_BYTES + 1)) is Outcome.Failure)
    }
    @Test fun `malformed cards always have an inert fallback`() {
        assertEquals(CardPresentation.Text("Content unavailable"), ContractJson.decodeCard("{"))
        assertEquals(CardPresentation.Text("Content unavailable"), ContractJson.decodeCard("x".repeat(ContractLimits.MAX_CARD_CHARACTERS + 1)))
        assertEquals(ThemeMode.LIGHT, ContractJson.decodeTheme("FUTURE_THEME"))
    }
    @Test fun `unknown phone operation is not executable`() {
        val proposal = ToolProposal(actionId = ActionId("a"), requestId = RequestId("r"), connectionId = ConnectionId("c"), principal = RemotePrincipal(NodeId("n"), "p", "s"), operation = PhoneOperation.READ_SELECTED_RECORDS, scope = ActionScope(), purpose = "Selected context", destination = EndpointIdentity("https://example.test"), expiresAtEpochMillis = 10, immutableDigest = "digest")
        val encoded = ContractJson.format.encodeToString(proposal)
        assertTrue(ContractJson.decodeProposal(encoded) is Outcome.Success)
        assertTrue(ContractJson.decodeProposal(encoded.replace("READ_SELECTED_RECORDS", "RUN_ARBITRARY_CODE")) is Outcome.Failure)
    }
    @Test fun `secret material never prints and close clears owned byte array`() {
        val bytes = byteArrayOf(11, 12, 13)
        val material = SecretMaterial(bytes)
        assertEquals("SecretMaterial([REDACTED])", material.toString())
        material.close()
        assertArrayEquals(byteArrayOf(0, 0, 0), bytes)
    }
}
