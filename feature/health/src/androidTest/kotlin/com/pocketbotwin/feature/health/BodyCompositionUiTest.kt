package com.pocketbotwin.feature.health
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import org.junit.*
class BodyCompositionUiTest {
    @get:Rule val compose=createComposeRule()
    private val now=System.currentTimeMillis()
    private val p=BiometricProfile("test",name="Test profile",heightCm=175.0,birthDate="1990-01-01",sex="male",updatedAt=now)
    private val m=FitIndexCalculator.measurement(ScaleObservation("fixture","Synthetic","Fixture",now,now,"UTC",70.0,true,decoder="test",source=BodySource.MANUAL),p,FitIndexCalculator.Method.SINGLE_FREQUENCY_V2,500)
    @Test fun everyMetricVisibleAndDeleteNeedsConfirmation() {
        var deleted=false
        val state=BodyCompositionState(listOf(p),listOf(m),preferences=ScalePreferences(selectedProfile=p.id))
        val actions=BodyActions({},{},{},{},{},{_,_->},{deleted=true},{},{},{},{})
        compose.setContent {PocketTheme {Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {BodyCompositionPanel(state,"Synthetic test",false,"",actions)}}}
        BodyMetric.entries.forEach {metric->compose.onNodeWithText(metric.label,useUnmergedTree=true).performScrollTo().assertIsDisplayed()}
        compose.onNodeWithText("Delete",useUnmergedTree=true).performScrollTo().performClick()
        compose.runOnIdle {Assert.assertFalse(deleted)}
        compose.onNodeWithText("Keep").performClick()
        compose.runOnIdle {Assert.assertFalse(deleted)}
    }
    @Test fun themesAndLargeChineseLabelsWithoutFakeData() {
        var theme by mutableStateOf(ThemeMode.LIGHT)
        compose.setContent {val density=LocalDensity.current.density;CompositionLocalProvider(LocalDensity provides Density(density,1.8f)) {
            PocketTheme(preferences=Preferences(theme=theme,navigationLabelLanguage=NavigationLabelLanguage.CHINESE_SIMPLIFIED)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {BodyCompositionPanel(BodyCompositionState(),"Not connected",false,"",BodyActions({},{},{},{},{},{_,_->},{},{},{},{},{}))}
            }
        }}
        listOf(ThemeMode.LIGHT,ThemeMode.DARK,ThemeMode.EVA_UNIT_01,ThemeMode.EVA_UNIT_02,ThemeMode.EVA_UNIT_03).forEach {mode->
            compose.runOnIdle {theme=mode}
            compose.onNodeWithText("BODY COMPOSITION  \u8eab\u4f53\u6210\u5206").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Metabolic age",useUnmergedTree=true).performScrollTo().assertIsDisplayed()
        }
    }
}
