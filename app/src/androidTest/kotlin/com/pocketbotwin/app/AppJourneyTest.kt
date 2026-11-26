package com.pocketbotwin.app
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class)
class AppJourneyTest {
 @get:Rule val rule=createAndroidComposeRule<MainActivity>()
 @Before fun localSetup()=runBlocking {
  val root=ApplicationProvider.getApplicationContext<PocketApplication>().root
  root.settings.finishOnboarding()
  root.settings.savePreferences(Preferences(theme=ThemeMode.LIGHT))
  Unit
 }
 @Test fun draftSurvivesRailNavigationAndActivityRecreation(){
  rule.waitUntil(20_000){rule.onAllNodesWithTag("chat-composer").fetchSemanticsNodes().isNotEmpty()}
  rule.onNodeWithTag("chat-composer").performTextReplacement("Native persistence smoke test")
  rule.waitUntil(20_000){rule.onAllNodesWithText("Draft saved on this device").fetchSemanticsNodes().isNotEmpty()}
  rule.onNodeWithContentDescription("Notes").performClick()
  rule.onNodeWithContentDescription("Home").performClick()
  rule.onNodeWithTag("chat-composer").assertTextContains("Native persistence smoke test")
  rule.activityRule.scenario.recreate()
  rule.waitUntil(20_000){rule.onAllNodesWithText("Native persistence smoke test",substring=true).fetchSemanticsNodes().isNotEmpty()}
  rule.onNodeWithTag("chat-composer").assertTextContains("Native persistence smoke test")
 }
 @Test fun noteEditingSurvivesNavigationAndRecreation(){
  val title="Local note ${java.util.UUID.randomUUID()}"
  val body="Written without a backend"
  rule.waitUntil(20_000){rule.onAllNodesWithTag("chat-composer").fetchSemanticsNodes().isNotEmpty()}
  rule.onNodeWithContentDescription("Notes").performClick()
  rule.onNodeWithText("New note").performClick()
  rule.onNode(hasSetTextAction() and hasText("Title")).performTextReplacement(title)
  rule.onNode(hasSetTextAction() and hasText("Note · plain text or Markdown")).performTextReplacement(body)
  val root=ApplicationProvider.getApplicationContext<PocketApplication>().root
  rule.waitUntil(20_000){runBlocking {root.notes.observeNotes().first().any {it.title==title && it.body==body}}}
  rule.onNodeWithContentDescription("Calendar").performClick()
  rule.onNodeWithContentDescription("Lists").performClick()
  rule.onNodeWithContentDescription("Contacts").performClick()
  rule.onNodeWithContentDescription("Notes").performClick()
  rule.onNode(hasSetTextAction() and hasText(body)).assertExists()
  rule.activityRule.scenario.recreate()
  rule.waitUntil(20_000){rule.onAllNodes(hasSetTextAction() and hasText(body)).fetchSemanticsNodes().isNotEmpty()}
 }
 @Test fun themeSelectionPersistsAcrossRecreation(){
  rule.waitUntil(20_000){rule.onAllNodesWithTag("chat-composer").fetchSemanticsNodes().isNotEmpty()}
  rule.onNodeWithContentDescription("Settings").performClick()
  rule.onNodeWithText("Dark · charcoal").performScrollTo().performClick()
  val root=ApplicationProvider.getApplicationContext<PocketApplication>().root
  rule.waitUntil(20_000){runBlocking {root.settings.observePreferences().first().theme==ThemeMode.DARK}}
  rule.activityRule.scenario.recreate()
  rule.waitUntil(20_000){rule.onAllNodesWithText("Dark · charcoal").fetchSemanticsNodes().isNotEmpty()}
  rule.onNodeWithText("Dark · charcoal").assertIsSelected()
 }
}
