package com.pocketbotwin.app
import android.app.Application
/** App-scoped ownership avoids duplicate DataStore instances after Activity recreation. */
class PocketApplication:Application(), com.pocketbotwin.core.contracts.LiveTranscriptionHost {
    override suspend fun openLiveTranscription(profile: com.pocketbotwin.core.model.SpeechProfile, onText: suspend (String) -> Unit) = root.speech.openStream(profile, onText)
    val root by lazy { AppCompositionRoot(this) }
    override fun onCreate(){super.onCreate();HealthServerSchedule.restore(this)
        com.pocketbotwin.feature.meetings.MeetingAudioRetentionWorker.restore(this)}
}
