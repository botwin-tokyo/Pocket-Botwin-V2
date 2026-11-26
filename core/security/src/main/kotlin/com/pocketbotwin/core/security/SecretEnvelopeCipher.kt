package com.pocketbotwin.core.security

import com.pocketbotwin.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable internal data class SecretEnvelope(val version:Int=2,val binding:CredentialBinding,val nonce:String,val ciphertext:String)
/** Pure cryptographic envelope, separately testable from Android's nonexportable key provider. */
internal object SecretEnvelopeCipher {
    private val json=Json { encodeDefaults=true }
    fun seal(binding:CredentialBinding,plaintext:ByteArray,key:SecretKey):SecretEnvelope {
        require(plaintext.size in 1..16_384)
        require(binding.protocol.matches(Regex("[A-Za-z0-9._-]{1,100}")))
        require(EndpointPolicy.validate(binding.endpoint.origin+binding.endpoint.pathScope,binding.endpoint.remoteProfile).valueOrNull()==binding.endpoint)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key)
        cipher.updateAAD(json.encodeToString(binding).toByteArray())
        return SecretEnvelope(binding=binding,nonce=Base64.getEncoder().encodeToString(cipher.iv),ciphertext=Base64.getEncoder().encodeToString(cipher.doFinal(plaintext)))
    }
    fun open(envelope:SecretEnvelope,expected:CredentialBinding,key:SecretKey):ByteArray {
        require(envelope.version in 1..2 && envelope.binding==expected)
        val nonce=Base64.getDecoder().decode(envelope.nonce);val encrypted=Base64.getDecoder().decode(envelope.ciphertext)
        require(nonce.size==12 && encrypted.size in 17..16_400)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,nonce))
        cipher.updateAAD(json.encodeToString(expected).toByteArray())
        return cipher.doFinal(encrypted)
    }
}
