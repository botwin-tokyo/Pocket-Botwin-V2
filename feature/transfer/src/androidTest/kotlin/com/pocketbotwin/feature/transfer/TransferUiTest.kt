package com.pocketbotwin.feature.transfer
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.pocketbotwin.core.designsystem.PocketTheme
import com.pocketbotwin.core.model.*
import org.junit.*
class TransferUiTest {
 @get:Rule val compose=createComposeRule()
 private val summary=TransferSummary("one","inbox","Research Agent","Overnight report","2026-10-28T03:00:00Z","2026-11-28T03:00:00Z",1,0,30)
 private val attachment=TransferAttachment("file","report.pdf","application/pdf",30,"a".repeat(64))
 private val detail=TransferDetail("one","inbox","ready","Research Agent","Overnight report","Synthetic research notes",summary.publishedAt,summary.expiresAt,attachments=listOf(attachment))
 private val state=TransferUiState(true,TransferDisk(items=listOf(summary),details=mapOf("one" to detail)))
 @Test fun searchDetailDownloadAndDeleteConfirmation() {
  var selected by mutableStateOf<String?>(null);var action="";var deleted=false
  compose.setContent {PocketTheme {TransferScreen(state,selected,{selected=it},{selected=null},{},{},{},{_,_,a->action=a},{},{deleted=true})}}
  compose.onNodeWithText("Search title or sender").performTextInput("overnight")
  compose.onNodeWithText("Overnight report").performScrollTo().performClick()
  compose.onNodeWithText("Synthetic research notes").performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("Download",useUnmergedTree=true).performScrollTo().performClick()
  compose.runOnIdle {Assert.assertEquals("download",action)}
  compose.onNodeWithText("Delete delivery").performScrollTo().performClick()
  compose.runOnIdle {Assert.assertFalse(deleted)}
  compose.onNodeWithText("Cancel").performClick()
  compose.onNodeWithText("Inbox").performScrollTo().performClick()
  compose.onNodeWithText("Search title or sender").performScrollTo().assertTextContains("overnight")
 }
 @Test fun palettesLargeTextAndOfflineStatus() {
  var theme by mutableStateOf(ThemeMode.LIGHT)
  val key=TransferRules.downloadKey("one","file")
  compose.setContent {val density=LocalDensity.current.density;CompositionLocalProvider(LocalDensity provides Density(density,1.8f)) {
   PocketTheme(preferences=Preferences(theme=theme,navigationLabelLanguage=NavigationLabelLanguage.CHINESE_SIMPLIFIED)) {
    TransferScreen(state.copy(disk=state.disk.copy(downloads=mapOf(key to TransferDownload("one","file","ready",30)))),"one",{},{},{},{},{},{_,_,_->},{},{})
   }
  }}
  for(mode in listOf(ThemeMode.LIGHT,ThemeMode.DARK,ThemeMode.EVA_UNIT_01,ThemeMode.EVA_UNIT_02,ThemeMode.EVA_UNIT_03)) {
   compose.runOnIdle {theme=mode};compose.onNodeWithText("Available offline").performScrollTo().assertIsDisplayed()
  }
 }
 @Test fun unconfiguredNeverShowsSyntheticInbox() {
  compose.setContent {PocketTheme {TransferScreen(TransferUiState(),null,{},{},{},{},{},{_,_,_->},{},{})}}
  compose.onNodeWithText("Connect Archive").performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("Overnight report").assertDoesNotExist()
 }
}
