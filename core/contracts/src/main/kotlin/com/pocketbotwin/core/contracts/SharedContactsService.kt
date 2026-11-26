package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.StateFlow

data class SharedContactsState(val configured: Boolean = false, val busy: Boolean = false,
    val catalog: SharedContactCatalog? = null, val draft: SharedContactDraft? = null,
    val draftSaved: Boolean = true, val cached: Boolean = true, val pending: ContactWrite? = null,
    val message: String? = null, val backupStatus: String? = null)
interface SharedContactsService {
    val state: StateFlow<SharedContactsState>
    suspend fun refresh(): Outcome<Unit>
    suspend fun open(id: String): Outcome<Unit>
    suspend fun newDraft(): Outcome<Unit>
    fun edit(values: SharedContactValues)
    suspend fun checkpoint(): Outcome<Unit>
    suspend fun discard(): Outcome<Unit>
    suspend fun save(): Outcome<Unit>
    suspend fun delete(): Outcome<Unit>
    suspend fun checkPending(): Outcome<Unit>
    suspend fun retryPending(): Outcome<Unit>
    suspend fun backupStatus(): Outcome<Unit>
    suspend fun retryBackup(): Outcome<Unit>
}
