package com.pocketbotwin.feature.skills

import com.pocketbotwin.core.model.*
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class FileSkillCatalogStoreTest {
    private val source = SkillCatalogSource(ConnectionId("pc"), EndpointIdentity("https://pc.example", "/p/test", "test"), "key-generation-1")
    @Test fun roundTripIsolationAndInvalidation() = runTest {
        val dir = Files.createTempDirectory("skills-test").toFile()
        try {
            val store = FileSkillCatalogStore(dir)
            val saved = SkillCatalogSnapshot(source, 123, listOf(AgentSkill("a", "One", "Description")))
            store.write(saved)
            assertEquals(saved, FileSkillCatalogStore(dir).read(source))
            assertNull(store.read(source.copy(credentialGeneration = "new-key")))
            assertNull(store.read(source.copy(endpoint = EndpointIdentity("https://other.example"))))
            store.retain(setOf(source.copy(credentialGeneration = "new-key")))
            assertNull(store.read(source))
        } finally { dir.deleteRecursively() }
    }
    @Test fun invalidReplacementPreservesGoodSnapshotAndFutureSchemaIsNotOverwrittenOnRead() = runTest {
        val dir = Files.createTempDirectory("skills-test").toFile()
        try {
            val store = FileSkillCatalogStore(dir)
            val saved = SkillCatalogSnapshot(source, 123, listOf(AgentSkill("a", "One", "Description")))
            store.write(saved)
            assertTrue(runCatching { store.write(saved.copy(entries = saved.entries + saved.entries)) }.isFailure)
            assertEquals(saved, store.read(source))
            val file = dir.listFiles()!!.single()
            val future = file.readText().replace("\"schemaVersion\":1", "\"schemaVersion\":2")
            file.writeText(future)
            assertTrue(runCatching { store.read(source) }.isFailure)
            assertEquals(future, file.readText())
        } finally { dir.deleteRecursively() }
    }
}
