package com.pocketbotwin.feature.workout

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.contracts.WorkoutHealthSource
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File

class WorkoutAppearanceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun palettesAtNarrowWidthAndLargeText() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val store=WorkoutLibraryStore(context)
        runBlocking {store.load()}
        val theme=mutableStateOf(ThemeMode.LIGHT)
        val health=object:WorkoutHealthSource {
            override suspend fun context(start:Long,end:Long)=WorkoutHealthContext(status="No ring fixture")
            override suspend fun measure()=Unit
            override suspend fun reconnect()=Unit
        }
        compose.setContent {
            val density=LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,1.3f)) {
                PocketTheme(dark=theme.value==ThemeMode.DARK,preferences=Preferences(theme=theme.value)) {
                    Surface(Modifier.width(320.dp).height(680.dp)) {
                        WorkoutHub(store,emptyList(),0,"test","",health,{}, {},{_,_,_->},{},{_,_->},{_,_->},{_,_->})
                    }
                }
            }
        }
        listOf(ThemeMode.LIGHT,ThemeMode.DARK,ThemeMode.EVA_UNIT_01,ThemeMode.EVA_UNIT_02,ThemeMode.EVA_UNIT_03).forEach {mode->
            compose.runOnIdle {theme.value=mode}
            compose.onNodeWithText("Workout").assertIsDisplayed()
            compose.onRoot().captureToImage().asAndroidBitmap().let {bitmap->
                File(context.filesDir,"workout-${mode.name}.png").outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
            }
        }
    }
}
