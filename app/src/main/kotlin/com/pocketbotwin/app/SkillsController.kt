package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.adapter.companion.CompanionSkillsClient
import com.pocketbotwin.adapter.hermes.HermesCapabilityClient
import com.pocketbotwin.adapter.hermes.HermesSkillsClient
import com.pocketbotwin.core.contracts.SecretMaterial
import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.SafeHttpTransport
import com.pocketbotwin.feature.settings.data.SettingsRepository
import com.pocketbotwin.feature.skills.FileSkillCatalogStore
import com.pocketbotwin.feature.skills.SkillCatalogRepository
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class SkillsController(context: Context, private val settings: SettingsRepository, private val secrets: SecretStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preferences = context.getSharedPreferences("skills_page", Context.MODE_PRIVATE)
    val selectedId = MutableStateFlow(preferences.getString("source", null))
    val sources = MutableStateFlow<List<ConnectionProfile>>(emptyList())
    val repository = SkillCatalogRepository(FileSkillCatalogStore(File(context.noBackupFilesDir, "skills_catalogs")), SkillsAccess(CompanionSkillsClient(SafeHttpTransport(), secrets), HermesSkillsClient(SafeHttpTransport(), secrets)))
    init {
        scope.launch {
            combine(settings.observeConnections(), settings.observePreferences(), settings.observeActiveConnection(), selectedId) { profiles, prefs, active, selected ->
                val compatible = profiles.filter(::supportsSkillsCatalog)
                val home = resolveHomeChatProfile(prefs.homeChatTarget, profiles, active)
                val target = resolveSkillsCatalogSource(profiles, home, selected)
                compatible to target
            }.collect { (compatible, target) ->
                repository.bind(target, compatible.map(SkillCatalogSource::from).toSet())
                sources.value = compatible
            }
        }
    }
    fun select(id: String?) { preferences.edit().putString("source", id).apply(); selectedId.value = id }
    /** Adds a separately bound catalog profile without selecting it for chat or probing a model. */
    suspend fun addConnection(label: String, url: String, remote: String, key: String): String? = withContext(Dispatchers.IO) {
        val endpoint = EndpointPolicy.validate(url.trim(), remote.trim().ifBlank { null }).valueOrNull()
            ?: return@withContext "Enter a valid HTTPS API mount URL."
        if (label.isBlank() || label.length > 120 || key.isBlank()) return@withContext "Enter a label and this Hermes API's key."
        val remoteName = endpoint.remoteProfile
        if (remoteName != null && remoteName != "default" && (!remoteName.matches(Regex("[A-Za-z0-9_-]{1,64}")) || !endpoint.pathScope.endsWith("/p/$remoteName"))) return@withContext "Match the profile name to the /p/profile suffix in the URL."
        if (key.length > 8192 || key.any { it.code !in 33..126 }) return@withContext "Enter a valid bearer key."
        val ref = SecretRef(UUID.randomUUID().toString())
        val profile = ConnectionProfile(ConnectionId(UUID.randomUUID().toString()), label.trim(), ConnectionMode.HERMES, endpoint, ModelConfig(HermesCapabilityClient.PROTOCOL), ref)
        val stored = SecretMaterial(key.toByteArray()).use { secrets.store(CredentialBinding(ref, HermesCapabilityClient.PROTOCOL, endpoint), it) }
        if (stored !is Outcome.Success) return@withContext "Could not store the key securely. Try again."
        val saved = settings.save(profile, 0)
        if (saved !is WriteResult.Saved) { secrets.delete(ref); return@withContext "Could not save the connection. Try again." }
        select(profile.id.value)
        null
    }
}
