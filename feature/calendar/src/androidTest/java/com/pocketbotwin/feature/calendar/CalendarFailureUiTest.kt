package com.pocketbotwin.feature.calendar

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.pocketbotwin.core.contracts.CalendarRepository
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.calendar.ui.CalendarScreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Rule
import org.junit.Test

class CalendarFailureUiTest {
    @get:Rule val compose = createComposeRule()
    @Test fun failedStoreKeepsScreenAndEditorAvailableWithoutRawError() {
        val repository = object : CalendarRepository {
            override fun observeEvents(): Flow<List<CalendarEvent>> = flow { throw IllegalStateException("PRIVATE DATABASE CONTENT") }
            override suspend fun get(id: RecordId): CalendarEvent? = null
            override suspend fun save(event: CalendarEvent, expectedRevision: Long): WriteResult<CalendarEvent> = WriteResult.Failed(AppError("calendar", "save", "FULL", "Not enough storage"))
            override suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit> = WriteResult.Missing
        }
        compose.setContent { PocketTheme { CalendarScreen(repository) } }
        compose.onNodeWithText("Calendar cannot read its local store.", substring = true).assertExists()
        compose.onNodeWithText("PRIVATE DATABASE CONTENT", substring = true).assertDoesNotExist()
        compose.onNodeWithText("New", useUnmergedTree = true).performClick()
        compose.onNodeWithText("New event").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("CALENDAR").assertExists()
    }
}
