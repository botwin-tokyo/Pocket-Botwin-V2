package com.pocketbotwin.feature.skills

import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SkillsAndroidCacheTest {
    @Test fun androidAtomicCacheSurvivesRecreationAndReplacement() = runBlocking {
        val root = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val dir = File(root, "skills-test-${java.util.UUID.randomUUID()}")
        try {
            val source = SkillCatalogSource(ConnectionId("fixture"), EndpointIdentity("https://fixture.example"), "generation")
            val snapshot = SkillCatalogSnapshot(source, 1000, listOf(AgentSkill("a", "Offline skill", "Saved description")))
            FileSkillCatalogStore(dir).write(snapshot)
            assertEquals(snapshot, FileSkillCatalogStore(dir).read(source))
            FileSkillCatalogStore(dir).write(snapshot.copy(entries = emptyList()))
            assertTrue(FileSkillCatalogStore(dir).read(source)!!.entries.isEmpty())
            FileSkillCatalogStore(dir).retain(emptySet())
            assertNull(FileSkillCatalogStore(dir).read(source))
        } finally { dir.deleteRecursively() }
    }
}
