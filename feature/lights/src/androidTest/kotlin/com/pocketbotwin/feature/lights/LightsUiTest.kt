package com.pocketbotwin.feature.lights

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*

class LightsUiTest {
    @get:Rule val compose=createComposeRule()
    private lateinit var db:LightsDatabase;private lateinit var repo:RoomLightsRepository;private lateinit var fixture:FixtureLights
    @Before fun prepare()=runBlocking {
        db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(),LightsDatabase::class.java).build();fixture=FixtureLights()
        repo=RoomLightsRepository(LightsStore(db),fixture,now={fixture.clock});repo.discover();fixture.devices.forEach {repo.local(it.key,LightLocal(selected=true))}
    }
    @After fun close(){db.close()}
    @Test fun bluetoothRouteRemainsSelectableWithoutCloudKey() {
        val d=fixture.devices.first().copy(sku="H6008")
        val state=LightsState(configured=false,disk=LightsDisk(local=mapOf(d.key to LightLocal(selected=true,route=LightRoute.BLUETOOTH)),bindings=listOf(LightBinding(d.key,LightRoute.BLUETOOTH,"fixture","fixture",1))))
        compose.setContent {PocketTheme {LightConnectionOptions(d,state,repo)}}
        compose.onNodeWithText("Nearby Bluetooth").assertIsEnabled().assertIsSelected()
        compose.onNodeWithText("Auto").assertIsEnabled()
        compose.onNodeWithText("internet is not required",substring=true).assertExists()
        compose.onNodeWithText("Forget nearby connection").assertExists()
        assertTrue(fixture.writes.isEmpty())
    }
    @Test fun unlinkedLightCannotSelectBluetooth() {
        compose.setContent {PocketTheme {LightConnectionOptions(fixture.devices.first(),LightsState(),repo)}}
        compose.onNodeWithText("Nearby Bluetooth").assertIsNotEnabled()
        compose.onNodeWithText("Cloud").assertIsSelected()
        assertTrue(fixture.writes.isEmpty())
    }
    @Test fun inactiveTemperatureIsClearlyAPreview() {
        val capability=LightCapability("devices.capabilities.color_setting","colorTemperatureK",Json.parseToJsonElement("""{"dataType":"INTEGER","range":{"min":2000,"max":9000}}""").jsonObject)
        var writes=0
        compose.setContent {PocketTheme {LightRange("White temperature",capability,0,"K",true){writes++}}}
        compose.onNodeWithText("preview, current value unavailable",substring=true).assertExists()
        assertEquals(0,writes)
    }
    @Test fun deviceAndGroupsRemainReachableAcrossPalettesAtLargeText() {
        var mode by mutableStateOf(ThemeMode.LIGHT);var language by mutableStateOf(NavigationLabelLanguage.JAPANESE)
        compose.setContent {val density=LocalDensity.current.density;CompositionLocalProvider(LocalDensity provides Density(density,1.8f)){PocketTheme(preferences=Preferences(theme=mode,navigationLabelLanguage=language)){LightsScreen(repo)}}}
        for(theme in listOf(ThemeMode.LIGHT,ThemeMode.DARK,ThemeMode.EVA_UNIT_01,ThemeMode.EVA_UNIT_02,ThemeMode.EVA_UNIT_03)) {
            compose.runOnIdle {mode=theme};compose.onNodeWithText("Kitchen fixture").performScrollTo().assertIsDisplayed()
        }
        compose.runOnIdle {language=NavigationLabelLanguage.CHINESE_SIMPLIFIED}
        compose.onNodeWithText("Kitchen fixture").performClick()
        compose.onNodeWithTag("light-detail").performScrollToNode(hasContentDescription("Brightness"))
        compose.onNodeWithContentDescription("Brightness").assertIsDisplayed()
        compose.onNodeWithTag("light-detail").performScrollToIndex(0)
        compose.onNodeWithText("Back to lights").performClick()
        compose.onNodeWithTag("lights-list").performScrollToIndex(0)
        compose.onNodeWithText("Groups & presets").performScrollTo().performClick()
        compose.onNodeWithText("New group").performClick()
        compose.onNodeWithText("Name").performTextInput("Desk pair")
        compose.onNodeWithText("Kitchen fixture").performScrollTo().performClick()
        compose.onNodeWithTag("light-collections").performScrollToNode(hasText("Save group"))
        compose.onNodeWithText("Save group").performClick()
        compose.waitUntil(5000){repo.state.value.disk.groups.any {it.name=="Desk pair"}}
        assertTrue(fixture.writes.isEmpty());assertEquals(1,fixture.discoveries)
    }
}
