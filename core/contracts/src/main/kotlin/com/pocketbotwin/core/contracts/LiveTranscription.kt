package com.pocketbotwin.core.contracts
import com.pocketbotwin.core.model.SpeechProfile
interface LiveTranscriptionSession {
    suspend fun sendPcm(bytes: ByteArray)
    suspend fun finish()
    fun close()
}
interface LiveTranscriptionHost {
    suspend fun openLiveTranscription(profile: SpeechProfile, onText: suspend (String) -> Unit): LiveTranscriptionSession
}
