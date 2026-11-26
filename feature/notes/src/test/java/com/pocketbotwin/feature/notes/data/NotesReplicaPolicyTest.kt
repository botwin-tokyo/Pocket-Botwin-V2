package com.pocketbotwin.feature.notes.data

import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test

class NotesReplicaPolicyTest {
    private val lineage = ReplicaLineage(RecordRef(RecordKind.NOTE, RecordId("record")), remoteRevision = 3, localRevision = 7)
    @Test fun remoteAndLocalRevisionsRemainIndependent() {
        assertTrue(NotesReplicaPolicy.conflictFields(7, false, lineage, 3, false, false).isEmpty())
        assertEquals(setOf("revision"), NotesReplicaPolicy.conflictFields(8, false, lineage, 3, false, false))
        assertEquals(setOf("revision"), NotesReplicaPolicy.conflictFields(7, false, lineage, 7, false, false))
    }
    @Test fun unknownExistingIdentityAndUnresolvedConflictNeverOverwrite() {
        assertEquals(setOf("unknown_local_identity"), NotesReplicaPolicy.conflictFields(1, false, null, 0, false, false))
        assertEquals(setOf("unresolved_conflict"), NotesReplicaPolicy.conflictFields(7, false, lineage, 3, false, true))
        assertTrue(NotesReplicaPolicy.conflictFields(null, false, null, 0, false, false).isEmpty())
    }
    @Test fun tombstonesCannotResurrectAndMissingDeletesStayReviewable() {
        assertEquals(setOf("deleted"), NotesReplicaPolicy.conflictFields(7, true, lineage, 3, false, false))
        assertEquals(setOf("deleted"), NotesReplicaPolicy.conflictFields(null, false, null, 0, true, false))
        assertTrue(NotesReplicaPolicy.conflictFields(7, true, lineage, 3, true, false).isEmpty())
    }
}
