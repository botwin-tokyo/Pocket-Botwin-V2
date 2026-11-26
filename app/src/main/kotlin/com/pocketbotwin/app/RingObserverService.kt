package com.pocketbotwin.app

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import com.pocketbotwin.core.model.HeartRateSource

/** Continuous collection retains user intent across process death; Pause/Stop revoke it. */
class RingObserverService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val controller get() = (application as PocketApplication).root.ringObserver
    private val schedule get() = (application as PocketApplication).root.healthSchedule
    private var started = false
    private val awakeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT)
                (application as PocketApplication).root.sleepSync.awakeOpportunity()
        }
    }
    override fun onBind(intent: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(this, awakeReceiver, android.content.IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Ring observer", NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {schedule.stop();controller.stop();return START_NOT_STICKY}
        if (intent?.action == PAUSE) {schedule.pause();return START_NOT_STICKY}
        val supplied = intent?.getStringExtra("ticket")
        val desired=RingCollectionIntent(this)
        val grant = synchronized(lock) { pending?.takeIf { it.ticket == supplied }.also { pending = null } }
            ?: if((intent==null || intent.action==RESTORE) && desired.enabled)
                Grant("restore",desired.address,HeartRateSource.INDEPENDENT_RING,SystemClock.elapsedRealtime(),desired.minutes,desired.runId,true) else null
        if (started) return if(desired.enabled)START_STICKY else START_NOT_STICKY
        if (grant == null || SystemClock.elapsedRealtime() - grant.createdAt !in 0..5000 ||
            !NotificationManagerCompat.from(this).areNotificationsEnabled() ||
            getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE ||
            (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)) {
            controller.stop("Observer not started; allow Nearby devices and notifications, then start again")
            stopSelf(); return START_NOT_STICKY
        }
        try {
            startForeground(ID, notification("Starting collection"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            started = true
            synchronized(lock){mutableBusy.value=true}
            scope.launch {
                while(isActive) {
                    delay(60000)
                    schedule.maintain()
                    (application as PocketApplication).root.sleepSync.morningOpportunity()
                }
            }
            if(grant.interval!=null)schedule.start(grant.address,grant.interval,grant.resumeId,grant.restore)
            else controller.start(grant.address, grant.source)
            scope.launch {combine(controller.state,schedule.state,controller.requests.owner){ring,day,owner -> Triple(ring,day,owner)}.collect {(ring,day,owner) ->
                if(!ring.active && !day.owned)stopSelf()
                else {
                    // Use the awake connection-ready/request-finished window as well as the timer.
                    if(ring.canMeasure && owner==null)(application as PocketApplication).root.sleepSync.morningOpportunity()
                    getSystemService(NotificationManager::class.java).notify(ID,notification(
                    if(day.owned) "${day.status}${day.nextAt?.let {"; next target "+java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(it))} ?: ""}"
                    else ring.status))
                }
            }}
        } catch (failure: Exception) {
            schedule.stop()
            controller.stop("Observer start failed: ${failure.message}"); stopSelf()
        }
        return if(desired.enabled)START_STICKY else START_NOT_STICKY
    }
    private fun notification(text:String):Notification {
        val stop=PendingIntent.getService(this,0,Intent(this,RingObserverService::class.java).setAction(STOP),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val pause=PendingIntent.getService(this,1,Intent(this,RingObserverService::class.java).setAction(PAUSE),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open=PendingIntent.getActivity(this,7146,Intent(this,MainActivity::class.java).putExtra("open_health",true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Health collection").setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open).setOngoing(true).apply {if(schedule.state.value.owned)addAction(0,"Pause",pause)}.addAction(0,"Stop",stop).build()
    }
    override fun onDestroy() {
        unregisterReceiver(awakeReceiver)
        schedule.serviceEnded()
        scope.cancel()
        if (controller.state.value.active) controller.stop("Gap: observer service ended")
        stopForeground(STOP_FOREGROUND_REMOVE)
        synchronized(lock) { pending = null; mutableBusy.value = false }
        super.onDestroy()
    }
    companion object {
        private const val CHANNEL = "ring_observer"
        private const val ID = 7146
        private const val PAUSE = "com.pocketbotwin.app.HEALTH_PAUSE"
        private const val STOP = "com.pocketbotwin.app.RING_OBSERVER_STOP"
        const val RESTORE = "com.pocketbotwin.app.RING_RESTORE"
        private val lock = Any()
        private data class Grant(val ticket: String, val address: String, val source: HeartRateSource, val createdAt: Long, val interval:Int?=null,val resumeId:String?=null,val restore:Boolean=false)
        private var pending: Grant? = null
        private val mutableBusy = MutableStateFlow(false)
        val busy = mutableBusy.asStateFlow()
        fun restoreIfRequested(context:Context) {
            if(RingCollectionIntent(context).enabled)
                ContextCompat.startForegroundService(context,Intent(context,RingObserverService::class.java).setAction(RESTORE))
        }
        fun startFromUser(context: Context, address: String, source: HeartRateSource = HeartRateSource.SAMSUNG_NOTIFICATION,interval:Int?=null,resumeId:String?=null) {
            check(!(context.applicationContext as PocketApplication).root.ringObserver.state.value.active) { "Previous collection is still stopping" }
            require(android.bluetooth.BluetoothAdapter.checkBluetoothAddress(address.uppercase())) { "Select your ring in Health first." }
            val grant = Grant(java.util.UUID.randomUUID().toString(), address, source, SystemClock.elapsedRealtime(),interval,resumeId)
            synchronized(lock) {
                check(!mutableBusy.value) { "Observer service is still running or stopping" }
                pending = grant
                mutableBusy.value = true
            }
            try {
                if(interval!=null) {
                    RingCollectionIntent(context).enable(address,interval)
                    (context.applicationContext as PocketApplication).root.sleepSync.setAutomatic(true)
                }
                ContextCompat.startForegroundService(context, Intent(context, RingObserverService::class.java).putExtra("ticket", grant.ticket))
            }
            catch (failure: Exception) {
                synchronized(lock) { pending = null; mutableBusy.value = false }
                throw failure
            }
        }
        fun stopFromUser(context: Context, controller: RingObserverController) {
            synchronized(lock) { pending = null }
            (context.applicationContext as PocketApplication).root.healthSchedule.stop()
            controller.stop()
            // Keep the foreground service visible until accepted writes have drained.
        }
    }
}
