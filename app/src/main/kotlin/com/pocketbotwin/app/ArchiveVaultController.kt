package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.adapter.archive.ArchiveVaultClient
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class ArchiveVaultController(context: Context, private val secrets: SecretStore) {
    private val prefs = context.getSharedPreferences("archive_vault_connection", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    val url: String get() = prefs.getString("endpoint", ArchiveVaultClient.DEFAULT_URL)!!
    private fun saved(): PasswordVaultProvider {
        val ref = prefs.getString("ref", null) ?: return UnconfiguredPasswordVault
        val endpoint = EndpointPolicy.validate(url).valueOrNull() ?: return UnconfiguredPasswordVault
        return ArchiveVaultClient(endpoint, SecretRef(ref), secrets)
    }
    private val mutable = MutableStateFlow(saved())
    val provider = mutable.asStateFlow()
    suspend fun configure(url: String, key: String): String? = mutex.withLock {
        withContext(Dispatchers.IO) {
            val endpoint = EndpointPolicy.validate(url.trim()).valueOrNull()
                ?: return@withContext "Enter a valid HTTPS Archive API address."
            if (key.isBlank() || key.length > 8192 || key.any { it.code !in 33..126 }) return@withContext "Enter the Archive API key exactly as supplied."
            val ref = SecretRef("archive-vault-" + UUID.randomUUID())
            var committed = false
            try {
                val result = SecretMaterial(key.toByteArray(Charsets.UTF_8)).use { secrets.store(CredentialBinding(ref, ArchiveVaultClient.PROTOCOL, endpoint), it) }
                if (result !is Outcome.Success) return@withContext "Could not save the key securely."
                val candidate = ArchiveVaultClient(endpoint, ref, secrets)
                val check = candidate.list()
                if (check is VaultResult.Failed) return@withContext com.pocketbotwin.feature.passwordmanager.vaultFailureText(check.reason)
                val oldRef = prefs.getString("ref", null)
                if (!prefs.edit().putString("endpoint", endpoint.origin + endpoint.pathScope.trimEnd('/')).putString("ref", ref.value).commit())
                    return@withContext "Could not save the Archive connection."
                committed = true
                mutable.value = candidate
                oldRef?.let { secrets.delete(SecretRef(it)) }
                null
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { "Could not verify the Archive connection. Your previous connection was kept." }
              finally { if (!committed) withContext(NonCancellable) { secrets.delete(ref) } }
        }
    }
    suspend fun disconnect() = mutex.withLock {
        withContext(Dispatchers.IO) {
            val old = prefs.getString("ref", null)
            check(prefs.edit().remove("ref").commit())
            mutable.value = UnconfiguredPasswordVault
            old?.let { secrets.delete(SecretRef(it)) }
        }
    }
}
