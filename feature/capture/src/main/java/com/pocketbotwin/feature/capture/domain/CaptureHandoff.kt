package com.pocketbotwin.feature.capture.domain

import com.pocketbotwin.core.model.Outcome

/** The receiving Home store commits draft + selection receipt before acknowledging this handoff. */
object CaptureHandoff {
    suspend fun transfer(
        draft: CaptureDraft,
        destination: CaptureDestination,
        nowEpochMillis: Long,
        persistReview: suspend (CaptureDraft) -> Unit,
        insertIntoHome: suspend (ReviewedCapture) -> Outcome<Unit>,
    ): Outcome<CaptureDraft> {
        val reviewed = when (val result = CaptureSelection.review(draft, destination, nowEpochMillis)) {
            is Outcome.Success -> result.value
            is Outcome.Failure -> return result
            is Outcome.Unsupported -> return result
        }
        persistReview(draft)
        when (val result = insertIntoHome(reviewed)) {
            is Outcome.Success -> Unit
            is Outcome.Failure -> return result
            is Outcome.Unsupported -> return result
        }
        val acknowledged = draft.copy(attachedSelectionId = reviewed.selectionId)
        persistReview(acknowledged)
        return Outcome.Success(acknowledged)
    }
}
