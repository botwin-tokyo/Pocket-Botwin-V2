package com.pocketbotwin.feature.breathing

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class BreathingAppearanceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun chartControlsStayVisibleAcrossPalettesAndLargeText() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val theme=mutableStateOf(ThemeMode.LIGHT)
        val trial=BreathTrial("synthetic",1,flowVolume=listOf(BreathPoint(0.1,1.0),BreathPoint(0.4,7.0),BreathPoint(1.0,5.0),BreathPoint(2.0,3.0),BreathPoint(3.5,0.0)),volumeTime=(0..60).map {BreathPoint(it*.1,3.5*(1-kotlin.math.exp(-it*.1)))})
        compose.setContent {
            val density=LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,1.3f)) {
                PocketTheme(dark=theme.value==ThemeMode.DARK,preferences=Preferences(theme=theme.value)) {
                    Surface(Modifier.width(320.dp).height(720.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text("REVIEW YOUR TEST",style=MaterialTheme.typography.titleLarge)
                            Button(onClick={}){Text("Back to results")}
                            Column(Modifier.verticalScroll(rememberScrollState())) {BreathCharts(listOf(trial),expanded=true)}
                        }
                    }
                }
            }
        }
        ThemeMode.entries.forEach {mode->
            compose.runOnIdle {theme.value=mode}
            compose.onNodeWithText("Back to results").assertIsDisplayed().performClick()
            compose.onAllNodesWithText("Zoom in").onFirst().assertIsDisplayed()
            compose.onRoot().captureToImage().asAndroidBitmap().let {bitmap->File(context.filesDir,"breathing-${mode.name}.png").outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}}
        }
        compose.onAllNodesWithText("Zoom in").onFirst().performClick()
        compose.onAllNodesWithText("Reset").onFirst().performClick()
    }
}
