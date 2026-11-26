package com.pocketbotwin.feature.contacts

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.pocketbotwin.core.contracts.ContactsRepository
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.contacts.ui.ContactsScreen
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ContactsImportUiTest {
    @get:Rule val compose = createComposeRule()
    @Test fun selectedImportRequiresReviewAndDoesNotWriteOnSelection() {
        var writes = 0
        val contacts = MutableStateFlow<List<Contact>>(emptyList())
        val repository = object : ContactsRepository {
            override fun observeContacts() = contacts
            override suspend fun get(id: RecordId): Contact? = null
            override suspend fun save(contact: Contact, expectedRevision: Long): WriteResult<Contact> { writes++; contacts.value = listOf(contact.copy(revision = 1)); return WriteResult.Saved(contacts.value.single()) }
            override suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit> = WriteResult.Missing
        }
        compose.setContent { PocketTheme { ContactsScreen(repository, importCandidate = Contact(RecordId("selected"), "Selected Person", emails = listOf(ContactField("person@example.com")))) } }
        compose.onNodeWithText("Review selected import").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, writes) }
        compose.onNodeWithText("Review as new").performClick()
        compose.onNodeWithText("Review imported contact").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, writes) }
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(0, writes) }
    }
}
