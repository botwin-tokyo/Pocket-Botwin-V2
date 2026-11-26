package com.pocketbotwin.feature.lists.data

import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test

class ListsReplicaPolicyTest {
    private val lineage = ReplicaLineage(RecordRef(RecordKind.TASK_LIST, RecordId("record")), remoteRevision = 3, localRevision = 7)
    @Test fun remoteAndLocalRevisionsRemainIndependent() {
        assertTrue(ListsReplicaPolicy.conflictFields(7, false, lineage, 3, false, false).isEmpty())
        assertEquals(setOf("revision"), ListsReplicaPolicy.conflictFields(8, false, lineage, 3, false, false))
        assertEquals(setOf("revision"), ListsReplicaPolicy.conflictFields(7, false, lineage, 7, false, false))
    }
    @Test fun unknownExistingIdentityAndUnresolvedConflictNeverOverwrite() {
        assertEquals(setOf("unknown_local_identity"), ListsReplicaPolicy.conflictFields(1, false, null, 0, false, false))
        assertEquals(setOf("unresolved_conflict"), ListsReplicaPolicy.conflictFields(7, false, lineage, 3, false, true))
        assertTrue(ListsReplicaPolicy.conflictFields(null, false, null, 0, false, false).isEmpty())
    }
    @Test fun tombstonesCannotResurrectAndMissingDeletesStayReviewable() {
        assertEquals(setOf("deleted"), ListsReplicaPolicy.conflictFields(7, true, lineage, 3, false, false))
        assertEquals(setOf("deleted"), ListsReplicaPolicy.conflictFields(null, false, null, 0, true, false))
        assertTrue(ListsReplicaPolicy.conflictFields(7, true, lineage, 3, true, false).isEmpty())
    }
}
