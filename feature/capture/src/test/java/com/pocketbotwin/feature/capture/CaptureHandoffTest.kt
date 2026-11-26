package com.pocketbotwin.feature.capture

import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.capture.domain.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CaptureHandoffTest {
    private val draft = CaptureDraft("operation", reviewedText = "Reviewed text", includeText = true)
    @Test fun captureAcknowledgesOnlyAfterDurableHomeSuccess() = runTest {
        val homeAck = CompletableDeferred<Outcome<Unit>>()
        val saved = mutableListOf<CaptureDraft>()
        val transfer = async { CaptureHandoff.transfer(draft, CaptureDestination.LocalDraft, 1, { saved += it }, { homeAck.await() }) }
        runCurrent()
        assertEquals(1, saved.size); assertNull(saved.last().attachedSelectionId)
        assertFalse(transfer.isCompleted)
        homeAck.complete(Outcome.Success(Unit)); runCurrent()
        assertTrue(transfer.await() is Outcome.Success)
        assertEquals(2, saved.size); assertNotNull(saved.last().attachedSelectionId)
    }
    @Test fun failedHomeSaveKeepsCaptureRetryable() = runTest {
        val saved = mutableListOf<CaptureDraft>()
        val result = CaptureHandoff.transfer(draft, CaptureDestination.LocalDraft, 1, { saved += it }, {
            Outcome.Failure(AppError("home", "draft", "STORAGE_FULL", "Draft was not saved."))
        })
        assertTrue(result is Outcome.Failure); assertEquals(listOf(draft), saved)
        assertNull(saved.last().attachedSelectionId)
    }
    @Test fun cancellationBeforeHomeAckKeepsCaptureRetryable() = runTest {
        val gate = CompletableDeferred<Outcome<Unit>>(); val saved = mutableListOf<CaptureDraft>()
        val transfer = async { CaptureHandoff.transfer(draft, CaptureDestination.LocalDraft, 1, { saved += it }, { gate.await() }) }
        runCurrent(); transfer.cancel(); runCurrent()
        assertTrue(transfer.isCancelled); assertEquals(listOf(draft), saved)
    }
    @Test fun retryAfterMissingCaptureAckReusesReceivingReceiptIdentity() = runTest {
        val committed = mutableSetOf<String>(); var actualWrites = 0; var failAck = true
        suspend fun insert(review: ReviewedCapture): Outcome<Unit> {
            if (committed.add(review.selectionId)) actualWrites++
            return Outcome.Success(Unit)
        }
        try {
            CaptureHandoff.transfer(draft, CaptureDestination.LocalDraft, 1, {
                if (it.attachedSelectionId != null && failAck) throw java.io.IOException("Simulated capture ack failure")
            }, ::insert)
            fail("Expected interrupted acknowledgement")
        } catch (_: java.io.IOException) { }
        failAck = false
        val result = CaptureHandoff.transfer(draft, CaptureDestination.LocalDraft, 2, {}, ::insert)
        assertTrue(result is Outcome.Success); assertEquals(1, actualWrites)
    }
}
