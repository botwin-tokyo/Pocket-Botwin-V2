package com.pocketbotwin.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.model.*
import java.net.URI

/** Resolve exact saved origin; a disconnected target never falls back to another computer. */
fun resolveHomeChatProfile(target:HomeChatTarget, profiles:List<ConnectionProfile>, active:ConnectionId?):ConnectionProfile? {
    val matching = profiles.filter { profile ->
        when (target) {
            HomeChatTarget.AGENT_DOTS -> profile.mode == ConnectionMode.DOTS && profile.modelConfig.protocol == DotsGateway.PROTOCOL
            HomeChatTarget.CHAT_SERVER -> profile.mode != ConnectionMode.DOTS
        }
    }
    return matching.firstOrNull {it.id==active} ?: matching.singleOrNull()
}

@Composable
fun HomeChatTargetPicker(target:HomeChatTarget, configured:Boolean, enabled:Boolean, onSelect:(HomeChatTarget)->Unit) {
    var expanded by remember {mutableStateOf(false)}
    val label=if(target==HomeChatTarget.CHAT_SERVER)"Chat server" else "Agent Dots"
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Box {
            TextButton(enabled=enabled,onClick={expanded=true}) {Text("$label \u25be")}
            DropdownMenu(expanded=expanded && enabled,onDismissRequest={expanded=false}) {
                DropdownMenuItem(text={Text("Chat server")},onClick={expanded=false;onSelect(HomeChatTarget.CHAT_SERVER)})
                DropdownMenuItem(text={Text("Agent Dots")},onClick={expanded=false;onSelect(HomeChatTarget.AGENT_DOTS)})
            }
        }
        Text(if(configured)"Chat destination" else "Not connected",style=MaterialTheme.typography.labelSmall,
            modifier=Modifier.padding(start=4.dp))
    }
}
