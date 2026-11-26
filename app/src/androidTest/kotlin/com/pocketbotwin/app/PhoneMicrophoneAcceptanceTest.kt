package com.pocketbotwin.app

import android.content.ContextWrapper
import android.media.MediaMetadataRetriever
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.UUID

/** Explicit phone acceptance: brief local capture, no upload, isolated storage and cleanup. */
class PhoneMicrophoneAcceptanceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun recordsStopsAndAcceptsLocalAudio() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("microphoneLive") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val directory = File(app.cacheDir, "microphone-acceptance-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getFilesDir() = directory }
        val controller = IngestController(context, app.root.secrets)
        try {
            compose.activity.setContent { MaterialTheme { IngestScreen(controller, {}, {}, {}) } }
            compose.onNodeWithText("Record", useUnmergedTree = true).performScrollTo().performClick()
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            compose.waitUntil(15_000) {
                // Exercise the normal Android permission dialog, without changing permission by shell.
                automation.rootInActiveWindow?.findAccessibilityNodeInfosByViewId("com.android.permissioncontroller:id/permission_allow_foreground_only_button")?.firstOrNull()?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                // The app window briefly has no registered Compose root while permission UI owns focus.
                runCatching { compose.onAllNodesWithText("Stop recording").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
            }
            val started = android.os.SystemClock.elapsedRealtime()
            compose.waitUntil(5_000) { android.os.SystemClock.elapsedRealtime() - started >= 2_000 }
            compose.onNodeWithText("Stop recording").performClick()
            compose.onNodeWithText("Use saved recording").assertExists()
            assertTrue(controller.recordingFile().length() > 100)
            MediaMetadataRetriever().use {
                it.setDataSource(controller.recordingFile().absolutePath)
                assertTrue(it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() >= 1_000)
            }
            compose.onNodeWithText("Use saved recording").performClick()
            compose.waitUntil(5_000) { controller.state.value.disk.sourceId != null }
            assertEquals("Ready to upload", controller.state.value.disk.stage)
            assertNull(controller.state.value.disk.uploadId)
            assertNull(controller.state.value.disk.jobId)
            runBlocking { controller.clear() }
            assertNull(controller.state.value.disk.sourceId)
        } finally {
            compose.activity.setContent { MaterialTheme { androidx.compose.material3.Text("Microphone check complete") } }
            compose.waitForIdle()
            directory.deleteRecursively()
        }
    }
}
