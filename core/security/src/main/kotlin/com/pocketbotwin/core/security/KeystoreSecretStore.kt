package com.pocketbotwin.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import com.pocketbotwin.core.contracts.SecretMaterial
import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Android Keystore AES-GCM protects secrets. Ordinary Room content is not thereby encrypted. */
class KeystoreSecretStore(context: Context) : SecretStore {
    private val directory=File(context.noBackupFilesDir,"bound_credentials").apply { mkdirs() }
    private val mutex=Mutex()
    private val consumers=ConcurrentHashMap<SecretRef,MutableSet<Job>>()
    private val json=Json { encodeDefaults=true }
    private val alias="pocketbotwin.credentials.v1"
    private fun file(ref: SecretRef): AtomicFile {
        val hash=MessageDigest.getInstance("SHA-256").digest(ref.value.toByteArray()).joinToString("") { "%02x".format(it) }
        return AtomicFile(File(directory,hash+".json"))
    }
    private fun key(ref:SecretRef,version:Int=2,create:Boolean=false):SecretKey {
        val keyAlias=if(version==1)alias else alias+"."+MessageDigest.getInstance("SHA-256").digest(ref.value.toByteArray()).joinToString(""){"%02x".format(it)}
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias,null) as? SecretKey)?.let { return it }
        check(create) { "Credential key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(keyAlias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).setKeySize(256).build())
        }.generateKey()
    }
    override suspend fun store(binding:CredentialBinding,material:SecretMaterial):Outcome<Unit> = operation("store") {
        val envelope=SecretEnvelopeCipher.seal(binding,material.bytes,key(binding.secretRef,create=true))
        val target=file(binding.secretRef); val stream=target.startWrite()
        try { stream.write(json.encodeToString(envelope).toByteArray());target.finishWrite(stream) }
        catch(e:Exception) { target.failWrite(stream);throw e }
        Outcome.Success(Unit)
    }
    override suspend fun read(binding:CredentialBinding):Outcome<SecretMaterial> {
        // Track the requesting operation, not the short-lived IO child. Deletion cancels queued use.
        currentCoroutineContext()[Job]?.let { job ->
            val set=consumers.getOrPut(binding.secretRef) { ConcurrentHashMap.newKeySet<Job>() }
            set.add(job);job.invokeOnCompletion { set.remove(job) }
        }
        return operation("read") {
        val target=file(binding.secretRef)
        require(target.baseFile.length() in 1..64_000)
        val envelope=json.decodeFromString<SecretEnvelope>(target.openRead().use { it.readBytes().toString(Charsets.UTF_8) })
        if(envelope.version !in 1..2 || envelope.binding!=binding) return@operation Outcome.Failure(AppError("security","read","BINDING_MISMATCH","Re-enter the credential for this exact connection",remediation=Remediation.REAUTHORIZE))
        Outcome.Success(SecretMaterial(SecretEnvelopeCipher.open(envelope,binding,key(binding.secretRef,envelope.version))))
    }
    }
    override suspend fun delete(ref:SecretRef):Outcome<Unit> {
        val current=currentCoroutineContext()[Job]
        consumers.remove(ref)?.filter { it!=current }?.forEach { it.cancel() }
        return operation("delete") {
        file(ref).delete()
        val keyAlias=alias+"."+MessageDigest.getInstance("SHA-256").digest(ref.value.toByteArray()).joinToString(""){"%02x".format(it)}
        KeyStore.getInstance("AndroidKeyStore").apply { load(null);deleteEntry(keyAlias) }
        Outcome.Success(Unit)
        }
    }

    private suspend fun <T> operation(name:String,block:()->Outcome<T>):Outcome<T> = withContext(Dispatchers.IO) {
        mutex.withLock { try { block() } catch(e:CancellationException) { throw e } catch(_:Exception) {
            Outcome.Failure(AppError("security",name,"KEY_UNAVAILABLE","Credential unavailable. Re-enter it; your local content is still intact.",remediation=Remediation.REAUTHORIZE))
        } }
    }
}
