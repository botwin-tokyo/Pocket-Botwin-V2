package com.pocketbotwin.app

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pocketbotwin.feature.skills.SkillsScreen
import com.pocketbotwin.feature.skills.SkillsConnectionScreen
import kotlinx.coroutines.launch

@Composable
fun SkillsRoute(controller: SkillsController, onManageConnections: () -> Unit) {
    val state by controller.repository.state.collectAsState()
    val sources by controller.sources.collectAsState()
    val selected by controller.selectedId.collectAsState()
    val label = sources.firstOrNull { it.id == state.source?.connectionId }?.displayLabel
        ?: if (selected == null) "Home agent - catalog not configured" else "Selected connection unavailable"
    val scope = rememberCoroutineScope()
    var setup by rememberSaveable { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state.source, setup, lifecycle) {
        if (!setup) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { controller.repository.refresh() }
    }
    if (setup) SkillsConnectionScreen(onBack = { setup = false }, onManage = onManageConnections, onSave = controller::addConnection)
    else SkillsScreen(state, sources, selected, label, controller::select, { scope.launch { controller.repository.refresh(manual = true) } }, { setup = true })
}
