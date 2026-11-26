package com.pocketbotwin.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.capture.data.CaptureLocalStore
import com.pocketbotwin.feature.capture.domain.CaptureDraft
import com.pocketbotwin.feature.meetings.MeetingDraft
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LocalSafetyJourneyTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<PocketApplication>()
    private val root get() = app.root
    @Before fun setup() = runBlocking { root.settings.finishOnboarding() }
    private fun homeReady() = rule.waitUntil(20_000) { rule.onAllNodesWithTag("chat-composer").fetchSemanticsNodes().isNotEmpty() }
    private fun meetings() {
        homeReady()
        rule.onNodeWithContentDescription("Settings").performClick()
        rule.onNodeWithText("Voice & meetings").performScrollTo().performClick()
        rule.onNodeWithText("Meetings").performClick()
    }
    private fun edit(label: String, value: String) = rule.onNode(hasSetTextAction() and hasText(label)).performScrollTo().performTextReplacement(value)
    private fun newMeeting() = rule.onNodeWithText("New meeting").performScrollTo().performClick()

    @Test fun meetingReplacementRequiresCancelSaveOrDiscardAfterRecreation() {
        val title = "Saved guard ${UUID.randomUUID()}"
        meetings()
        edit("Meeting title", title); edit("Review and edit transcript", "Keep this transcript")
        newMeeting(); rule.onNodeWithText("Cancel").performClick()
        rule.onNode(hasSetTextAction() and hasText("Keep this transcript")).assertExists()
        rule.activityRule.scenario.recreate()
        rule.waitUntil(20_000) { rule.onAllNodesWithText("New meeting").fetchSemanticsNodes().isNotEmpty() }
        newMeeting(); rule.onNodeWithText("Save and continue").performClick()
        rule.waitUntil(20_000) { runBlocking { root.meetings.observe().first().any { it.title == title && it.transcript == "Keep this transcript" } } }
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Save meeting changes?").fetchSemanticsNodes().isEmpty() }
        edit("Meeting title", "Discard this draft"); edit("Review and edit transcript", "Discard this writing")
        rule.onNodeWithText(title).performScrollTo().performClick()
        rule.onNodeWithText("Discard changes").performClick()
        rule.onNode(hasSetTextAction() and hasText("Keep this transcript")).assertExists()
        assertFalse(runBlocking { root.meetings.observe().first().any { it.title == "Discard this draft" } })
    }
    @Test fun conflictingSaveCannotReplaceTheEditor() {
        val id = UUID.randomUUID().toString(); val title = "Conflict guard $id"
        val initial = runBlocking { (root.meetings.save(MeetingDraft(id, title, "Original"), 0) as WriteResult.Saved).value }
        meetings(); rule.onNodeWithText(title).performScrollTo().performClick()
        edit("Review and edit transcript", "My unsaved edit")
        runBlocking { root.meetings.save(initial.copy(transcript = "Newer saved version"), initial.revision) }
        newMeeting(); rule.onNodeWithText("Save and continue").performClick()
        rule.waitUntil(20_000) { rule.onAllNodesWithText("A newer saved version exists.", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Save meeting changes?").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNode(hasSetTextAction() and hasText("My unsaved edit")).assertExists()
        assertEquals("Newer saved version", runBlocking { root.meetings.get(id)!!.transcript })
    }
    @Test fun invalidSaveKeepsMeetingAndAllowsCancel() {
        meetings(); edit("Review and edit transcript", "Untitled writing")
        newMeeting(); rule.onNodeWithText("Save and continue").performClick()
        rule.onNodeWithText("Save meeting changes?").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNode(hasSetTextAction() and hasText("Untitled writing")).assertExists()
    }
    @Test fun captureCleanupUsesHomeAndReviewReferences() {
        fun source(): Attachment {
            val id = AttachmentId(UUID.randomUUID().toString())
            val file = File(app.filesDir, "capture_sources/${id.value}.bin")
            file.parentFile!!.mkdirs(); file.writeText("Private capture"); check(file.setLastModified(System.currentTimeMillis() - 120_000))
            return Attachment(id, "Capture fixture", "text/plain", file.length(), file.toURI().toString())
        }
        val home = source(); val review = source(); val pending = source(); val orphan = source()
        fun file(value: Attachment) = File(java.net.URI(value.localContentRef))
        runBlocking {
            val conversation = root.home.createConversation("Capture reference")
            val saved = root.home.saveDraft(Draft(conversation.id, "Retain attachment", listOf(home.id)), 0)
            assertTrue(saved is WriteResult.Saved)
            CaptureLocalStore(app).save(CaptureDraft("review", attachment = review))
            root.retainCaptureHandoff("pending-transfer", listOf(pending))
        }
        homeReady(); rule.onNodeWithContentDescription("Add attachment").performClick()
        rule.onNodeWithText("Clean up unused captures").performScrollTo().performClick()
        rule.onNodeWithText("Clean up").performClick()
        rule.waitUntil(20_000) { !file(orphan).exists() }
        assertTrue(file(home).exists()); assertTrue(file(review).exists()); assertTrue(file(pending).exists())
        rule.onNodeWithText("Removed 1 unused files", substring = true).assertExists()
    }
}
