package com.pocketbotwin.feature.home

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.data.HomeDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

class HomeOpeningTest {
    @get:Rule val compose = createComposeRule()
    @Test fun opensLoadedHistoryAtBottomAndHeaderCollapsedOnReentry() {
        val repository = HomeRepository(Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), HomeDatabase::class.java).build())
        runBlocking {
            val conversation = repository.createConversation("Opening regression")
            repeat(45) { i -> repository.appendMessage(Message(MessageId("opening-$i"), conversation.id, MessageRole.USER, "History message $i", i.toLong())) }
        }
        var visible by mutableStateOf(true)
        compose.setContent { PocketTheme { if (visible) HomeScreen(repository, "Test assistant") } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("History message 44").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("conversation-bottom").assertIsDisplayed()
        compose.onNodeWithContentDescription("Show Home header").assertExists().performClick()
        compose.onNodeWithContentDescription("Hide Home header").assertExists()
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle { visible = true }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("History message 44").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("conversation-bottom").assertIsDisplayed()
        compose.onNodeWithContentDescription("Show Home header").assertExists()
    }
}
