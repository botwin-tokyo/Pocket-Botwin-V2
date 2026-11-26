package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Explicit opt-in, app-private ephemeral key handoff. Never reveals an entry. */
class ArchiveVaultDeviceTest {
    @Test fun configureAndList() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("archiveSetup") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val file = File(app.filesDir, "archive-setup-private.json")
        val config = try { Json.parseToJsonElement(file.readText()).jsonObject } finally { file.delete() }
        val result = app.root.archiveVault.configure(config.getValue("url").jsonPrimitive.content, config.getValue("apiKey").jsonPrimitive.content)
        assertTrue("Archive configuration failed; private details withheld", result == null)
        val list = app.root.archiveVault.provider.value.list()
        assertTrue("Archive list request failed", list is VaultResult.Ready)
        println("Archive live list success; entries=" + (list as VaultResult.Ready).value.size)
    }
    @Test fun savedKeyWorksAfterProcessRestart() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("archiveVerify") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        assertTrue("Saved connection missing", app.root.archiveVault.provider.value.configured)
        val list = app.root.archiveVault.provider.value.list()
        assertTrue("Saved Archive credential did not authenticate", list is VaultResult.Ready)
    }
}
