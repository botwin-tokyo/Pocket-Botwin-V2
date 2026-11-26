package com.pocketbotwin.app

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*

class PortraitAcceptanceTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    @Test fun linkedPortraitLoadsBothVariantsAndRenders() {
        val id=InstrumentationRegistry.getArguments().getString("portraitId")
        Assume.assumeTrue(id?.matches(Regex("p_[0-9a-f]{32}"))==true)
        val app=ApplicationProvider.getApplicationContext<PocketApplication>()
        runBlocking {for(thumb in listOf(true,false)) {
            val bytes=(app.root.sharedContacts.portrait(id!!,thumb) as Outcome.Success).value
            assertNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size))
        }}
        val frame=buildJsonObject {put("id",id);put("focusX",0.3);put("focusY",0.6);put("zoom",2)}
        compose.activity.setContent {MaterialTheme {ContactPortrait(app.root.sharedContacts,frame,"Synthetic portrait",false)}}
        compose.waitUntil(10_000){compose.onAllNodesWithContentDescription("Portrait of Synthetic portrait").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithContentDescription("Portrait of Synthetic portrait").assertIsDisplayed()
    }
}
