package com.pocketbotwin.core.model

import org.junit.Assert.*
import org.junit.Test

class DomainValidationTest {
    @Test fun `assistant names count graphemes instead of code units`() {
        listOf(AssistantProfile().displayName, "G", "緑", "R\u0079o\u0304ko", "👩🏽‍💻", "🇯🇵", "عائشة", "क", "👨‍👩‍👧‍👦".repeat(40)).forEach { assertTrue(it, AssistantNameValidator.validate(it) is ValidationResult.Valid) }
        assertEquals(1, AssistantNameValidator.graphemeCount("👨‍👩‍👧‍👦"))
        assertEquals(1, AssistantNameValidator.graphemeCount("🇯🇵"))
        assertEquals(1, AssistantNameValidator.graphemeCount("e\u0301"))
        assertEquals("緑", AssistantNameValidator.validate("  緑  ").valueOrNull())
    }
    @Test fun `invalid names fail locally`() {
        listOf("", "  ", "x".repeat(41), "a\nb", "a\rb", "a\tb", "a\u0000b", "a\u2028b", "a\u202Eb", "a\u200Bb", "\u200D", "\uD800").forEach { assertTrue(it, AssistantNameValidator.validate(it) is ValidationResult.Invalid) }
    }
    @Test fun `profile default is light and name never changes identity`() {
        val profile = AssistantProfile()
        assertEquals(profile.id, profile.copy(displayName = "緑").id)
        assertEquals(ThemeMode.LIGHT, Preferences().theme)
    }
    @Test fun `endpoint policy canonicalizes origin and port`() {
        assertEquals(EndpointIdentity("https://example.com", "/api"), EndpointPolicy.validate("https://EXAMPLE.com:443/api/").valueOrNull())
        assertEquals("https://[::1]:8443", EndpointPolicy.validate("https://[::1]:8443/api").valueOrNull()?.origin)
    }
    @Test fun `endpoint rejects cleartext credentials query and path ambiguity`() {
        listOf("http://example.com", "https://a:b@example.com", "https://example.com?key=secret", "https://example.com/#x", "https://example.com/a/../b", "https://example.com/%2e%2e/b", "https://example.com//api", "https://example.com:0", "https://example.com:65536", " https://example.com", "https://").forEach { assertTrue(it, EndpointPolicy.validate(it) is ValidationResult.Invalid) }
    }
    @Test fun `credential binding isolates protocol host profile and path boundary`() {
        val binding = CredentialBinding(SecretRef("secret-ref"), "hermes-v1", EndpointIdentity("https://example.com", "/api", "personal"))
        assertTrue(CredentialBindingValidator.mayUse(binding, "hermes-v1", "https://example.com/api/runs", "personal"))
        listOf("https://evil.test/api/runs", "https://example.com/api2", "https://example.com/api?key=x", "http://example.com/api").forEach { assertFalse(CredentialBindingValidator.mayUse(binding, "hermes-v1", it, "personal")) }
        assertFalse(CredentialBindingValidator.mayUse(binding, "tts", "https://example.com/api", "personal"))
        assertFalse(CredentialBindingValidator.mayUse(binding, "hermes-v1", "https://example.com/api", "work"))
    }
    @Test fun `session identities do not collide between nodes`() {
        val mapping = SessionMapping(ConversationId("c"), ConnectionId("connection"), NodeId("a"), "profile", "session")
        assertNotEquals(mapping, mapping.copy(nodeId = NodeId("b")))
        assertNotEquals(mapping, mapping.copy(remoteProfile = "other"))
    }
    @Test fun `calendar models use distinct timed and exclusive all day ranges`() {
        val event = CalendarEvent(RecordId("e"), "Planning", EventSchedule.Timed(1_793_511_000_000, 1_793_514_600_000, "America/Toronto"))
        assertTrue(RecordValidators.event(event) is ValidationResult.Valid)
        assertTrue(RecordValidators.event(event.copy(schedule = EventSchedule.Timed(2, 1, "UTC"))) is ValidationResult.Invalid)
        assertTrue(RecordValidators.event(event.copy(schedule = EventSchedule.Timed(1, 2, "Not/AZone"))) is ValidationResult.Invalid)
        assertTrue(RecordValidators.event(event.copy(schedule = EventSchedule.AllDay("2026-10-01", "2026-10-02"))) is ValidationResult.Valid)
        assertTrue(RecordValidators.event(event.copy(schedule = EventSchedule.AllDay("2026-10-01", "2026-10-01"))) is ValidationResult.Invalid)
        assertTrue(RecordValidators.event(event.copy(schedule = EventSchedule.AllDay("2026-02-30", "2026-03-02"))) is ValidationResult.Invalid)
    }
    @Test fun `local validation rejects invalid revisions and content`() {
        assertTrue(RecordValidators.note(Note(RecordId("n"), "", "body")) is ValidationResult.Invalid)
        assertTrue(RecordValidators.note(Note(RecordId("n"), "Title", revision = -1)) is ValidationResult.Invalid)
        assertTrue(RecordValidators.contact(Contact(RecordId("c"), "Name", phones = listOf(ContactField("\n")))) is ValidationResult.Invalid)
        assertTrue(RecordValidators.listItem(ListItem(RecordId("i"), RecordId("l"), "Item", position = -1)) is ValidationResult.Invalid)
        assertTrue(RecordValidators.listItem(ListItem(RecordId("i"), RecordId("l"), "Item", dueDate = "tomorrow")) is ValidationResult.Invalid)
    }
    @Test fun `unknown malformed and deleted reference cards are inert snapshots`() {
        val card = CardEnvelope(type = "schedule", title = "Today", fallbackText = "Planning at 10", recordRef = RecordRef(RecordKind.CALENDAR_EVENT, RecordId("e")))
        assertTrue(CardValidator.present(card) is CardPresentation.Record)
        assertEquals(CardPresentation.Text("Planning at 10"), CardValidator.present(card.copy(type = "execute_shell")))
        assertTrue(CardValidator.present(card.copy(schemaVersion = 9)) is CardPresentation.Text)
        assertTrue(CardValidator.present(card.copy(recordRef = null)) is CardPresentation.Text)
        assertTrue(CardValidator.present(card.copy(recordRef = RecordRef(RecordKind.CONTACT, RecordId("c")))) is CardPresentation.Text)
    }
    @Test fun `declared and expired capabilities never enable features`() {
        val c = CapabilitySnapshot(ConnectionId("c"), 0, mapOf(Capability.TEXT to CapabilityFlag(true, CapabilityEvidence.DECLARED)))
        assertFalse(c.supports(Capability.TEXT, 1))
        assertFalse(c.supports(Capability.IMAGES, 1))
        val verified = c.copy(flags = mapOf(Capability.TEXT to CapabilityFlag(true, CapabilityEvidence.VERIFIED)), expiresAtEpochMillis = 10)
        assertTrue(verified.supports(Capability.TEXT, 9))
        assertFalse(verified.supports(Capability.TEXT, 10))
    }
}
