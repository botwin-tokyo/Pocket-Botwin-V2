package com.pocketbotwin.app

import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Mutates only the durably identified synthetic note. Cleanup is Trash, never permanent deletion. */
@RunWith(AndroidJUnit4::class)
class SharedNotesLiveAcceptanceTest {
    private fun ok(r: Outcome<Unit>, label: String) {
        if(r !is Outcome.Success) throw AssertionError("$label failed: " + when(r) { is Outcome.Failure -> r.error.code; is Outcome.Unsupported -> r.reason; else -> "unknown" })
    }
    @Test fun syntheticNotesLifecycleAndConflict() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("notesLive") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val fixture = File(app.filesDir, "schedule-private.json")
        val config = try { Json.parseToJsonElement(fixture.readText()).jsonObject } finally { fixture.delete() }
        val root = app.root; val service = root.sharedNotes
        if(root.schedule.configuration() == null) ok(root.schedule.configure(config["origin"]!!.jsonPrimitive.content, config["key"]!!.jsonPrimitive.content, ""), "Schedule credential setup")
        if(!service.state.value.configured) ok(service.useScheduleConnection(root.schedule.configuration()!!), "Reuse scoped V2 key for Notes")
        val seed = File(app.filesDir, "notes-acceptance-id.txt")
        val token = if(seed.exists()) seed.readText() else UUID.randomUUID().toString().also { seed.writeText(it) }
        val label = "PocketBotwin synthetic Notes $token"
        val target = File(app.filesDir, "notes-acceptance-target.txt")
        if(target.exists()) {
            ok(service.discardDraft(), "Close previous synthetic draft")
            ok(service.open(target.readText()), "Open existing synthetic identity")
            val n = service.state.value.draft!!.base!!; assertEquals(label, n.values.title)
            if(n.trashed) ok(service.change("restoreNote", n), "Restore own prior synthetic note")
        } else {
            assertNull("Do not replace an existing draft", service.state.value.draft)
            ok(service.newDraft(), "Start synthetic draft")
            service.edit(SharedNoteValues(label, "Synthetic Notes acceptance only.", "Acceptance", listOf("pocketbotwin-synthetic")))
            ok(service.checkpoint(), "Persist initial draft")
            ok(service.save(), "Create shared synthetic note")
            target.writeText(service.state.value.draft!!.base!!.id)
        }
        val id = target.readText()
        fun current() = service.state.value.draft!!.base!!
        service.edit(current().values.copy(body = "Edited synthetic note — UTF-8 preserved.")); ok(service.checkpoint(), "Checkpoint edit")
        ok(service.save(), "Edit synthetic note")
        ok(service.refresh(SharedNoteFilter(query = token, category = "Acceptance", tags = listOf("pocketbotwin-synthetic"))), "Filtered search")
        assertTrue(service.state.value.notes.any { it.id == id })
        ok(service.change("setPinned", current(), true), "Pin note"); assertTrue(current().pinned)
        ok(service.refresh(SharedNoteFilter(collection = "pinned", query = token)), "Pinned listing"); assertTrue(service.state.value.notes.any { it.id == id })
        ok(service.change("setPinned", current(), false), "Unpin note")
        ok(service.change("setArchived", current(), true), "Archive note"); assertTrue(current().archived)
        ok(service.refresh(SharedNoteFilter(collection = "archive", query = token)), "Archive listing"); assertTrue(service.state.value.notes.any { it.id == id })
        ok(service.change("setArchived", current(), false), "Unarchive note")
        ok(service.change("trashNote", current()), "Trash note"); assertTrue(current().trashed)
        ok(service.change("restoreNote", current()), "Restore note"); assertFalse(current().trashed)
        ok(service.status(id), "Read backup and memory status")
        ok(service.retrySync(id, "backup"), "Retry synthetic backup")
        ok(service.retrySync(id, "memory"), "Retry synthetic memory delivery")
        // A separate controller/storage simulates a second device, only against our note.
        val peerContext = object : ContextWrapper(app) { override fun getFilesDir() = File(app.filesDir, "notes-acceptance-peer").apply { mkdirs() } }
        val peer = SharedNotesController(peerContext, root.secrets)
        if(!peer.state.value.configured) ok(peer.configure(config["origin"]!!.jsonPrimitive.content, config["key"]!!.jsonPrimitive.content), "Second-device scoped key")
        if(peer.state.value.draft != null) ok(peer.discardDraft(), "Close peer draft")
        ok(peer.open(id), "Second-device read")
        peer.edit(peer.state.value.draft!!.values.copy(body = "Second-device synthetic edit")); ok(peer.checkpoint(), "Peer checkpoint")
        service.edit(service.state.value.draft!!.values.copy(body = "Retained stale synthetic draft")); ok(service.checkpoint(), "Stale draft checkpoint")
        val oldRevision = current().revision
        ok(peer.save(), "Second-device save")
        val stale = service.save()
        assertTrue("Stale Notes save must conflict", stale is Outcome.Failure && stale.error.code == "CONFLICT")
        assertEquals(oldRevision, current().revision)
        assertEquals("Retained stale synthetic draft", service.state.value.draft!!.values.body)
        ok(service.discardDraft(), "Explicit synthetic draft discard"); ok(service.open(id), "Reload latest synthetic note")
        assertEquals("Second-device synthetic edit", current().values.body)
        service.edit(current().values.copy(body = "Unsent synthetic draft survives restart")); ok(service.checkpoint(), "Durable restart draft")
        File(app.filesDir, "notes-acceptance-result.json").writeText("""{"shared_key":"passed","create_edit_search_flags_trash_restore":"passed","delivery_status_retry":"passed","stale_revision_refusal":"passed"}""")
        Unit
    }
    @Test fun restartDraftAndTrashCleanup() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("notesRestore") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        assertFalse(File(app.filesDir, "schedule-private.json").exists())
        val service = app.root.sharedNotes
        val id = File(app.filesDir, "notes-acceptance-target.txt").readText()
        assertTrue(service.state.value.configured)
        assertEquals(id, service.state.value.draft!!.base!!.id)
        assertEquals("Unsent synthetic draft survives restart", service.state.value.draft!!.values.body)
        ok(service.save(), "Save restored synthetic draft")
        val note = service.state.value.draft!!.base!!
        assertTrue(note.values.title.startsWith("PocketBotwin synthetic Notes "))
        ok(service.change("trashNote", note), "Clean up synthetic note to Trash")
        ok(service.refresh(SharedNoteFilter(collection = "trash", query = note.values.title)), "Verify Trash cleanup")
        assertTrue(service.state.value.notes.any { it.id == id && it.trashed })
        ok(service.discardDraft(), "Clear synthetic local draft")
        ok(service.refresh(SharedNoteFilter()), "Restore normal Notes listing")
        assertFalse(service.state.value.notes.any { it.id == id })
        ok(app.root.schedule.loadStandaloneAlarms(), "Standalone alarm read")
        val f = File(app.filesDir, "notes-acceptance-result.json")
        f.writeText(JsonObject(Json.parseToJsonElement(f.readText()).jsonObject + mapOf("draft_restart_keystore" to JsonPrimitive("passed"), "synthetic_cleanup_to_trash" to JsonPrimitive("passed"), "standalone_alarm_read" to JsonPrimitive("passed"))).toString())
        Unit
    }
}
