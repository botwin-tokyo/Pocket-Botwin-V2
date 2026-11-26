package com.pocketbotwin.app

import com.pocketbotwin.core.model.*
import com.pocketbotwin.runtime.sync.SyncAuthorization
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class DeferredSyncConsentPolicyTest {
    private val config = SyncStoredConfiguration(endpoint = "https://sync.example.test", destinationId = ConnectionId("destination"), deviceId = DeviceId("device"), secretRef = SecretRef("bound-secret"), authorization = SyncAuthorization(ConnectionId("destination"), setOf(SyncCollection.NOTES), 1000))
    private fun permit() = DeferredSyncPermit(jobId = "11111111-1111-4111-8111-111111111111", configurationFingerprint = DeferredSyncConsentPolicy.fingerprint(config), approvedAtEpochMillis = 1000, expiresAtEpochMillis = 1000 + DeferredSyncConsentPolicy.MAX_LIFETIME_MILLIS)

    @Test fun exactFrozenConfigurationIsRequired() {
        assertTrue(DeferredSyncConsentPolicy.mayRun(permit(), config, 1001))
        assertFalse(DeferredSyncConsentPolicy.mayRun(permit(), config.copy(endpoint = "https://other.example.test"), 1001))
        assertFalse(DeferredSyncConsentPolicy.mayRun(permit(), config.copy(secretRef = SecretRef("rotated-secret")), 1001))
        assertFalse(DeferredSyncConsentPolicy.mayRun(permit(), config.copy(authorization = config.authorization!!.copy(collections = setOf(SyncCollection.CONTACTS))), 1001))
        assertFalse(DeferredSyncConsentPolicy.mayRun(permit(), config.copy(authorization = null), 1001))
    }

    @Test fun expiredConsumedCancelledAndExhaustedPermitsFailClosed() {
        val value = permit()
        assertFalse(DeferredSyncConsentPolicy.mayRun(value, config, value.expiresAtEpochMillis))
        assertFalse(DeferredSyncConsentPolicy.mayRun(value, config, 999))
        assertFalse(DeferredSyncConsentPolicy.mayRun(value.copy(phase = DeferredSyncPhase.FINISHED), config, 1001))
        assertFalse(DeferredSyncConsentPolicy.mayRun(value.copy(phase = DeferredSyncPhase.CANCELLED), config, 1001))
        assertFalse(DeferredSyncConsentPolicy.mayRun(value.copy(attempts = 4), config, 1001))
        assertFalse(DeferredSyncConsentPolicy.mayRun(value.copy(expiresAtEpochMillis = Long.MAX_VALUE), config, 1001))
    }

    @Test fun singleUsePermitReopensAndCannotMutateAnotherJob() {
        val file = Files.createTempDirectory("deferred-consent-test").resolve("permit.json").toFile()
        val store = FileDeferredSyncPermitStore(file)
        store.write(permit())
        assertEquals(permit(), FileDeferredSyncPermitStore(file).read())
        assertNull(store.update("different-id") { it.copy(phase = DeferredSyncPhase.RUNNING) })
        store.update(permit().jobId) { it.copy(phase = DeferredSyncPhase.CANCELLED) }
        assertEquals(DeferredSyncPhase.CANCELLED, FileDeferredSyncPermitStore(file).read()!!.phase)
        assertFalse(file.readText().contains(config.secretRef.value))
        assertFalse(file.readText().contains(config.endpoint))
    }
}
