package com.pocketbotwin.app

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@Serializable enum class DeferredSyncPhase { WAITING, RUNNING, FINISHED, FAILED, CANCELLED }
@Serializable data class DeferredSyncPermit(
    val schemaVersion: Int = 1,
    val jobId: String,
    val configurationFingerprint: String,
    val approvedAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
    val attempts: Int = 0,
    val phase: DeferredSyncPhase = DeferredSyncPhase.WAITING,
) {
    val terminal: Boolean get() = phase in setOf(DeferredSyncPhase.FINISHED, DeferredSyncPhase.FAILED, DeferredSyncPhase.CANCELLED)
}
enum class DeferredSyncOutcome { FINISHED, RETRY, FAILED, CANCELLED }

/** Pure consent check shared by worker and tests. No credential material is part of WorkData. */
object DeferredSyncConsentPolicy {
    private val json = Json { encodeDefaults = true }
    const val MAX_ATTEMPTS = 4
    const val MAX_PASS_MILLIS = 120_000L
    const val MAX_LIFETIME_MILLIS = 24L * 60 * 60 * 1000
    fun fingerprint(configuration: SyncStoredConfiguration): String = MessageDigest.getInstance("SHA-256")
        .digest(json.encodeToString(configuration).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    fun mayRun(permit: DeferredSyncPermit, configuration: SyncStoredConfiguration, now: Long): Boolean =
        permit.schemaVersion == 1 && !permit.terminal && permit.attempts in 0 until MAX_ATTEMPTS &&
            permit.approvedAtEpochMillis > 0 && now >= permit.approvedAtEpochMillis && now < permit.expiresAtEpochMillis &&
            permit.expiresAtEpochMillis - permit.approvedAtEpochMillis <= MAX_LIFETIME_MILLIS &&
            configuration.authorization?.let { authorization -> authorization.destinationId == configuration.destinationId && authorization.collections.isNotEmpty() && authorization.collections.all { authorization.permits(it, true) || authorization.permits(it, false) } } == true &&
            permit.configurationFingerprint == fingerprint(configuration)
}

/** One private durable single-use permit. It contains only IDs/fingerprint/consent time, no bearer. */
class FileDeferredSyncPermitStore(private val file: File) {
    private val lock = locks.computeIfAbsent(file.absoluteFile.normalize().path) { Any() }
    private val json = Json { encodeDefaults = true }
    fun read(): DeferredSyncPermit? = synchronized(lock) {
        if (!file.exists()) null else {
            require(file.length() <= 16_384)
            json.decodeFromString<DeferredSyncPermit>(file.readText()).also { require(it.schemaVersion == 1) }
        }
    }
    fun write(value: DeferredSyncPermit) = synchronized(lock) {
        val parent = requireNotNull(file.absoluteFile.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        val temp = File.createTempFile("deferred-sync-", ".pending", parent)
        try {
            FileOutputStream(temp).use { it.write(json.encodeToString(value).toByteArray()); it.fd.sync() }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally { temp.delete() }
        Unit
    }
    fun update(jobId: String, transform: (DeferredSyncPermit) -> DeferredSyncPermit): DeferredSyncPermit? = synchronized(lock) {
        val old = read() ?: return@synchronized null
        if (old.jobId != jobId) return@synchronized null
        transform(old).also { require(it.jobId == jobId); write(it) }
    }
    companion object { private val locks = ConcurrentHashMap<String, Any>() }
}

interface DeferredSyncScheduler {
    suspend fun enqueue(jobId: String)
    fun cancel()
}
class WorkManagerDeferredSyncScheduler(context: Context) : DeferredSyncScheduler {
    private val context = context.applicationContext
    override suspend fun enqueue(jobId: String) = withContext(Dispatchers.IO) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
        val request = OneTimeWorkRequestBuilder<DeferredSyncWorker>()
            .setInputData(workDataOf(DeferredSyncWorker.PERMIT_ID to jobId))
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(UNIQUE_NAME)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.REPLACE, request).result.get(10, TimeUnit.SECONDS)
        Unit
    }
    override fun cancel() { WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME) }
    companion object { const val UNIQUE_NAME = "pocket-explicit-deferred-sync-once" }
}

/** Only a previously persisted, fingerprint-matching, unexpired one-time permit can run. */
class DeferredSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(PERMIT_ID) ?: return Result.failure()
        if (!id.matches(Regex("[a-f0-9-]{36}"))) return Result.failure()
        val controller = (applicationContext as? PocketApplication)?.root?.sync ?: return Result.failure()
        if (runAttemptCount >= DeferredSyncConsentPolicy.MAX_ATTEMPTS) {
            controller.recordDeferredWorkerExhausted(id)
            return Result.failure()
        }
        suspend fun retryOrFinish(): Result = if (runAttemptCount + 1 < DeferredSyncConsentPolicy.MAX_ATTEMPTS) Result.retry() else {
            controller.recordDeferredWorkerExhausted(id)
            Result.failure()
        }
        return try {
            when (withTimeout(DeferredSyncConsentPolicy.MAX_PASS_MILLIS) { controller.runApprovedDeferredPass(id) }) {
                DeferredSyncOutcome.FINISHED, DeferredSyncOutcome.CANCELLED -> Result.success()
                DeferredSyncOutcome.RETRY -> retryOrFinish()
                DeferredSyncOutcome.FAILED -> Result.failure()
            }
        } catch (_: TimeoutCancellationException) { retryOrFinish() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { Result.failure() }
    }
    companion object { const val PERMIT_ID = "approvedSyncPermitId" }
}
