package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow

interface SleepRepository {
    fun observeSleep(limit: Int = 200): Flow<List<SavedSleep>>
    /** Complete range by wake instant, bounded to 32 days; excludes raw payloads. */
    fun observeSleepRange(startInclusive: Long, endExclusive: Long): Flow<List<SavedSleep>>
    suspend fun importSleep(records: List<SleepRecord>): SleepImportReport
    suspend fun deleteSleep(id: String)
    suspend fun exportSleep(start: Long, end: Long, csv: Boolean, write: suspend (String) -> Unit)
}
