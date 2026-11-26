package com.pocketbotwin.app

import android.content.ContextWrapper
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import java.io.File

class IngestReviewUiTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    @Test fun insertsOnlyReviewedTextAfterExplicitTap() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("ingestUi")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        val context=object:ContextWrapper(app){override fun getFilesDir()=File(app.cacheDir,"ingest-live-acceptance")}
        val controller=IngestController(context,app.root.secrets)
        assertEquals("Transcription: complete",controller.state.value.disk.stage)
        var inserted:String?=null
        compose.activity.setContent {MaterialTheme {IngestScreen(controller,{inserted=it},{},{})}}
        compose.waitForIdle();assertNull(inserted)
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Edited voice review")
        compose.onNodeWithText("Insert into chat").performScrollTo().performClick()
        compose.waitUntil(5000){inserted!=null}
        assertEquals("Edited voice review",inserted)
        assertEquals("Edited voice review",controller.state.value.disk.transcript)
    }
}
