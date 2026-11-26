package com.pocketbotwin.feature.contacts.domain

import com.pocketbotwin.core.model.*

/** Optional feature-owned recovery port; imported merges never change the device address book. */
interface ContactImportHistory {
    suspend fun saveReviewedImport(contact: Contact, expectedRevision: Long): WriteResult<Contact>
    suspend fun previousImport(id: RecordId): Contact?
    suspend fun restorePreviousImport(id: RecordId, expectedRevision: Long): WriteResult<Contact>
}
