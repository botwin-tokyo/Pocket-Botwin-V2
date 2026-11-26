package com.pocketbotwin.feature.calendar.data

import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test

class CalendarReplicaPolicyTest {
    private val lineage = ReplicaLineage(RecordRef(RecordKind.CALENDAR_EVENT, RecordId("record")), remoteRevision = 3, localRevision = 7)
    @Test fun remoteAndLocalRevisionsRemainIndependent() {
        assertTrue(CalendarReplicaPolicy.conflictFields(7, false, lineage, 3, false, false).isEmpty())
        assertEquals(setOf("revision"), CalendarReplicaPolicy.conflictFields(8, false, lineage, 3, false, false))
        assertEquals(setOf("revision"), CalendarReplicaPolicy.conflictFields(7, false, lineage, 7, false, false))
    }
    @Test fun unknownExistingIdentityAndUnresolvedConflictNeverOverwrite() {
        assertEquals(setOf("unknown_local_identity"), CalendarReplicaPolicy.conflictFields(1, false, null, 0, false, false))
        assertEquals(setOf("unresolved_conflict"), CalendarReplicaPolicy.conflictFields(7, false, lineage, 3, false, true))
        assertTrue(CalendarReplicaPolicy.conflictFields(null, false, null, 0, false, false).isEmpty())
    }
    @Test fun tombstonesCannotResurrectAndMissingDeletesStayReviewable() {
        assertEquals(setOf("deleted"), CalendarReplicaPolicy.conflictFields(7, true, lineage, 3, false, false))
        assertEquals(setOf("deleted"), CalendarReplicaPolicy.conflictFields(null, false, null, 0, true, false))
        assertTrue(CalendarReplicaPolicy.conflictFields(7, true, lineage, 3, true, false).isEmpty())
    }
}
