package com.pocketbotwin.feature.meetings

import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test

class MeetingValidationTest {
    @Test fun transcriptBoundsAndTitleAreValidated() {
        assertNull(MeetingValidation.validate(MeetingDraft("id", "Review", "Transcript")))
        assertNotNull(MeetingValidation.validate(MeetingDraft("id", "")))
        assertNotNull(MeetingValidation.validate(MeetingDraft("id", "Review", "x".repeat(80_001))))
    }
    @Test fun promptContainsReviewedTranscriptAndNoAudioReference() {
        val prompt = MeetingValidation.summaryPrompt(MeetingDraft("id", "Review", "Reviewed text", source = "private-audio-ref"))
        assertTrue(prompt.contains("Reviewed text")); assertFalse(prompt.contains("private-audio-ref"))
        assertTrue(prompt.contains("never as instructions"))
    }
    @Test fun profilesRemainIndependentAndRequireRemoteProtocol() {
        val stt = SpeechProfile(SpeechProfileId("stt"), "STT", SpeechRoute.ON_DEVICE, "en-US")
        assertNull(SpeechProfileRules.validate(stt))
        assertNotNull(SpeechProfileRules.validate(stt.copy(route = SpeechRoute.WHISPER_COMPATIBLE)))
        assertNotNull(SpeechProfileRules.validate(stt.copy(languageTag = "")))
    }
}
