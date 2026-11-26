package com.pocketbotwin.app

import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LauncherIconsDeviceTest {
    @Test fun everyChoiceHasExactlyOneLaunchableAliasAndPersists() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val icons=LauncherIcons(context)
        val original=icons.selected()
        try {
            for(number in 1..6) {
                icons.select(number)
                assertEquals(number,LauncherIcons(context).selected())
                val intent=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
                val matches=context.packageManager.queryIntentActivities(intent,0)
                assertEquals(1,matches.size)
                assertEquals("com.pocketbotwin.app.LauncherIcon$number",matches.single().activityInfo.name)
                assertEquals("com.pocketbotwin.app.MainActivity",matches.single().activityInfo.targetActivity)
                assertNotEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    context.packageManager.getComponentEnabledSetting(android.content.ComponentName(context,MainActivity::class.java)))
            }
        } finally {icons.select(original)}
    }
}
