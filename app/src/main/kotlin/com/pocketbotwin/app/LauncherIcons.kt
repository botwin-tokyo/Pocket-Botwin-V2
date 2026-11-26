package com.pocketbotwin.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** OS component state is authoritative and survives process death and in-place updates. */
internal class LauncherIcons(context:Context) {
    private val pm=context.packageManager
    private val components=(1..6).map {ComponentName(context.packageName,"com.pocketbotwin.app.LauncherIcon$it")}
    fun selected():Int=components.indexOfFirst {component ->
        val state=pm.getComponentEnabledSetting(component)
        state==PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
            (state==PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && component==components.first())
    }.let {if(it<0)1 else it+1}
    fun select(number:Int) {
        require(number in 1..6)
        val target=components[number-1]
        if(Build.VERSION.SDK_INT>=33) {
            pm.setComponentEnabledSettings(components.map {component -> PackageManager.ComponentEnabledSetting(component,
                if(component==target)PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP)})
        } else {
            // Enable first: even an interrupted switch leaves a launchable entry.
            pm.setComponentEnabledSetting(target,PackageManager.COMPONENT_ENABLED_STATE_ENABLED,PackageManager.DONT_KILL_APP)
            components.filter {it!=target}.forEach {pm.setComponentEnabledSetting(it,PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP)}
        }
    }
}
