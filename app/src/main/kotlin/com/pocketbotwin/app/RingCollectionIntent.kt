package com.pocketbotwin.app

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import androidx.core.content.ContextCompat

/** Durable user intent, separate from a transient radio connection or process. */
class RingCollectionIntent(context:Context) {
    private val prefs=context.getSharedPreferences("ring_continuous",Context.MODE_PRIVATE)
    val enabled get()=prefs.getBoolean("enabled",false)
    val address get()=prefs.getString("address","")!!
    val minutes get()=prefs.getInt("minutes",15).takeIf {it in listOf(15,30,60)} ?: 15
    val runId get()=prefs.getString("runId",null)
    fun bindRun(id:String){check(prefs.edit().putString("runId",id).commit())}
    fun enable(address:String,minutes:Int) {
        check(prefs.edit().putString("address",address).putInt("minutes",minutes).putBoolean("enabled",true).commit())
    }
    fun disable(){check(prefs.edit().putBoolean("enabled",false).commit())}
}

class RingRecoveryReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action !in listOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED))return
        if(!RingCollectionIntent(context).enabled)return
        try {ContextCompat.startForegroundService(context,Intent(context,RingObserverService::class.java).setAction(RingObserverService.RESTORE))}
        catch(_:IllegalStateException) { /* Visible Health page can retry if the OS denied background startup. */ }
        catch(_:SecurityException) { /* Revoked permissions must be restored by the user. */ }
    }
}
