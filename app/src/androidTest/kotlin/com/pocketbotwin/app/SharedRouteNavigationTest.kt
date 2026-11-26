package com.pocketbotwin.app

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SharedRouteNavigationTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private fun context() = object : ContextWrapper(app) { private val dir = File(app.cacheDir, "route-test-${UUID.randomUUID()}"); override fun getFilesDir() = dir.apply { mkdirs() } }
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding) = Outcome.Success(SecretMaterial("synthetic".toByteArray()))
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
    }
    private val transport = HttpTransport { request ->
        val op = Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject["operation"]!!.jsonPrimitive.content
        val result = when(op) {
            "capabilities" -> """{"calendar":true,"todos":true,"local":true}"""
            "listNotes" -> "[]"
            else -> """{"generatedAt":"now","stale":false,"calendars":[],"events":[]}"""
        }
        HttpResponse(200, emptyMap(), "{\"result\":$result}".toByteArray())
    }
    @Test fun repeatedLocalNoteLinksOverrideSavedSharedTab() {
        val c = SharedNotesController(context(), secrets, transport)
        runBlocking { c.configure("https://example.test", "key") }
        val token = mutableStateOf<String?>(null)
        rule.runOnUiThread { rule.activity.setContent { MaterialTheme { SharedNotesRoute(c, {}, token.value) { Text("Local note target") } } } }
        rule.onNodeWithText("Local note target").assertDoesNotExist()
        rule.runOnIdle { token.value = "1/same-note" }
        rule.onNodeWithText("Local note target").assertExists()
        rule.onNodeWithText("Shared notes").performClick()
        rule.onNodeWithText("Local note target").assertDoesNotExist()
        rule.runOnIdle { token.value = "2/same-note" }
        rule.onNodeWithText("Local note target").assertExists()
    }
    @Test fun localCalendarLinkOverridesSharedCalendar() {
        val c = ScheduleController(context(), secrets, transport)
        runBlocking { c.configure("https://example.test", "key", "") }
        val token = mutableStateOf<String?>(null)
        rule.runOnUiThread { rule.activity.setContent { MaterialTheme { ScheduleRoute(c, true, {}, token.value) { Text("Local event target") } } } }
        rule.onNodeWithText("Local event target").assertDoesNotExist()
        rule.runOnIdle { token.value = "1/event" }
        rule.onNodeWithText("Local event target").assertExists()
    }
}
