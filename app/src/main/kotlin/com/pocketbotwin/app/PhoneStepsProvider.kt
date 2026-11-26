package com.pocketbotwin.app

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.fitness.FitnessLocal
import com.google.android.gms.fitness.LocalRecordingClient
import com.google.android.gms.fitness.data.LocalDataType
import com.google.android.gms.fitness.data.LocalField
import com.google.android.gms.fitness.request.LocalDataReadRequest
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface PhoneStepsProvider {
    fun available():Boolean
    suspend fun subscribe()
    suspend fun unsubscribe()
    suspend fun read(start:Long,end:Long):List<StepInterval>
}
class LocalPhoneStepsProvider(private val context:Context):PhoneStepsProvider {
    private val client by lazy {FitnessLocal.getLocalRecordingClient(context)}
    override fun available()=GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context,LocalRecordingClient.LOCAL_RECORDING_CLIENT_MIN_VERSION_CODE)==ConnectionResult.SUCCESS
    override suspend fun subscribe() {
        if(androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.ACTIVITY_RECOGNITION)!=android.content.pm.PackageManager.PERMISSION_GRANTED)throw SecurityException("Physical activity permission required")
        client.subscribe(LocalDataType.TYPE_STEP_COUNT_DELTA).stepAwait()
    }
    override suspend fun unsubscribe() {client.unsubscribe(LocalDataType.TYPE_STEP_COUNT_DELTA).stepAwait()}
    override suspend fun read(start:Long,end:Long):List<StepInterval> {
        val request=LocalDataReadRequest.Builder().aggregate(LocalDataType.TYPE_STEP_COUNT_DELTA)
            .bucketByTime(1,TimeUnit.HOURS).setTimeRange(start,end,TimeUnit.MILLISECONDS).build()
        val response=client.readData(request).stepAwait()
        return response.buckets.map {bucket->
            val a=maxOf(start,bucket.getStartTime(TimeUnit.MILLISECONDS))
            val z=minOf(end,bucket.getEndTime(TimeUnit.MILLISECONDS))
            val count=bucket.dataSets.flatMap {it.dataPoints}.fold(0L) {sum,point->
                require(point.dataType==LocalDataType.TYPE_STEP_COUNT_DELTA)
                val steps=point.getValue(LocalField.FIELD_STEPS).asInt().toLong()
                require(steps>=0);Math.addExact(sum,steps)
            }
            StepInterval(a,z,count)
        }
    }
}
private suspend fun <T> Task<T>.stepAwait():T = withTimeout(30_000) {
    suspendCancellableCoroutine {c->
        addOnSuccessListener {if(c.isActive)c.resume(it)}
        addOnFailureListener {if(c.isActive)c.resumeWithException(it)}
        addOnCanceledListener {c.cancel()}
    }
}
