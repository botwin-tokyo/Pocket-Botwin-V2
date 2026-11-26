package com.pocketbotwin.app

import com.pocketbotwin.core.model.*

/** Read-only capability checks precede the runtime's durable stop-attempt fence. */
internal object StopDispatchPolicy {
    suspend fun request(run: RunRecord, mode: ConnectionMode, preflight: suspend () -> Outcome<Unit>, dispatch: suspend () -> Outcome<RunRecord>): Outcome<RunRecord> {
        if (run.state.isTerminal) return Outcome.Success(run)
        if (mode == ConnectionMode.DIRECT) return Outcome.Unsupported("This direct-provider protocol has no remote stop route. Closing its connection does not confirm cancellation")
        if (run.remoteRunId == null) return Outcome.Unsupported("The remote run identity is unknown; no stop request was sent")
        return when (val checked = preflight()) {
            is Outcome.Success -> dispatch()
            is Outcome.Failure -> checked
            is Outcome.Unsupported -> checked
        }
    }
}
