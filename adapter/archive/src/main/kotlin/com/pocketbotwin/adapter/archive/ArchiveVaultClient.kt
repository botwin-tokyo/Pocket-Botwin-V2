package com.pocketbotwin.adapter.archive

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.net.URLEncoder
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Only the documented read operations exist here. No write/export/recovery capability. */
class ArchiveVaultClient(private val endpoint: EndpointIdentity, private val ref: SecretRef,
    private val secrets: SecretStore, private val transport: HttpTransport = SafeHttpTransport(),
    private val now: () -> Long = System::currentTimeMillis) : PasswordVaultProvider {
    companion object { const val PROTOCOL = "archive-vault-v1"; const val DEFAULT_URL = "" }
    override val configured = true
    private val mutex = Mutex()
    private var retryAt = 0L
    private class Failure(val kind: VaultFailure) : Exception()
    private suspend fun <T> guarded(block: suspend () -> T): VaultResult<T> = mutex.withLock {
        try {
            if (now() < retryAt) throw Failure(VaultFailure.RATE_LIMITED)
            VaultResult.Ready(block())
        } catch (e: CancellationException) { throw e }
          catch (e: Failure) { VaultResult.Failed(e.kind) }
          catch (_: IOException) { VaultResult.Failed(VaultFailure.OFFLINE) }
          catch (_: TransportException) { VaultResult.Failed(VaultFailure.INVALID_RESPONSE) }
          catch (_: Exception) { VaultResult.Failed(VaultFailure.INVALID_RESPONSE) }
    }
    private fun JsonObject.string(name: String, maxBytes: Int): String {
        val v = get(name) as? JsonPrimitive ?: error("missing string")
        require(v.isString)
        return v.content.also { require(it.toByteArray(Charsets.UTF_8).size <= maxBytes) }
    }
    private suspend fun request(path: String, body: JsonObject? = null): JsonObject {
        val base = endpoint.origin.trimEnd('/') + endpoint.pathScope.trimEnd('/')
        val url = base + path
        val binding = CredentialBinding(ref, PROTOCOL, endpoint)
        require(CredentialBindingValidator.mayUse(binding, PROTOCOL, url, endpoint.remoteProfile))
        val material = (secrets.read(binding) as? Outcome.Success)?.value ?: throw Failure(VaultFailure.UNAUTHORIZED)
        val response = material.use {
            val key = it.bytes.toString(Charsets.UTF_8)
            require(key.isNotEmpty() && key.length <= 8192 && key.all { c -> c.code in 33..126 })
            transport.execute(HttpRequest(url, if (body == null) "GET" else "POST", mapOf(
                "Authorization" to "Bearer $key", "User-Agent" to "ArchiveVaultAgent/1.0",
                "Accept" to "application/json", "Content-Type" to "application/json", "Cache-Control" to "no-store"),
                body?.toString()?.toByteArray(Charsets.UTF_8), maxResponseBytes = 1024 * 1024))
        }
        try {
            if (response.status == 429) {
                val h = response.headers.entries.firstOrNull { it.key.equals("Retry-After", true) }?.value?.firstOrNull()
                val wait = h?.toLongOrNull()?.coerceIn(1,604800)?.times(1000)
                    ?: runCatching { (ZonedDateTime.parse(h, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now()).coerceIn(1000,604800000) }.getOrDefault(60000)
                retryAt = now() + wait
                throw Failure(VaultFailure.RATE_LIMITED)
            }
            when (response.status) {
                401,403 -> throw Failure(VaultFailure.UNAUTHORIZED)
                404 -> throw Failure(VaultFailure.NOT_FOUND)
                409,503,507 -> throw Failure(VaultFailure.UNAVAILABLE)
            }
            if (response.status !in 200..299) throw Failure(VaultFailure.UNAVAILABLE)
            require(response.body.size <= 1024 * 1024)
            val root = Json.parseToJsonElement(response.text()).jsonObject
            if (root["ok"] != JsonPrimitive(true)) throw Failure(VaultFailure.UNAVAILABLE)
            return root.getValue("result").jsonObject
        } finally { response.body.fill(0) }
    }
    override suspend fun list(): VaultResult<List<VaultSummary>> = guarded {
        val entries = mutableListOf<VaultSummary>(); val seenIds = mutableSetOf<String>(); val seenCursors = mutableSetOf<String>()
        var cursor: String? = null
        var totalBytes = 0
        do {
            val page = request("/entries/search", buildJsonObject { put("limit", 100); put("trashed", false); cursor?.let { put("cursor", it) } })
            val items = page.getValue("items").jsonArray
            require(items.size <= 100)
            for (item in items) {
                val row = item.jsonObject
                val id = row.string("id", 256).also { require(it.isNotEmpty() && seenIds.add(it)) }
                val name = row.string("displayName", 512)
                val url = if (row["url"] == null || row["url"] == JsonNull) null else row.string("url", 4096)
                totalBytes += id.toByteArray().size + name.toByteArray().size + (url?.toByteArray()?.size ?: 0)
                require(entries.size < 5000 && totalBytes <= 4 * 1024 * 1024)
                entries.add(VaultSummary(id, name, url))
            }
            require(page.containsKey("nextCursor"))
            cursor = if (page["nextCursor"] == JsonNull) null else page.string("nextCursor", 256).also { require(it.isNotEmpty() && seenCursors.add(it)) }
            require(cursor == null || seenCursors.size < 100)
        } while (cursor != null)
        entries
    }
    override suspend fun detail(id: String): VaultResult<VaultCredential> = guarded {
        require(id.isNotEmpty() && id.toByteArray().size <= 256)
        // One path segment; slashes/control characters cannot alter the endpoint.
        val segment = URLEncoder.encode(id, "UTF-8").replace("+", "%20")
        val result = request("/entries/$segment/reveal", buildJsonObject {})
        // If a server identity is provided, it must match the requested record.
        if (result.containsKey("id")) require(result.string("id", 256) == id)
        VaultCredential(id, result.string("login", 16384), result.string("password", 16384))
    }
}
