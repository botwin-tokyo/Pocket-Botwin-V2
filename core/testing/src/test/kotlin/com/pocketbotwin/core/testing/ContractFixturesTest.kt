package com.pocketbotwin.core.testing

import com.pocketbotwin.core.contracts.ContractJson
import com.pocketbotwin.core.model.*
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ContractFixturesTest {
    private val root: File = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .first { File(it, "contracts/fixtures/v1/catalog.json").exists() }
    private val fixtures get() = File(root, "contracts/fixtures/v1")
    @Test fun `every contract fixture validates against frozen schema and expected failures`() {
        val catalog = Json.parseToJsonElement(File(fixtures, "catalog.json").readText()).jsonArray
        val contracts = mutableSetOf<String>()
        assertTrue(catalog.size >= 30)
        for (entry in catalog.map { it.jsonObject }) {
            val file = entry.getValue("file").jsonPrimitive.content
            val contract = entry.getValue("contract").jsonPrimitive.content
            contracts += contract
            val shouldValidate = entry.getValue("schemaValid").jsonPrimitive.boolean
            val text = File(fixtures, file).readText()
            val payload = runCatching { Json.parseToJsonElement(text) }.getOrNull()
            val schema = Json.parseToJsonElement(File(root, "contracts/schemas/v1/$contract.schema.json").readText()).jsonObject
            val errors = payload?.let { FixtureSchemaValidator.validate(schema, it) } ?: listOf("malformed JSON")
            assertEquals("$file: $errors", shouldValidate, errors.isEmpty())
            if (shouldValidate) {
                when (contract) {
                    "C1" -> { val profile = ContractJson.format.decodeFromString<AssistantProfile>(text); assertTrue(AssistantNameValidator.validate(profile.displayName) is ValidationResult.Valid) }
                    "C2" -> ContractJson.format.decodeFromString<CapabilitySnapshot>(text)
                    "C3" -> assertTrue(file, ContractJson.decodeRunEvent(text) is Outcome.Success)
                    "C4" -> assertNotNull(ContractJson.decodeCard(text))
                    "C5" -> ContractJson.format.decodeFromString<ApprovalRequest>(text)
                    "C6" -> ContractJson.format.decodeFromString<SpeechCapability>(text)
                    "C7" -> ContractJson.format.decodeFromString<SyncStatus>(text)
                    "C8" -> ContractJson.format.decodeFromString<AppError>(text)
                }
            }
        }
        assertEquals((1..8).map { "C$it" }.toSet(), contracts)
    }
    @Test fun `fixture unknown cards are safe text and expiry remains unapprovable`() {
        assertTrue(ContractJson.decodeCard(File(fixtures, "c4-card-unknown.json").readText()) is CardPresentation.Text)
        assertTrue(ContractJson.decodeCard(File(fixtures, "c4-card-newer-schema.json").readText()) is CardPresentation.Text)
        val expired = ContractJson.format.decodeFromString<ApprovalRequest>(File(fixtures, "c5-approval-expired.json").readText())
        assertFalse(ApprovalValidator.canResolve(expired, ApprovalDecision(expired.actionId, ApprovalChoice.APPROVE_ONCE, expired.immutableDigest, 2), 2))
    }
    @Test fun `schema validator catches required enum type and limit violations`() {
        val schema = Json.parseToJsonElement("""{"type":"object","required":["state"],"properties":{"state":{"type":"string","enum":["SAFE"]}},"additionalProperties":false}""").jsonObject
        assertTrue(FixtureSchemaValidator.validate(schema, Json.parseToJsonElement("""{"state":"SAFE"}""")).isEmpty())
        listOf("{}", """{"state":"EXECUTE"}""", """{"state":3}""", """{"state":"SAFE","extra":true}""").forEach { assertFalse(FixtureSchemaValidator.validate(schema, Json.parseToJsonElement(it)).isEmpty()) }
        assertFalse(FixtureSchemaValidator.validate(Json.parseToJsonElement("""{"unknownAssertion":true}""").jsonObject, JsonNull).isEmpty())
    }
}
