package com.pocketbotwin.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.compose.runtime.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pocketbotwin.core.contracts.PasswordVaultProvider
import com.pocketbotwin.core.contracts.UnconfiguredPasswordVault
import com.pocketbotwin.feature.passwordmanager.*
import kotlinx.coroutines.launch
import java.util.UUID

internal fun Context.hostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.hostActivity()
    else -> null
}
private fun copyVaultValue(context: Context, value: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    val marker = "PocketBotwin private " + UUID.randomUUID()
    val clip = ClipData.newPlainText(marker, value)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    clipboard.setPrimaryClip(clip)
    // Closure retains an ownership marker only, never the credential text.
    Handler(Looper.getMainLooper()).postDelayed({
        runCatching { if (clipboard.primaryClipDescription?.label?.toString() == marker) clipboard.clearPrimaryClip() }
    }, 30_000)
}
@Composable
fun PasswordManagerRoute(provider: PasswordVaultProvider = UnconfiguredPasswordVault, onManage: () -> Unit = {}) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val session = remember(provider) { VaultSession(provider) }
    val state by session.state.collectAsState()
    val scope = rememberCoroutineScope()
    var query by remember(provider) { mutableStateOf("") }
    val listState = remember(provider) { LazyListState() }
    DisposableEffect(session, owner) {
        val window = context.hostActivity()?.window
        val alreadySecure = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) session.clear()
            if (event == Lifecycle.Event.ON_RESUME) scope.launch { session.refresh() }
        }
        owner.lifecycle.addObserver(observer)
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) scope.launch { session.refresh() }
        onDispose {
            owner.lifecycle.removeObserver(observer)
            session.clear()
            if (!alreadySecure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    // Ephemeral list position/query survive detail navigation, never process recreation.
    if (state.selected == null) PasswordManagerScreen(state.entries, state.loading, state.failure, provider.configured,
        onRefresh = { scope.launch { session.refresh() } }, onSelect = { id -> scope.launch { session.select(id) } }, onManage = onManage, query = query, onQuery = { query = it }, listState = listState)
    else VaultDetailScreen(state, session::back, { state.selected?.id?.let { id -> scope.launch { session.select(id) } } }, { copyVaultValue(context, it) })
}
