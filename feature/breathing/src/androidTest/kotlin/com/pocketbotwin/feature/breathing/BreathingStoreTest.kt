package com.pocketbotwin.feature.breathing

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BreathingStoreTest {
    private fun store() = BreathingStore(ApplicationProvider.getApplicationContext<Context>())
    private fun sample():BreathSession {
        val id=UUID.randomUUID().toString()
        return BreathSession(id,1700000000000L,source="MIR_CSV",fingerprint=id,trials=listOf(BreathTrial("trial",1700000000000L,mapOf("fvc" to 3.5),listOf(BreathPoint(0.0,0.0),BreathPoint(0.2,6.0)))))
    }
    @Test fun reimportIsDeduplicatedAndSurvivesReopening()=runBlocking {
        val repo=store();val session=sample()
        assertEquals(1,repo.importSessions(listOf(session)))
        assertEquals(0,repo.importSessions(listOf(session.copy(id=UUID.randomUUID().toString()))))
        assertEquals(session,store().get(session.id))
        repo.delete(session.id)
    }
    @Test fun captureCheckpointsPreserveNotesAndContextEditsPreserveCurves()=runBlocking {
        val repo=store();val session=sample();repo.save(session)
        repo.updateContext(session.id,"My context",listOf("exercise"),"After a walk")
        repo.updateTrialNote(session.id,"trial","Note about this maneuver")
        val next=session.copy(trials=session.trials+session.trials.first().copy(id="trial2",metrics=mapOf("fvc" to 4.0)))
        repo.saveCapture(next)
        assertEquals("My context",repo.get(session.id)!!.notes)
        assertEquals("After a walk",repo.get(session.id)!!.title)
        repo.updateContext(session.id,"Edited context",listOf("rest"))
        assertEquals(next.trials.map {if(it.id=="trial")it.copy(notes="Note about this maneuver") else it},store().get(session.id)!!.trials)
        assertEquals("Edited context",store().get(session.id)!!.notes)
        assertTrue(store().get(session.id)!!.contextHistory.any {it.notes=="My context"})
        repo.delete(session.id)
    }
    @Test fun deletingSessionUnlinksButPreservesJournal()=runBlocking {
        val repo=store();val session=sample();repo.save(session)
        val note=BreathNote(UUID.randomUUID().toString(),session.at,"Personal note",sessionIds=listOf(session.id))
        repo.note(note);repo.delete(session.id)
        val reopened=store();reopened.load()
        assertNull(reopened.get(session.id))
        assertEquals(note.text,reopened.notes.value.first {it.id==note.id}.text)
        assertTrue(reopened.notes.value.first {it.id==note.id}.sessionIds.isEmpty())
        repo.deleteNote(note.id)
    }
}
