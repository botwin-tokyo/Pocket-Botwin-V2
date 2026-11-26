package com.pocketbotwin.feature.settings.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.pocketbotwin.core.contracts.ConnectionRepository
import com.pocketbotwin.core.contracts.ProfileRepository
import com.pocketbotwin.core.contracts.SpeechProfileRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One app-scoped instance per store. Metadata only: passwords never enter DataStore. */
class SettingsRepository(context: Context, demo: Boolean = false) : ProfileRepository, ConnectionRepository, SpeechProfileRepository {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
        context.preferencesDataStoreFile(if (demo) "demo_settings" else "settings")
    }
    private val profileKey = stringPreferencesKey("assistant_v1")
    private val preferencesKey = stringPreferencesKey("preferences_v1")
    private val connectionsKey = stringPreferencesKey("connections_v1")
    private val speechKey = stringPreferencesKey("speech_profiles_v1")
    private val activeKey = stringPreferencesKey("active_connection")
    private val onboardedKey = stringPreferencesKey("onboarded")
    override fun observeAssistant(): Flow<AssistantProfile> = store.data.map { it[profileKey]?.let { s -> json.decodeFromString<AssistantProfile>(s) } ?: AssistantProfile() }
    override fun observePreferences(): Flow<Preferences> = store.data.map { it[preferencesKey]?.let { s -> json.decodeFromString<Preferences>(s) } ?: Preferences(dateTime = DateTimePreferences(timeZoneId = java.time.ZoneId.systemDefault().id)) }
    fun observeOnboarded(): Flow<Boolean> = store.data.map { it[onboardedKey] == "yes" }
    suspend fun finishOnboarding() { store.edit { it[onboardedKey] = "yes" } }
    override suspend fun saveAssistant(profile: AssistantProfile, expectedRevision: Long): WriteResult<AssistantProfile> {
        val valid = AssistantNameValidator.validate(profile.displayName)
        if (valid is ValidationResult.Invalid) return WriteResult.Rejected(valid.issues)
        return protectedWrite {
            var result: WriteResult<AssistantProfile> = WriteResult.Missing
            store.edit { prefs ->
                val current = prefs[profileKey]?.let { json.decodeFromString<AssistantProfile>(it) } ?: AssistantProfile()
                if (current.id != profile.id || current.revision != expectedRevision) result = WriteResult.Conflict(current)
                else {
                    val updated = current.copy(displayName=(valid as ValidationResult.Valid).value, avatarRef=profile.avatarRef, revision=current.revision+1)
                    prefs[profileKey] = json.encodeToString(updated)
                    result = WriteResult.Saved(updated)
                }
            }; result
        }
    }
    override suspend fun savePreferences(preferences: Preferences): WriteResult<Preferences> = protectedWrite {
        java.time.ZoneId.of(preferences.dateTime.timeZoneId)
        store.edit { it[preferencesKey] = json.encodeToString(preferences) }
        WriteResult.Saved(preferences)
    }
    suspend fun savePreferencesIfUnchanged(preferences: Preferences, expected: Preferences): WriteResult<Preferences> = protectedWrite {
        var result: WriteResult<Preferences> = WriteResult.Missing
        store.edit { values ->
            val current=values[preferencesKey]?.let { json.decodeFromString<Preferences>(it) } ?: Preferences(dateTime=DateTimePreferences(timeZoneId=java.time.ZoneId.systemDefault().id))
            if(current!=expected)result=WriteResult.Conflict(current)
            else { values[preferencesKey]=json.encodeToString(preferences);result=WriteResult.Saved(preferences) }
        };result
    }
    override fun observeConnections(): Flow<List<ConnectionProfile>> = store.data.map { it[connectionsKey]?.let { s -> json.decodeFromString<List<ConnectionProfile>>(s) } ?: emptyList() }
    override suspend fun get(id: ConnectionId): ConnectionProfile? = observeConnections().first().firstOrNull { it.id==id }
    override suspend fun save(profile: ConnectionProfile, expectedRevision: Long): WriteResult<ConnectionProfile> = protectedWrite {
        val endpointValid=EndpointPolicy.validate(profile.endpointIdentity.origin+profile.endpointIdentity.pathScope,profile.endpointIdentity.remoteProfile)
        if(endpointValid !is ValidationResult.Valid || profile.displayLabel.isBlank()) return@protectedWrite WriteResult.Rejected(listOf(ValidationIssue("connection","INVALID","Enter a label and valid HTTPS endpoint")))
        var result: WriteResult<ConnectionProfile> = WriteResult.Missing
        store.edit { prefs ->
            val all = prefs[connectionsKey]?.let { json.decodeFromString<List<ConnectionProfile>>(it) } ?: emptyList()
            val current = all.firstOrNull { it.id==profile.id }
            if (current != null && current.revision != expectedRevision) result=WriteResult.Conflict(current)
            else if (current == null && expectedRevision != 0L) result=WriteResult.Missing
            else {
                val changedDestination = current != null && (current.endpointIdentity != profile.endpointIdentity || current.mode != profile.mode || current.modelConfig.protocol != profile.modelConfig.protocol)
                val saved = profile.copy(revision=(current?.revision ?: 0)+1, secretRef=if (changedDestination) null else profile.secretRef)
                prefs[connectionsKey]=json.encodeToString(all.filterNot { it.id==saved.id }+saved)
                result=WriteResult.Saved(saved)
            }
        }; result
    }
    override suspend fun delete(id: ConnectionId): WriteResult<Unit> = protectedWrite {
        store.edit { prefs ->
            val all=prefs[connectionsKey]?.let { json.decodeFromString<List<ConnectionProfile>>(it) } ?: emptyList()
            prefs[connectionsKey]=json.encodeToString(all.filterNot { it.id==id })
        }; WriteResult.Saved(Unit)
    }
    fun observeActiveConnection(): Flow<ConnectionId?> = store.data.map { it[activeKey]?.takeIf(String::isNotBlank)?.let(::ConnectionId) }
    suspend fun selectConnection(id: ConnectionId?) { store.edit { it[activeKey]=id?.value.orEmpty() } }
    override fun observeProfiles(): Flow<List<SpeechProfile>> = store.data.map { it[speechKey]?.let { value -> json.decodeFromString<List<SpeechProfile>>(value) } ?: emptyList() }
    override suspend fun save(profile: SpeechProfile): WriteResult<SpeechProfile> = protectedWrite {
        require(profile.languageTag.isNotBlank() && profile.label.isNotBlank())
        var savedProfile=profile
        store.edit { prefs ->
            val all=prefs[speechKey]?.let { json.decodeFromString<List<SpeechProfile>>(it) } ?: emptyList()
            val old=all.firstOrNull { it.id==profile.id }
            val bindingChanged=old!=null && (old.endpoint!=profile.endpoint || old.route!=profile.route || old.protocol!=profile.protocol)
            val saved=if(bindingChanged)profile.copy(secretRef=null) else profile
            savedProfile=saved
            prefs[speechKey]=json.encodeToString(all.filterNot { it.id==profile.id }+saved)
        }; WriteResult.Saved(savedProfile)
    }
    override suspend fun delete(id: SpeechProfileId): WriteResult<Unit> = protectedWrite {
        store.edit { prefs ->
            val all=prefs[speechKey]?.let { json.decodeFromString<List<SpeechProfile>>(it) } ?: emptyList()
            prefs[speechKey]=json.encodeToString(all.filterNot { it.id==id })
        }; WriteResult.Saved(Unit)
    }
    private suspend fun <T> protectedWrite(block: suspend () -> WriteResult<T>): WriteResult<T> = try { block() }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { WriteResult.Rejected(listOf(ValidationIssue("storage", "SAVE_FAILED", "Settings could not be saved. Your entered text is still available; retry or copy it."))) }
}
