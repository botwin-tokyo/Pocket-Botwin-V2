package com.pocketbotwin.runtime.chat

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** The only service that may POST a new run. It requires an already-durable explicit-send record. */
internal class RunSubmissionService(private val store:ChatStore) {
    suspend fun submit(gateway:AiGateway,turn:SubmitTurn,pending:RunRecord):Outcome<RunRecord> {
        val durable=store.getRun(turn.requestId)
        if(durable!=pending || !pending.submissionAttempted || pending.state!=RunState.SUBMITTING)
            return Outcome.Failure(AppError("chat","submit","SUBMISSION_STATE","The explicit send was not durably prepared"))
        return gateway.submit(turn,pending)
    }
}
/** Read-only recovery; this type has no submission callback. */
internal class RunReconciler(private val read:suspend (RunRecord)->Outcome<RunRecord>,private val commit:suspend (RunRecord,RunRecord)->Outcome<RunRecord>) {
    suspend fun reconcile(current:RunRecord):Outcome<RunRecord> = try {
        when(val result=read(current)) { is Outcome.Success->commit(current,result.value);else->result }
    } catch(cancelled:CancellationException) {throw cancelled}
      catch(_:Exception) { Outcome.Failure(AppError("chat","reconcile","READ_FAILED","Could not check this run. Its saved partial response is retained.",retryable=true,requestId=current.requestId,remediation=Remediation.RETRY_SAFE_READ)) }
}
/** Foreground observation lifetime is disposable. Every retry is a safe read of existing identity. */
class RunObservationService(
    private val current:suspend ()->RunRecord?,
    private val events:(RunRecord)->Flow<RunEvent>,
    private val accept:suspend (RunEvent)->Unit,
    private val reconcile:suspend ()->Outcome<RunRecord>,
    private val pause:suspend (Long)->Unit={ delay(it) },
    private val submissionInFlight:()->Boolean={false},
) {
    suspend fun observe() {
        var failures=0
        while(currentCoroutineContext().isActive) {
            val run=current() ?: return
            if(run.state.isTerminal || !run.submissionAttempted || run.activeSlotReleased)return
            if(run.remoteRunId==null) {
                // Wait for this process's explicit Send to bind the remote identity. This is
                // a local observation delay, never another POST or a guessed remote outcome.
                if(submissionInFlight()) { pause(250);continue }
                val recovered=reconcile()
                // The acknowledgement can be persisted between our snapshot and the marker
                // check. Continue with its bound identity rather than abandoning observation.
                if(recovered is Outcome.Success && recovered.value.remoteRunId!=null && !recovered.value.state.isTerminal && recovered.value.state!=RunState.UNKNOWN_OUTCOME)continue
                return
            }
            try {
                events(run).takeWhile { event->
                    accept(event)
                    current()?.state?.isTerminal!=true
                }.collect()
            } catch(cancelled:CancellationException) {throw cancelled}
              catch(_:Exception) { failures++ }
            if(current()?.state?.isTerminal==true)return
            when(val result=reconcile()) {
                is Outcome.Success->{if(result.value.state.isTerminal || result.value.state==RunState.UNKNOWN_OUTCOME)return;failures=0}
                is Outcome.Unsupported->return
                is Outcome.Failure->{
                    if(result.error.code in setOf("AUTH_REJECTED","KEY_UNAVAILABLE","CREDENTIAL_SCOPE","TLS_FAILURE","PROFILE_MISMATCH","RUN_EXPIRED","RUN_NOT_FOUND","REMOTE_NOT_FOUND","IDENTITY_MISMATCH","KEY_REQUIRED","PROFILE_SCOPE"))return
                    failures++
                }
            }
            // Bounded exponential delay; no socket or worker keeps the application alive.
            pause((1000L shl failures.coerceIn(0,5)).coerceAtMost(30_000L))
        }
    }
}
