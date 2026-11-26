package com.pocketbotwin.feature.home

import com.pocketbotwin.core.model.RunState

fun runStateDescription(state: RunState): String = when (state) {
    RunState.DRAFT -> "Saved locally. Nothing has been sent."
    RunState.SUBMITTING -> "Your message is saved. Waiting for the server to acknowledge this turn."
    RunState.ACCEPTED -> "The server accepted this turn. Waiting for a response."
    RunState.STREAMING -> "Receiving the response. Text already received is saved locally."
    RunState.AWAITING_APPROVAL -> "Review the exact request below before deciding."
    RunState.RECONNECTING -> "Live updates paused. Check the existing run to retrieve its outcome."
    RunState.COMPLETED -> "This run completed."
    RunState.STOP_REQUESTED -> "Stop was requested. The server has not yet confirmed that the run stopped."
    RunState.STOPPED -> "The server confirmed this run stopped. Any partial response is retained."
    RunState.INTERRUPTED -> "This run was interrupted. Its saved response is retained."
    RunState.FAILED -> "This run failed. Your message and partial response are retained."
    RunState.UNKNOWN_OUTCOME -> "The server may have accepted this turn. Check its status before starting anything again. No automatic resend will occur."
}

