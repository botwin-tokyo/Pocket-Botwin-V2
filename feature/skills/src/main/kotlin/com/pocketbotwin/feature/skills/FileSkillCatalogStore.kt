package com.pocketbotwin.feature.skills

import com.pocketbotwin.core.contracts.SkillCatalogStore
import com.pocketbotwin.core.model.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** App-private cache. Atomic replacement keeps the previous snapshot if a write fails. */
class FileSkillCatalogStore(private val directory: File) : SkillCatalogStore {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun file(source: SkillCatalogSource): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(json.encodeToString(source).toByteArray()).joinToString("") { "%02x".format(it) }
        return File(directory, "$hash.json")
    }
    override suspend fun read(source: SkillCatalogSource): SkillCatalogSnapshot? = withContext(Dispatchers.IO) { mutex.withLock {
        val file = file(source)
        if (!file.exists()) return@withLock null
        require(file.length() <= SkillCatalogLimits.MAX_BYTES * 2L) { "Invalid cache size" }
        val snapshot = json.decodeFromString<SkillCatalogSnapshot>(file.readText())
        require(snapshot.schemaVersion == 1 && snapshot.source == source && snapshot.fetchedAt >= 0)
        SkillCatalogLimits.validate(snapshot.entries)
        snapshot
    } }
    override suspend fun write(snapshot: SkillCatalogSnapshot) = withContext(Dispatchers.IO) { mutex.withLock {
        require(snapshot.schemaVersion == 1 && snapshot.fetchedAt >= 0)
        SkillCatalogLimits.validate(snapshot.entries)
        val bytes = json.encodeToString(snapshot).toByteArray()
        require(bytes.size <= SkillCatalogLimits.MAX_BYTES * 2)
        check(directory.isDirectory || directory.mkdirs())
        val target = file(snapshot.source)
        val temp = File(directory, target.name + ".tmp")
        try {
            java.io.FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
        Unit
    } }
    override suspend fun retain(sources: Set<SkillCatalogSource>) = withContext(Dispatchers.IO) { mutex.withLock {
        val names = sources.map { file(it).name }.toSet()
        directory.listFiles()?.filter { it.extension == "json" && it.name !in names }?.forEach { check(it.delete()) }
        Unit
    } }
}
