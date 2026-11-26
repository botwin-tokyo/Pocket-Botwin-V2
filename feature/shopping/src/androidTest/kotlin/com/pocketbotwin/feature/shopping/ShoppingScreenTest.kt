package com.pocketbotwin.feature.shopping

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.core.app.ApplicationProvider
import com.pocketbotwin.core.contracts.ShoppingService
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*

class ShoppingScreenTest {
    @get:Rule val compose=createComposeRule()
    private class Fake:ShoppingService {
        val list=ShoppingList("l","Weekly groceries")
        val apples=ShoppingItem("a","l","Apples","6","produce")
        val milk=ShoppingItem("m","l","Milk","1 carton","dairy-eggs",true)
        override val state=MutableStateFlow(ShoppingState(disk=ShoppingDisk(lists=listOf(list),selectedId="l",snapshots=mapOf("l" to ShoppingSnapshot(list,listOf(apples,milk))))))
        var removed=emptyList<ShoppingItem>()
        override suspend fun refresh()=Unit
        override suspend fun select(id:String)=Unit
        override suspend fun filter(value:String){state.value=state.value.copy(disk=state.value.disk.copy(filter=value))}
        override suspend fun draft(value:ShoppingDraft)=Unit
        override suspend fun createList(name:String)=Unit
        override suspend fun addItem(draft:ShoppingDraft)=Unit
        override suspend fun updateItem(item:ShoppingItem,patch:JsonObject) {
            val d=state.value.disk;state.value=state.value.copy(disk=d.copy(pending=d.pending+ShoppingWrite("k","updateItem","l",item.id,patch)))
        }
        override suspend fun removeItems(items:List<ShoppingItem>){removed=items}
        override suspend fun resolve(key:String,keepLocal:Boolean)=Unit
        override suspend fun retryUncertain(key:String)=Unit
    }
    @Test fun filtersCheckOffAndRemovalConfirmation() {
        val service=Fake()
        compose.setContent {PocketTheme(dark=true){ShoppingScreen(service,{})}}
        compose.onNodeWithText("1 remaining · 1 picked up").assertExists()
        compose.onNodeWithText("To buy",substring=false).performClick()
        compose.onNodeWithTag("shopping-page").performScrollToNode(hasText("Apples"))
        compose.onNodeWithContentDescription("Pick up Apples").performClick()
        compose.onNodeWithTag("shopping-page").performScrollToNode(hasText("No items match this filter."))
        compose.onNodeWithTag("shopping-page").performScrollToNode(hasText("Clear picked up (2)"))
        compose.onNodeWithText("Clear picked up (2)").performClick()
        assertTrue(service.removed.isEmpty())
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(service.removed.isEmpty())
        compose.onNodeWithText("Clear picked up (2)").performClick()
        compose.onNodeWithText("Remove",substring=false).performClick()
        compose.waitForIdle();assertEquals(setOf("a","m"),service.removed.map{it.id}.toSet())
    }
    @Test fun shellKeepsEveryExistingDestinationAndAddsShopping() {
        assertEquals(setOf("Home","Calendar","Lists","Notes","Contacts","Health","Settings","Shopping"),TerminalDestination.entries.map {it.name}.toSet())
        compose.setContent {PocketTheme(dark=true){TerminalScaffold(TerminalDestination.Shopping,{}){ShoppingScreen(Fake(),{})}}}
        compose.onNodeWithTag("shopping-page").assertExists()
        compose.onAllNodesWithText("Settings").fetchSemanticsNodes().also {assertTrue(it.isNotEmpty())}
    }
    @Test fun allThemesRenderWithExistingShell() {
        val theme=mutableStateOf(ThemeMode.DARK)
        val fake=Fake()
        compose.setContent {PocketTheme(dark=theme.value==ThemeMode.DARK,preferences=Preferences(theme=theme.value)){TerminalScaffold(TerminalDestination.Shopping,{}){ShoppingScreen(fake,{})}}}
        for(mode in listOf(ThemeMode.LIGHT,ThemeMode.DARK,ThemeMode.EVA_UNIT_01,ThemeMode.EVA_UNIT_02,ThemeMode.EVA_UNIT_03)) {
            compose.runOnIdle {theme.value=mode};compose.waitForIdle()
            compose.onNodeWithTag("shopping-page").assertExists()
            val context=ApplicationProvider.getApplicationContext<android.content.Context>()
            java.io.File(context.getExternalFilesDir(null),"shopping-${mode.name}.png").outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            }
        }
    }
    @Test fun largeTextKeepsBottomActionsReachable() {
        val fake=Fake()
        compose.setContent {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,2f)) {
                PocketTheme(dark=true){TerminalScaffold(TerminalDestination.Shopping,{}){ShoppingScreen(fake,{})}}
            }
        }
        compose.onNodeWithTag("shopping-page").performScrollToNode(hasText("Connect Shopping"))
        compose.onNodeWithText("Connect Shopping").assertHasClickAction()
        compose.onNodeWithTag("shopping-page").performScrollToNode(hasText("Clear picked up (1)"))
        compose.onNodeWithText("Clear picked up (1)").assertHasClickAction()
    }
}
