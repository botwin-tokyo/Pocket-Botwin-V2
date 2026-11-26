package com.pocketbotwin.core.contracts
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.StateFlow
interface BreathingRepository {
    val sessions:StateFlow<List<BreathSummary>>
    val notes:StateFlow<List<BreathNote>>
    val reminders:StateFlow<List<BreathReminder>>
    suspend fun load()
    suspend fun get(id:String):BreathSession?
    suspend fun save(session:BreathSession)
    suspend fun updateContext(id:String,notes:String,tags:List<String>,title:String?=null)
    suspend fun updateTrialNote(id:String,trialId:String,notes:String)
    suspend fun importSessions(sessions:List<BreathSession>):Int
    suspend fun delete(id:String)
    suspend fun note(note:BreathNote)
    suspend fun deleteNote(id:String)
    suspend fun reminder(rule:BreathReminder)
    suspend fun deleteReminder(id:String)
}
