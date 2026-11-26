package com.pocketbotwin.core.security
import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.KeyGenerator
class SecretEnvelopeCipherTest {
    private fun key()=KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val binding=CredentialBinding(SecretRef("test-ref"),"hermes-v1",EndpointIdentity("https://example.test","/api","personal"))
    @Test fun `random nonce authenticated envelope decrypts only under its key`() {
        val k=key();val first=SecretEnvelopeCipher.seal(binding,"test-key-value".toByteArray(),k)
        val second=SecretEnvelopeCipher.seal(binding,"test-key-value".toByteArray(),k)
        assertNotEquals(first.nonce,second.nonce);assertNotEquals(first.ciphertext,second.ciphertext)
        assertEquals("test-key-value",String(SecretEnvelopeCipher.open(first,binding,k)))
        assertTrue(runCatching { SecretEnvelopeCipher.open(first,binding,key()) }.isFailure)
    }
    @Test fun `binding protocol host path profile and ref are authenticated`() {
        val k=key();val encrypted=SecretEnvelopeCipher.seal(binding,byteArrayOf(1),k)
        listOf(binding.copy(protocol="tts"),binding.copy(secretRef=SecretRef("other")),binding.copy(endpoint=binding.endpoint.copy(origin="https://other.test")),binding.copy(endpoint=binding.endpoint.copy(pathScope="/other")),binding.copy(endpoint=binding.endpoint.copy(remoteProfile="other"))).forEach {
            assertTrue(runCatching { SecretEnvelopeCipher.open(encrypted,it,k) }.isFailure)
            assertTrue(runCatching { SecretEnvelopeCipher.open(encrypted.copy(binding=it),it,k) }.isFailure)
        }
    }
    @Test fun `tamper malformed ciphertext and oversized input fail closed`() {
        val k=key();val encrypted=SecretEnvelopeCipher.seal(binding,byteArrayOf(1),k)
        listOf(encrypted.copy(version=99),encrypted.copy(nonce="AA=="),encrypted.copy(ciphertext=""),encrypted.copy(ciphertext="invalid-base64"),encrypted.copy(ciphertext=(if(encrypted.ciphertext.startsWith("A")) "B" else "A")+encrypted.ciphertext.drop(1))).forEach { assertTrue(runCatching { SecretEnvelopeCipher.open(it,binding,k) }.isFailure) }
        assertTrue(runCatching { SecretEnvelopeCipher.seal(binding,ByteArray(16_385),k) }.isFailure)
        assertTrue(runCatching { SecretEnvelopeCipher.seal(binding,ByteArray(0),k) }.isFailure)
    }
}
