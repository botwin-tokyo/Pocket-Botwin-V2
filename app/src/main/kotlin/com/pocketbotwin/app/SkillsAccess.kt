package com.pocketbotwin.app

import com.pocketbotwin.adapter.companion.CompanionGatewayAdapter
import com.pocketbotwin.adapter.hermes.HermesCapabilityClient
import com.pocketbotwin.core.contracts.SkillCatalogClient
import com.pocketbotwin.core.model.*

fun supportsSkillsCatalog(profile: ConnectionProfile): Boolean = when (profile.mode) {
    ConnectionMode.COMPANION -> profile.modelConfig.protocol == CompanionGatewayAdapter.PROTOCOL
    ConnectionMode.DOTS -> profile.modelConfig.protocol == DotsGateway.PROTOCOL
    ConnectionMode.HERMES -> profile.modelConfig.protocol == HermesCapabilityClient.PROTOCOL
    else -> false
}

/** Follow exactly the same resolved connection as Home; never substitute another agent. */
fun resolveSkillsCatalogSource(profiles: List<ConnectionProfile>, home: ConnectionProfile?, selectedId: String?): ConnectionProfile? =
    (if (selectedId == null) home else profiles.firstOrNull { it.id.value == selectedId })?.takeIf(::supportsSkillsCatalog)

class SkillsAccess(private val companion: SkillCatalogClient, private val native: SkillCatalogClient) : SkillCatalogClient {
    override suspend fun fetch(profile: ConnectionProfile): SkillCatalogResult = when {
        !supportsSkillsCatalog(profile) -> SkillCatalogResult.Failed(SkillCatalogError.UNSUPPORTED, "This connection does not expose a supported skills catalog.")
        profile.mode == ConnectionMode.DOTS -> SkillCatalogResult.Failed(
            SkillCatalogError.UNSUPPORTED,
            "Agent Dots is connected for chat, but its API does not expose skills yet. A read-only skills route must be added to the Dots server before this agent's catalog can appear here."
        )
        profile.mode == ConnectionMode.COMPANION -> companion.fetch(profile)
        else -> native.fetch(profile)
    }
}
