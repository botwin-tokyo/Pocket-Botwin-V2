package com.pocketbotwin.app

import com.pocketbotwin.core.contracts.SkillCatalogClient
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SkillsAccessTest {
    private val chat = ConnectionProfile(ConnectionId("personal"), "Chat server", ConnectionMode.COMPANION, EndpointIdentity("https://chat.example"), ModelConfig("agent-companion-v1"), SecretRef("chat"))
    private val native = chat.copy(id = ConnectionId("local"), mode = ConnectionMode.HERMES, endpointIdentity = EndpointIdentity("https://local.example"), modelConfig = ModelConfig("hermes-api-v1"))
    @Test fun followsActualHomeConnectionAndUsesItsCompanionClient() = runTest {
        val profiles = listOf(chat, native)
        val home = resolveHomeChatProfile(HomeChatTarget.CHAT_SERVER, profiles, chat.id)
        val selected = resolveSkillsCatalogSource(profiles, home, null)
        assertEquals(chat, selected)
        var called: ConnectionProfile? = null
        val access = SkillsAccess(SkillCatalogClient { called = it; SkillCatalogResult.Loaded(emptyList()) }, SkillCatalogClient { error("Must not use local native agent") })
        assertTrue(access.fetch(selected!!) is SkillCatalogResult.Loaded)
        assertEquals(chat, called)
    }
    @Test fun explicitNativeSelectionDoesNotChangeHomeAndMissingSourcesNeverFallBack() = runTest {
        val profiles = listOf(chat, native)
        assertEquals(native, resolveSkillsCatalogSource(profiles, chat, native.id.value))
        assertNull(resolveSkillsCatalogSource(profiles, null, null))
        assertNull(resolveSkillsCatalogSource(profiles, chat, "deleted"))
        val unsupported = chat.copy(mode = ConnectionMode.DOTS, modelConfig = ModelConfig("agent-dots-v1"))
        assertEquals(unsupported, resolveSkillsCatalogSource(profiles, unsupported, null))
        val access = SkillsAccess(SkillCatalogClient { error("Wrong client") }, SkillCatalogClient { SkillCatalogResult.Loaded(emptyList()) })
        assertTrue(access.fetch(native) is SkillCatalogResult.Loaded)
        assertTrue(access.fetch(unsupported) is SkillCatalogResult.Failed)
        assertFalse(supportsSkillsCatalog(chat.copy(modelConfig = ModelConfig("other"))))
    }
    @Test fun dotsCanBeSelectedWithoutFetchingAnotherAgentsSkills() = runTest {
        val dots = chat.copy(id = ConnectionId("dots"), displayLabel = "Agent Dots", mode = ConnectionMode.DOTS,
            endpointIdentity = EndpointIdentity("https://dots.example", "/api/v1", "agent-id"),
            modelConfig = ModelConfig(DotsGateway.PROTOCOL))
        val profiles = listOf(chat, dots)
        assertTrue(supportsSkillsCatalog(dots))
        assertEquals(dots, resolveSkillsCatalogSource(profiles, chat, dots.id.value))
        val home = resolveHomeChatProfile(HomeChatTarget.AGENT_DOTS, profiles, chat.id)
        assertEquals(dots, resolveSkillsCatalogSource(profiles, home, null))
        val access = SkillsAccess(SkillCatalogClient { error("Wrong agent") }, SkillCatalogClient { error("Wrong agent") })
        val result = access.fetch(dots) as SkillCatalogResult.Failed
        assertEquals(SkillCatalogError.UNSUPPORTED, result.kind)
        assertNotEquals(SkillCatalogSource.from(chat), SkillCatalogSource.from(dots))
    }
    @Test fun protocolIsPartOfCacheIdentity() {
        assertNotEquals(SkillCatalogSource.from(chat), SkillCatalogSource.from(chat.copy(modelConfig = ModelConfig("hermes-api-v1"))))
    }
}
