package com.pocketbotwin.app

import com.pocketbotwin.core.model.HeartRateSource
import kotlinx.coroutines.flow.StateFlow

interface HealthWakeScheduler {
    fun schedule(token:String,dueElapsed:Long,awakeFallback:Boolean=true,callback:()->Unit)
    fun cancel()
}

interface HealthRingTransport {
    val state:StateFlow<RingObserverState>
    val requests:HealthRequestCoordinator
    fun start(exactAddress:String,requestedSource:HeartRateSource=HeartRateSource.SAMSUNG_NOTIFICATION)
    fun stop(reason:String="Stopped by user")
}
