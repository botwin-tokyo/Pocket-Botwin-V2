package com.pocketbotwin.feature.skills

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/** Pure presentation: the app supplies connections and all side effects. */
@Composable
fun SkillsScreen(state: SkillCatalogState, sources: List<ConnectionProfile>, selectedId: String?, sourceLabel: String, onSource: (String?) -> Unit, onRefresh: () -> Unit, onSetup: () -> Unit, modifier: Modifier = Modifier) {
    val binding = state.source.toString()
    var query by rememberSaveable(binding) { mutableStateOf("") }
    var category by rememberSaveable(binding) { mutableStateOf<String?>(null) }
    var detailId by rememberSaveable(binding) { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var time by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.retryAt) {
        time = System.currentTimeMillis()
        while (time < state.retryAt) { delay(1000); time = System.currentTimeMillis() }
    }
    val snapshot = state.snapshot
    val entries = snapshot?.entries.orEmpty()
    val categories = entries.map { it.category ?: "Uncategorized" }.distinct().sorted()
    LaunchedEffect(categories) { if (category != null && category !in categories) category = null }
    val visible = remember(entries, query, category) { filterSkills(entries, query, category) }
    val selected = entries.firstOrNull { it.id == detailId }
    BackHandler(detailId != null) { detailId = null }
    Surface(modifier.fillMaxSize(), color = PocketTheme.colors.canvas, contentColor = PocketTheme.colors.ink) {
    BoxWithConstraints {
    val compactHeader = maxHeight < 400.dp
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("SKILLS", TerminalDestination.Skills.secondaryLabel(LocalPocketPreferences.current.navigationLabelLanguage), compact = compactHeader)
        if (detailId != null) {
            TextButton(onClick = { detailId = null }, modifier = Modifier.testTag("skills_back")) { Text("Back to skills") }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                item { ClippedPanel(Modifier.fillMaxWidth()) {
                    if (selected == null) { Text("Skill no longer in this catalog", style = MaterialTheme.typography.titleLarge); Text("Return to the list to see the latest skills.") }
                    else {
                        Text(selected.name, style = MaterialTheme.typography.headlineSmall)
                        Text(selected.category ?: "Uncategorized", color = PocketTheme.colors.accentStrong, style = MaterialTheme.typography.labelLarge)
                        Text(sourceLabel, style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider()
                        SelectionContainer { Text(selected.description.ifBlank { "This skill has no description in the catalog." }, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("skill_description")) }
                        Text("Catalog description \u00b7 select text to copy", style = MaterialTheme.typography.labelSmall, color = PocketTheme.colors.inkMuted)
                    }
                } }
            }
        } else {
            Box {
                OutlinedButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth().testTag("skills_source")) { Text(sourceLabel, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Follow Home agent") }, onClick = { menu = false; onSource(null) })
                    sources.forEach { source -> DropdownMenuItem(text = { Text(source.displayLabel + if (source.id.value == selectedId) " \u00b7 selected" else "") }, onClick = { menu = false; onSource(source.id.value) }) }
                    DropdownMenuItem(text = { Text("Add catalog connection") }, onClick = { menu = false; onSetup() })
                }
            }
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.testTag("skills_list")) {
                item { ClippedPanel(Modifier.fillMaxWidth()) {
                    Text(if (snapshot == null) "Your agent's toolkit" else "${entries.size} skills", style = MaterialTheme.typography.headlineSmall)
                    Text(if (snapshot == null) "Browse what your connected agent knows how to do." else "Updated ${formatSkillsTime(snapshot.fetchedAt)}", style = MaterialTheme.typography.bodySmall)
                    if (snapshot != null) Text(if (state.error != null || time - snapshot.fetchedAt >= SkillCatalogRepository.FRESH_MILLIS) "Saved catalog \u00b7 refresh needed" else "Saved on this device \u00b7 available offline", style = MaterialTheme.typography.labelMedium, color = PocketTheme.colors.inkMuted)
                    if (state.refreshing) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Refreshing catalog...", style = MaterialTheme.typography.bodySmall) }
                    if (state.source != null) {
                        OutlinedButton(onClick = onRefresh, enabled = !state.refreshing && time >= state.retryAt, modifier = Modifier.testTag("skills_refresh")) { Text(if (time < state.retryAt && !state.refreshing) "Refresh in ${((state.retryAt - time + 999) / 1000)}s" else "Refresh") }
                    }
                    TextButton(onClick = onSetup) { Text("Connection settings") }
                } }
                state.error?.let { error -> item { ClippedPanel(Modifier.fillMaxWidth()) { Text(error.message, color = MaterialTheme.colorScheme.error); if (snapshot != null) Text("Showing the last successfully saved catalog.", style = MaterialTheme.typography.bodySmall) } } }
                if (state.source == null) item { ClippedPanel(Modifier.fillMaxWidth()) {
                    Text("Connect a Hermes catalog", style = MaterialTheme.typography.titleLarge)
                    Text("Choose your saved messenger or Hermes connection above, or add a native Hermes API connection. This does not change your chat destination.")
                    Button(onClick = onSetup) { Text("Set up connection") }
                } }
                else if (snapshot == null && !state.refreshing) item { Text("No catalog saved yet. Refresh when this agent is reachable.") }
                if (snapshot != null) {
                    item { OutlinedTextField(query, { query = it.take(512) }, label = { Text("Search skills") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("skills_search")) }
                    item { LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { FilterChip(selected = category == null, onClick = { category = null }, label = { Text("All categories") }) }
                        items(categories) { value -> FilterChip(selected = category == value, onClick = { category = value }, label = { Text(value) }) }
                    } }
                    if (entries.isEmpty()) item { Text("This agent returned an empty skills catalog.") }
                    else if (visible.isEmpty()) item { Text("No matching skills. Try another search or category.") }
                    else {
                        item { Text("${visible.size} shown \u00b7 tap a skill to read more", style = MaterialTheme.typography.labelMedium) }
                        items(visible, key = { it.id }) { skill -> ClippedPanel(Modifier.fillMaxWidth().testTag("skill_row"), onClick = { detailId = skill.id }) {
                            Text(skill.category ?: "Uncategorized", style = MaterialTheme.typography.labelMedium, color = PocketTheme.colors.accentStrong)
                            Text(skill.name, style = MaterialTheme.typography.titleLarge)
                            Text(skill.description.ifBlank { "Open skill details" }, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = PocketTheme.colors.inkMuted)
                        } }
                    }
                }
            }
        }
    }
    }
    }
}
fun filterSkills(entries: List<AgentSkill>, query: String, category: String?): List<AgentSkill> = entries.filter {
    (category == null || (it.category ?: "Uncategorized") == category) &&
        (query.isBlank() || listOf(it.name, it.description, it.category.orEmpty()).any { value -> value.contains(query.trim(), ignoreCase = true) })
}.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
private fun formatSkillsTime(epoch: Long): String = DateTimeFormatter.ofPattern("MMM d, yyyy \u00b7 h:mm a").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epoch))
