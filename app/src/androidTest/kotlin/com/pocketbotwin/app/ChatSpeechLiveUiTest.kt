package com.pocketbotwin.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.HomeUiState
import org.junit.*
import java.util.UUID

/** Explicit synthetic speech only; creates no backend chat run. */
class ChatSpeechLiveUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Test fun toggleSpeaksNewCompletionAndStops() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("kokoroUi") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val conversation = ConversationId("speech-ui")
        val id = UUID.randomUUID().toString()
        val run = RunRecord(RequestId(id), conversation, ConnectionId("speech-ui"), id, "synthetic",
            state = RunState.ACCEPTED, partialText = "Voice replies are enabled. This is a chat control test.")
        val state = mutableStateOf(HomeUiState(conversation = Conversation(conversation, "Speech test"), runs = listOf(run.copy(state = RunState.COMPLETED))))
        compose.activity.setContent { MaterialTheme { ChatSpeechControls(state.value, app.root) } }
        compose.onNodeWithText("Voice replies: OFF").assertExists().performClick()
        compose.onNodeWithText("Voice replies: ON").assertExists()
        compose.onNodeWithText("Stop speech").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(runs = listOf(run)) }
        compose.waitForIdle()
        compose.runOnIdle { state.value = state.value.copy(runs = listOf(run.copy(state = RunState.COMPLETED))) }
        compose.waitUntil(90_000) { compose.onAllNodesWithText("Speech finished").fetchSemanticsNodes().isNotEmpty() }
        val next = run.copy(requestId = RequestId(UUID.randomUUID().toString()))
        compose.runOnIdle { state.value = state.value.copy(runs = listOf(next)) }
        compose.waitForIdle()
        compose.runOnIdle { state.value = state.value.copy(runs = listOf(next.copy(state = RunState.COMPLETED))) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Stop speech").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Voice replies: ON").performClick()
        compose.onNodeWithText("Voice replies: OFF").assertExists()
        compose.onNodeWithText("Stop speech").assertDoesNotExist()
    }
}
