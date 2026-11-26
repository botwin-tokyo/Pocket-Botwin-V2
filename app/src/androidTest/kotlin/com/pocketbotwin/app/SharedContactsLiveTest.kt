package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class SharedContactsLiveTest {
    @Test fun syntheticLifecycle()=runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("contactsLive")=="true")
        val app=ApplicationProvider.getApplicationContext<PocketApplication>(); val c=app.root.sharedContacts
        if(!c.state.value.configured)assertTrue(c.useScheduleConnection(app.root.schedule.configuration()!!) is Outcome.Success)
        assertTrue(c.state.value.draft==null)
        assertTrue(c.newDraft() is Outcome.Success)
        c.edit(SharedContactValues("PocketBotwin synthetic Contacts acceptance",notes="Synthetic integration test; safe to remove."))
        assertTrue("Create failed",c.save() is Outcome.Success)
        val created=c.state.value.draft!!.base!!
        c.edit(created.values.copy(subtitle="Updated on Android"))
        assertTrue("Update failed",c.save() is Outcome.Success)
        val restored=SharedContactsController(app,app.root.secrets)
        assertEquals(created.id,restored.state.value.draft!!.base!!.id)
        assertEquals("Updated on Android",restored.state.value.draft!!.values.subtitle)
        assertTrue("Delete failed",restored.delete() is Outcome.Success)
        assertFalse(restored.state.value.catalog!!.contacts.any {it.id==created.id})
        // Do not write through the earlier controller after the restart simulation.
    }
}
