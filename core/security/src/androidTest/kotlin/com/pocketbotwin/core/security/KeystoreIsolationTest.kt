package com.pocketbotwin.core.security
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.contracts.SecretMaterial
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
@RunWith(AndroidJUnit4::class)
class KeystoreIsolationTest {
    @Test fun independentBindingsDeleteAndChangedHostFailClosed()=runBlocking {
        val store=KeystoreSecretStore(ApplicationProvider.getApplicationContext<Context>())
        val a=CredentialBinding(SecretRef(UUID.randomUUID().toString()),"hermes-v1",EndpointIdentity("https://example.test","/api","one"))
        val b=CredentialBinding(SecretRef(UUID.randomUUID().toString()),"openai-audio-v1",EndpointIdentity("https://speech.test","/v1"))
        try {
            assertTrue(SecretMaterial("fake-test-value".toByteArray()).use { store.store(a,it) } is Outcome.Success)
            assertTrue(SecretMaterial("independent-test-value".toByteArray()).use { store.store(b,it) } is Outcome.Success)
            assertTrue(store.read(a.copy(endpoint=a.endpoint.copy(origin="https://wrong.test"))) is Outcome.Failure)
            val first=store.read(a) as Outcome.Success
            first.value.use { assertEquals("fake-test-value",String(it.bytes)) }
            assertTrue(store.delete(a.secretRef) is Outcome.Success)
            assertTrue(store.read(a) is Outcome.Failure)
            val second=store.read(b) as Outcome.Success
            second.value.use { assertEquals("independent-test-value",String(it.bytes)) }
        } finally { store.delete(a.secretRef);store.delete(b.secretRef) }
    }
}
