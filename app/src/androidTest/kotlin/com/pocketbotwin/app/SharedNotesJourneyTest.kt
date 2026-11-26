package com.pocketbotwin.app

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import com.pocketbotwin.feature.notes.ui.SharedNotesScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class SharedNotesJourneyTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun conflictAndNavigationPreserveDraftWithOriginalRevision() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(app.cacheDir, "notes-ui-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getFilesDir() = dir }
        val secrets = object : SecretStore {
            override suspend fun read(binding: CredentialBinding) = Outcome.Success(SecretMaterial("synthetic".toByteArray()))
            override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
            override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
        }
        val writes = CopyOnWriteArrayList<JsonObject>()
        val note = """{"id":"note","revision":4,"title":"Synthetic note","body":"Original","category":null,"tags":[],"pinned":false,"archived":false,"trashed":false,"updatedAt":123}"""
        val c = SharedNotesController(context, secrets, HttpTransport { req ->
            val body = Json.parseToJsonElement(req.body!!.decodeToString()).jsonObject
            val op = body["operation"]!!.jsonPrimitive.content
            if(op in setOf("capabilities", "listNotes", "getNote")) {
                val result = when(op) { "capabilities" -> """{"local":true}"""; "listNotes" -> "[$note]"; else -> note }
                HttpResponse(200, emptyMap(), "{\"result\":$result}".toByteArray())
            } else { writes += body; HttpResponse(409, emptyMap(), """{"error":{"code":"conflict"}}""".toByteArray()) }
        })
        runBlocking { c.configure("https://example.test", "key"); c.open("note") }
        rule.runOnUiThread { rule.activity.setContent { MaterialTheme { SharedNotesScreen(c) } } }
        rule.onNode(hasSetTextAction() and hasText("Shared note body")).performScrollTo().performTextReplacement("Retain this changed body")
        rule.onNodeWithText("Save shared note").performScrollTo().performClick()
        rule.waitUntil(20_000) { writes.size == 1 && !c.state.value.busy }
        assertEquals(4L, writes.single()["payload"]!!.jsonObject["expectedRevision"]!!.jsonPrimitive.long)
        rule.onNodeWithText("Discard local draft").performScrollTo().performClick()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Back to notes").performScrollTo().performClick()
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Resume saved draft").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Resume saved draft").performClick()
        rule.onNode(hasSetTextAction() and hasText("Retain this changed body")).assertExists()
        runBlocking { c.checkpoint() }
        assertEquals("Retain this changed body", SharedNotesController(context, secrets).state.value.draft!!.values.body)
    }
}
