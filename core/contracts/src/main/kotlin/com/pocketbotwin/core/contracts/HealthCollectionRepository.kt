package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow

interface HealthCollectionRepository {
    suspend fun saveRun(run:HealthRun)
    suspend fun getRun(id:String):HealthRun?
    suspend fun claimAttempt(attempt:HealthAttempt):Boolean
    suspend fun beginAttempt(id:String,session:Long,wall:Long,elapsed:Long):Boolean
    suspend fun finishAttempt(id:String,outcome:HealthAttemptOutcome,wall:Long,reason:String,reading:HealthEvent?=null):Boolean
    suspend fun getAttempt(id:String):HealthAttempt?
    fun observeAttempts(start:Long,end:Long):Flow<List<HealthAttempt>>
    fun observeRuns():Flow<List<HealthRun>>
}
