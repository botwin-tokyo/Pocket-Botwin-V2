package com.pocketbotwin.feature.contacts.data

import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test

class ContactsReplicaPolicyTest {
    private val lineage = ReplicaLineage(RecordRef(RecordKind.CONTACT, RecordId("record")), remoteRevision = 3, localRevision = 7)
    @Test fun remoteAndLocalRevisionsRemainIndependent() {
        assertTrue(ContactsReplicaPolicy.conflictFields(7, false, lineage, 3, false, false).isEmpty())
        assertEquals(setOf("revision"), ContactsReplicaPolicy.conflictFields(8, false, lineage, 3, false, false))
        assertEquals(setOf("revision"), ContactsReplicaPolicy.conflictFields(7, false, lineage, 7, false, false))
    }
    @Test fun unknownExistingIdentityAndUnresolvedConflictNeverOverwrite() {
        assertEquals(setOf("unknown_local_identity"), ContactsReplicaPolicy.conflictFields(1, false, null, 0, false, false))
        assertEquals(setOf("unresolved_conflict"), ContactsReplicaPolicy.conflictFields(7, false, lineage, 3, false, true))
        assertTrue(ContactsReplicaPolicy.conflictFields(null, false, null, 0, false, false).isEmpty())
    }
    @Test fun tombstonesCannotResurrectAndMissingDeletesStayReviewable() {
        assertEquals(setOf("deleted"), ContactsReplicaPolicy.conflictFields(7, true, lineage, 3, false, false))
        assertEquals(setOf("deleted"), ContactsReplicaPolicy.conflictFields(null, false, null, 0, true, false))
        assertTrue(ContactsReplicaPolicy.conflictFields(7, true, lineage, 3, true, false).isEmpty())
    }
}
