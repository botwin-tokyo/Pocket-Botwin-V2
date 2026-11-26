package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow

interface HealthRepository {
    suspend fun initialize()
    suspend fun append(event: HealthEvent): Boolean
    fun observeDay(startInclusive: Long, endExclusive: Long, limit: Int = 500): Flow<HealthDay>
    suspend fun importObserver(bytes: ByteArray): HealthImportResult
    suspend fun importArchive(bytes: ByteArray): HealthImportResult
    suspend fun export(startInclusive: Long, endExclusive: Long, csv: Boolean, zoneId: String, write: (String) -> Unit)
    suspend fun deleteSamples(startInclusive: Long, endExclusive: Long): Int
    suspend fun trimRaw(now: Long)
}
