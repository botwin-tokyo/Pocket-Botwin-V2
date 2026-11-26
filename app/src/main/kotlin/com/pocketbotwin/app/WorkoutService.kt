package com.pocketbotwin.app

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.pocketbotwin.core.model.WorkoutState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** A user-started offline stopwatch. It never acquires or controls the ring connection. */
class WorkoutService : Service() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val commands=kotlinx.coroutines.sync.Mutex()
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,"Workout timer",NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val notification=notification(null)
        if(Build.VERSION.SDK_INT>=34) startForeground(ID,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID,notification,0)
        scope.launch {
            commands.lock()
            try {
                val repo=(application as PocketApplication).root.health.workouts
                val boot=workoutBoot(this@WorkoutService)
                repo.recover(boot)
                if(intent?.action==START) repo.start(System.currentTimeMillis(),SystemClock.elapsedRealtime(),boot)
                var active=repo.observeWorkouts().first().firstOrNull { it.running }
                if(intent?.action==STOP && active!=null && intent.getStringExtra("id")==active.id) {
                    repo.stop(active.id,System.currentTimeMillis(),SystemClock.elapsedRealtime(),boot)
                    active=null
                }
                if(active!=null && intent?.getStringExtra("id")==active.id && intent.action in listOf(PAUSE,RESUME)) {
                    repo.command(active.id,if(intent.action==PAUSE)com.pocketbotwin.core.model.WorkoutCommand.Pause else com.pocketbotwin.core.model.WorkoutCommand.Resume,System.currentTimeMillis(),SystemClock.elapsedRealtime(),boot)
                    active=repo.observeWorkouts().first().firstOrNull {it.running}
                }
                if(active==null) { stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(startId) }
                else getSystemService(NotificationManager::class.java).notify(ID,notification(active))
            } catch(c:CancellationException) { throw c }
            catch(e:Exception) {
                error.value="Workout timer could not save: ${e.message}. Reopen Activity to recover."
                stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(startId)
            } finally { commands.unlock() }
        }
        return START_STICKY
    }
    private fun notification(workout:com.pocketbotwin.core.model.Workout?):Notification {
        val open=PendingIntent.getActivity(this,ID,Intent(this,MainActivity::class.java).putExtra("open_workout",true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,ID,Intent(this,WorkoutService::class.java).setAction(STOP).putExtra("id",workout?.id),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val toggle=PendingIntent.getService(this,ID+1,Intent(this,WorkoutService::class.java).setAction(if(workout?.state==WorkoutState.PAUSED)RESUME else PAUSE).putExtra("id",workout?.id),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(workout?.details?.snapshot?.name ?: "Assault bike").setContentText(if(workout?.state==WorkoutState.PAUSED)"Paused ? open to resume" else "Workout timer running").setContentIntent(open).setOngoing(true)
            .setWhen(System.currentTimeMillis()-(workout?.elapsed(SystemClock.elapsedRealtime(),workoutBoot(this)) ?: 0))
            .setUsesChronometer(workout?.state==WorkoutState.ACTIVE).addAction(0,if(workout?.state==WorkoutState.PAUSED)"Resume" else "Pause",toggle).addAction(0,"Finish",stop).build()
    }
    override fun onDestroy() {scope.cancel();super.onDestroy() }
    companion object {
        val error=kotlinx.coroutines.flow.MutableStateFlow("")
        private const val CHANNEL="workout_timer"
        private const val ID=7151
        private const val START="workout.start"
        private const val PAUSE="workout.pause"
        private const val RESUME="workout.resume"
        private const val STOP="workout.stop"
        fun start(context:Context)=ContextCompat.startForegroundService(context,Intent(context,WorkoutService::class.java).setAction(START))
        fun restore(context:Context)=ContextCompat.startForegroundService(context,Intent(context,WorkoutService::class.java))
        fun stop(context:Context,id:String)=ContextCompat.startForegroundService(context,Intent(context,WorkoutService::class.java).setAction(STOP).putExtra("id",id))
    }
}
internal fun workoutBoot(context:Context)=Settings.Global.getInt(context.contentResolver,Settings.Global.BOOT_COUNT,-1).toString()
