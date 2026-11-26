package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

@Serializable data class AgentSkill(val id: String, val name: String, val description: String, val category: String? = null)

/** Secret reference is a generation identifier, never credential material. */
@Serializable data class SkillCatalogSource(val connectionId: ConnectionId, val endpoint: EndpointIdentity, val credentialGeneration: String, val protocol: String = "hermes-api-v1") {
    companion object {
        fun from(profile: ConnectionProfile) = SkillCatalogSource(profile.id, profile.endpointIdentity, profile.secretRef?.value.orEmpty(), profile.modelConfig.protocol)
    }
}
@Serializable data class SkillCatalogSnapshot(val source: SkillCatalogSource, val fetchedAt: Long, val entries: List<AgentSkill>, val schemaVersion: Int = 1)
enum class SkillCatalogError { SETUP, UNAUTHORIZED, UNSUPPORTED, RATE_LIMITED, NETWORK, TIMEOUT, TLS, INVALID_RESPONSE, TOO_LARGE, REDIRECT, SERVER, STORAGE }
sealed interface SkillCatalogResult {
    data class Loaded(val entries: List<AgentSkill>) : SkillCatalogResult
    data class Failed(val kind: SkillCatalogError, val message: String, val retryAfterMillis: Long? = null) : SkillCatalogResult
}
data class SkillCatalogState(val source: SkillCatalogSource? = null, val snapshot: SkillCatalogSnapshot? = null, val refreshing: Boolean = false, val error: SkillCatalogResult.Failed? = null, val retryAt: Long = 0)

object SkillCatalogLimits {
    const val MAX_BYTES = 4 * 1024 * 1024
    const val MAX_ENTRIES = 5000
    fun validate(entries: List<AgentSkill>) {
        require(entries.size <= MAX_ENTRIES)
        require(entries.map { it.id }.distinct().size == entries.size)
        entries.forEach {
            require(it.id.isNotBlank() && it.id.length <= 1024 && it.id.none(Char::isISOControl))
            require(it.name.isNotBlank() && it.name.length <= 512 && it.name.none(Char::isISOControl))
            require(it.description.length <= 32768)
            require(it.category == null || (it.category.length <= 256 && it.category.none(Char::isISOControl)))
        }
    }
}
