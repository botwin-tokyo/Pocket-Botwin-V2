package com.pocketbotwin.feature.home

import com.pocketbotwin.core.model.RunState
import org.junit.Assert.*
import org.junit.Test

class RunPresentationTest {
    @Test fun everyC3StateHasAnExplicitHumanExplanation() {
        RunState.entries.forEach { assertTrue(runStateDescription(it).isNotBlank()) }
        assertTrue(runStateDescription(RunState.UNKNOWN_OUTCOME).contains("No automatic resend"))
        assertTrue(runStateDescription(RunState.STOP_REQUESTED).contains("not yet confirmed"))
    }
}
