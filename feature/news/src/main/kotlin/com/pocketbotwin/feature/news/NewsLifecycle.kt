package com.pocketbotwin.feature.news

import android.content.*
import android.net.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pocketbotwin.core.contracts.NewsRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.time.ZonedDateTime
import java.time.Duration

/** Only active while News is visible and resumed. A local timer wakes once at the next 9 AM. */
@Composable internal fun NewsLifecycle(repository:NewsRepository) {
    val context=LocalContext.current.applicationContext;val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(repository,lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val signals=Channel<Unit>(Channel.CONFLATED)
            val manager=context.getSystemService(ConnectivityManager::class.java)
            var validated=false
            val callback=object:ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network:Network,caps:NetworkCapabilities) {
                    val next=caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if(next && !validated)signals.trySend(Unit)
                    validated=next
                }
                override fun onLost(network:Network){validated=false}
            }
            var boundary:Job?=null
            fun scheduleBoundary() {
                boundary?.cancel()
                boundary=launch {
                    while(isActive) {
                        val now=ZonedDateTime.now();var next=now.toLocalDate().atTime(9,0).atZone(now.zone)
                        if(!next.isAfter(now))next=now.toLocalDate().plusDays(1).atTime(9,0).atZone(now.zone)
                        delay(Duration.between(now,next).toMillis().coerceAtLeast(1000));signals.send(Unit)
                    }
                }
            }
            val receiver=object:BroadcastReceiver(){override fun onReceive(c:Context?,i:Intent?){signals.trySend(Unit);scheduleBoundary()}}
            ContextCompat.registerReceiver(context,receiver,IntentFilter().apply {addAction(Intent.ACTION_TIME_CHANGED);addAction(Intent.ACTION_TIMEZONE_CHANGED);addAction(Intent.ACTION_DATE_CHANGED)},ContextCompat.RECEIVER_NOT_EXPORTED)
            manager.registerDefaultNetworkCallback(callback);scheduleBoundary();signals.trySend(Unit)
            try {for(signal in signals)repository.checkLatest()}
            finally {boundary?.cancel();signals.close();manager.unregisterNetworkCallback(callback);context.unregisterReceiver(receiver)}
        }
    }
}
