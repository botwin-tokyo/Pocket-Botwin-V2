package com.pocketbotwin.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

/** Ordered, stable shell destinations. Capture and voice stay contextual subflows. */
enum class TerminalDestination(val label: String, val secondaryLabel: String) {
    Home("Home", "ホーム"),
    Calendar("Calendar", "カレンダー"),
    News("News", "ニュース"),
    Lists("Lists", "リスト"),
    Notes("Notes", "ノート"),
    Meeting("Meeting", "会議"),
    Contacts("Contacts", "連絡先"),
    Workout("Workout", "ワークアウト"),
    Breathing("Breathing", "\u547c\u5438"),
    Health("Health", "心拍数"),
    Shopping("Shopping", "買い物"),
    Translate("Translate", "翻訳"),
    Lights("Lights", "照明"),
    Transfer("Transfer", "\u8ee2\u9001"),
    PasswordManager("Password Manager", "\u30d1\u30b9\u30ef\u30fc\u30c9\u7ba1\u7406"),
    Skills("Skills", "\u30b9\u30ad\u30eb"),
    Settings("Settings", "設定");

    val code: String get() = (ordinal + 1).toString().padStart(2, '0')
}

internal val LocalTerminalDestination = compositionLocalOf<TerminalDestination?> { null }

/** English labels stay stable; only the companion script changes. */
fun TerminalDestination.secondaryLabel(language: com.pocketbotwin.core.model.NavigationLabelLanguage): String =
    if (language == com.pocketbotwin.core.model.NavigationLabelLanguage.JAPANESE) secondaryLabel else when (this) {
        TerminalDestination.Home -> "首页"
        TerminalDestination.Calendar -> "日历"
        TerminalDestination.Lists -> "清单"
        TerminalDestination.Notes -> "笔记"
        TerminalDestination.Meeting -> "会议"
        TerminalDestination.Contacts -> "联系人"
        TerminalDestination.Breathing -> "\u547c\u5438"
        TerminalDestination.Health -> "心率"
        TerminalDestination.Shopping -> "购物"
        TerminalDestination.Translate -> "翻译"
        TerminalDestination.News -> "新闻"
        TerminalDestination.Workout -> "锻炼"
        TerminalDestination.Lights -> "灯光"
        TerminalDestination.Transfer -> "\u4f20\u8f93"
        TerminalDestination.PasswordManager -> "\u5bc6\u7801\u7ba1\u7406"
        TerminalDestination.Skills -> "\u6280\u80fd"
        TerminalDestination.Settings -> "设置"
    }

/** Measured in the app's usable window, not the physical display. */
fun terminalRailWidth(windowWidth: Dp): Dp = when {
    windowWidth < 360.dp -> 56.dp
    windowWidth < 600.dp -> 68.dp
    else -> 80.dp
}

fun useTerminalDrawer(windowWidth: Dp, fontScale: Float): Boolean =
    fontScale >= 1.8f || (windowWidth < 600.dp && fontScale > 1.3f)

/**
 * Owns safe-drawing + IME insets once. Feature content must not add systemBarsPadding/imePadding.
 * Keep per-destination saved state in the app host. This component does not own repositories or routes.
 */
@Composable
fun TerminalScaffold(
    selectedDestination: TerminalDestination,
    onDestinationSelected: (TerminalDestination) -> Unit,
    modifier: Modifier = Modifier,
    historyPane: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = PocketTheme.colors
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxSize()) {
        val drawerMode = useTerminalDrawer(maxWidth, fontScale)
        val railWidth = terminalRailWidth(maxWidth)
        val showHistory = maxWidth >= 840.dp && historyPane != null && !drawerMode
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = drawerMode,
            drawerContent = {
                ModalDrawerSheet(drawerContainerColor = colors.rail, drawerContentColor = colors.railInk,
                    windowInsets = WindowInsets.safeDrawing) {
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(12.dp)) {
                        Text("POCKET BOTWIN", style = MaterialTheme.typography.headlineMedium,
                            modifier = Modifier.padding(16.dp))
                        Text("PERSONAL SUPPORT INTERFACE", style = MaterialTheme.typography.labelMedium,
                            color = colors.onRailSelected, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        TerminalDestination.entries.filter { it != TerminalDestination.Settings }.forEach { destination ->
                            NavigationDrawerItem(label = { Text("${destination.code}  ${destination.label}  ${destination.secondaryLabel(LocalPocketPreferences.current.navigationLabelLanguage)}") },
                                selected = destination == selectedDestination,
                                onClick = { scope.launch { drawerState.close() }; onDestinationSelected(destination) },
                                icon = { TerminalDestinationIcon(destination, Modifier.size(24.dp)) },
                                shape = PocketShapes.button,
                                colors = NavigationDrawerItemDefaults.colors(
                                    selectedContainerColor = colors.railSelected, selectedTextColor = colors.onRailSelected,
                                    selectedIconColor = colors.onRailSelected, unselectedContainerColor = Color.Transparent,
                                    unselectedTextColor = colors.railInk, unselectedIconColor = colors.railInk,
                                ))
                        }
                    }
                    HorizontalDivider(color = colors.outline)
                    NavigationDrawerItem(label = { Text("${TerminalDestination.Settings.code}  Settings  ${TerminalDestination.Settings.secondaryLabel(LocalPocketPreferences.current.navigationLabelLanguage)}") }, selected = selectedDestination == TerminalDestination.Settings,
                        onClick = { scope.launch { drawerState.close() }; onDestinationSelected(TerminalDestination.Settings) },
                        modifier = Modifier.padding(12.dp), icon = { TerminalDestinationIcon(TerminalDestination.Settings, Modifier.size(24.dp)) },
                        shape = PocketShapes.button,
                        colors = NavigationDrawerItemDefaults.colors(selectedContainerColor = colors.railSelected,
                            selectedTextColor = colors.onRailSelected, selectedIconColor = colors.onRailSelected,
                            unselectedContainerColor = Color.Transparent, unselectedTextColor = colors.railInk, unselectedIconColor = colors.railInk))
                }
            },
        ) {
            Scaffold(containerColor = colors.canvas, contentColor = colors.ink,
                contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.ime)) { insets ->
                Row(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)) {
                    if (!drawerMode) TerminalRail(selectedDestination, onDestinationSelected,
                        modifier = Modifier.fillMaxHeight(), width = railWidth)
                    if (showHistory) {
                        Surface(Modifier.width(248.dp).fillMaxHeight(), color = colors.surfaceRaised) { historyPane?.invoke() }
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        if (drawerMode) Row(Modifier.fillMaxWidth().background(colors.rail), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { scope.launch { drawerState.open() } },
                                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Open navigation menu" }) {
                                Text("MENU", color = colors.onRailSelected)
                            }
                            Text("${selectedDestination.code}  ${selectedDestination.label}", color = colors.railInk, style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f).padding(end = 12.dp))
                        }
                        CompositionLocalProvider(LocalTerminalDestination provides selectedDestination) {
                            Column(Modifier.fillMaxSize(), content = content)
                        }
                    }
                }
            }
        }
    }
}

/** Scrollable primary destinations; Settings always remains anchored below them. */
@Composable
fun TerminalRail(
    selectedDestination: TerminalDestination,
    onDestinationSelected: (TerminalDestination) -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 68.dp,
) {
    val colors = PocketTheme.colors
    val compact = width < 60.dp
    Surface(modifier.width(width), color = colors.rail, contentColor = colors.railInk) {
        Column(Modifier.fillMaxHeight().selectableGroup()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TerminalDestination.entries.filter { it != TerminalDestination.Settings }.forEach { destination ->
                    RailItem(destination, destination == selectedDestination, compact,
                        onClick = { onDestinationSelected(destination) })
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 9.dp), color = colors.outline, thickness = 1.dp)
            RailItem(TerminalDestination.Settings, selectedDestination == TerminalDestination.Settings, compact,
                onClick = { onDestinationSelected(TerminalDestination.Settings) })
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun RailItem(destination: TerminalDestination, selected: Boolean, compact: Boolean, onClick: () -> Unit) {
    val colors = PocketTheme.colors
    val foreground = if (selected) colors.onRailSelected else colors.railInk
    val bringIntoView=remember {BringIntoViewRequester()}
    LaunchedEffect(selected) {if(selected){withFrameNanos {};bringIntoView.bringIntoView()}}
    Box(Modifier.fillMaxWidth().bringIntoViewRequester(bringIntoView).padding(end = 5.dp).clip(PocketShapes.small)
        .background(if (selected) colors.railSelected else Color.Transparent)
        .testTag("nav-${destination.name.lowercase()}").selectable(selected = selected, role = Role.Tab, onClick = onClick)
        .semantics {
            contentDescription = destination.label
            collectionItemInfo = CollectionItemInfo(destination.ordinal, 1, 0, 1)
        }
        .heightIn(min = if (compact) 64.dp else 86.dp), contentAlignment = Alignment.Center) {
        if (selected) Canvas(Modifier.matchParentSize().clearAndSetSemantics { }) {
            drawRect(colors.accent, size = Size(3.dp.toPx(), size.height))
        }
        Column(Modifier.padding(horizontal = 4.dp, vertical = 12.dp).clearAndSetSemantics { },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(destination.code, color = foreground, style = MaterialTheme.typography.labelSmall)
                TerminalDestinationIcon(destination, Modifier.size(if (compact) 25.dp else 28.dp), foreground)
            }
            if (!compact) {
                Text(destination.label.uppercase(), color = foreground,
                    style = PocketTypography.label.copy(fontSize = 12.sp, lineHeight = 14.sp, letterSpacing = 0.15.sp), textAlign = TextAlign.Center)
                Text(destination.secondaryLabel(LocalPocketPreferences.current.navigationLabelLanguage), color = foreground,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.sp, lineHeight = 12.sp), textAlign = TextAlign.Center)
            }
        }
    }
}

/** Original geometric icons. The enclosing native control owns label, role and selected semantics. */
@Composable
fun TerminalDestinationIcon(destination: TerminalDestination, modifier: Modifier = Modifier, tint: Color = androidx.compose.material3.LocalContentColor.current) {
    Canvas(modifier.clearAndSetSemantics { }) {
        withTransform({ scale(size.width / 24f, size.height / 24f, Offset.Zero) }) {
            val stroke = Stroke(1.65f)
            fun path(vararg points: Pair<Float, Float>, closePath: Boolean = false): Path = Path().apply {
                if (points.isNotEmpty()) moveTo(points[0].first, points[0].second)
                points.drop(1).forEach { lineTo(it.first, it.second) }
                if (closePath) close()
            }
            fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(tint, Offset(x1, y1), Offset(x2, y2), 1.65f)
            when (destination) {
                TerminalDestination.Home -> {
                    drawPath(path(2f to 10f, 12f to 1.5f, 22f to 10f, 22f to 22f, 15f to 22f,
                        15f to 14f, 9f to 14f, 9f to 22f, 2f to 22f, closePath = true), tint)
                }
                TerminalDestination.Calendar -> {
                    drawRect(tint, Offset(3f, 5f), Size(18f, 17f), style = stroke)
                    line(3f, 10f, 21f, 10f); line(7f, 1f, 7f, 7f); line(17f, 1f, 17f, 7f)
                    for (x in listOf(7f, 12f, 17f)) for (y in listOf(14f, 18f)) drawRect(tint, Offset(x - 1, y - 1), Size(2f, 2f))
                }
                TerminalDestination.Lists -> {
                    drawRect(tint, Offset(3f, 2f), Size(18f, 20f), style = stroke)
                    for (y in listOf(7f, 12f, 17f)) { drawRect(tint, Offset(6f, y - 1), Size(2f, 2f)); line(11f, y, 18f, y) }
                }
                TerminalDestination.Shopping -> {
                    drawPath(path(3f to 8f, 21f to 8f, 19f to 22f, 5f to 22f, closePath = true), tint, style = stroke)
                    drawPath(path(7f to 9f, 9f to 2f, 15f to 2f, 17f to 9f), tint, style = stroke)
                }
                TerminalDestination.Meeting -> {
                    drawPath(path(9f to 2f, 15f to 2f, 17f to 4f, 17f to 11f, 15f to 14f, 9f to 14f, 7f to 11f, 7f to 4f, closePath = true), tint, style = stroke)
                    drawPath(path(4f to 10f, 4f to 14f, 8f to 18f, 16f to 18f, 20f to 14f, 20f to 10f), tint, style = stroke)
                    line(12f, 18f, 12f, 22f); line(8f, 22f, 16f, 22f)
                }
                TerminalDestination.Notes -> {
                    drawPath(path(4f to 2f, 15f to 2f, 21f to 8f, 21f to 22f, 4f to 22f, closePath = true), tint, style = stroke)
                    drawPath(path(14f to 2f, 14f to 9f, 21f to 9f), tint, style = stroke)
                    line(8f, 14f, 17f, 14f); line(8f, 18f, 17f, 18f)
                }
                TerminalDestination.Contacts -> {
                    drawCircle(tint, 3.5f, Offset(9f, 7f)); drawCircle(tint, 2.7f, Offset(18f, 8f))
                    drawPath(path(1f to 22f, 1f to 18f, 4f to 14f, 13f to 14f, 17f to 18f, 17f to 22f, closePath = true), tint)
                    drawPath(path(18f to 15f, 21f to 16f, 24f to 19f, 24f to 22f, 19f to 22f, 19f to 18f, closePath = true), tint)
                }
                TerminalDestination.News -> {
                    drawRect(tint, Offset(3f, 3f), Size(18f, 18f), style = stroke)
                    line(6f,7f,18f,7f);line(6f,11f,12f,11f);line(6f,15f,18f,15f);line(6f,18f,18f,18f)
                }
                TerminalDestination.Workout -> {
                    line(4f,12f,20f,12f);line(5f,6f,5f,18f);line(19f,6f,19f,18f)
                    line(2f,9f,2f,15f);line(22f,9f,22f,15f)
                }
                TerminalDestination.Breathing -> {
                    // Paired lung outlines and a branching airway on the shared 24-unit grid.
                    val lungs = Path().apply {
                        moveTo(9f, 5f)
                        cubicTo(6f, 5f, 2f, 12f, 2f, 18f)
                        cubicTo(2f, 22f, 7f, 21f, 10f, 19f)
                        lineTo(10f, 7f)
                        close()
                        moveTo(15f, 5f)
                        cubicTo(18f, 5f, 22f, 12f, 22f, 18f)
                        cubicTo(22f, 22f, 17f, 21f, 14f, 19f)
                        lineTo(14f, 7f)
                        close()
                    }
                    drawPath(lungs, tint, style = stroke)
                    line(12f, 2f, 12f, 10f)
                    drawPath(path(7f to 15f, 12f to 10f, 17f to 15f), tint, style = stroke)
                }
                TerminalDestination.Health -> {
                    drawPath(path(2f to 12f, 6f to 12f, 9f to 4f, 13f to 20f, 17f to 10f, 22f to 10f), tint, style = stroke)
                }
                TerminalDestination.Translate -> {
                    drawRect(tint, Offset(2f, 2f), Size(13f, 14f), style = stroke)
                    line(5f, 6f, 12f, 6f); line(8f, 4f, 8f, 12f)
                    line(5f, 10f, 11f, 10f)
                    drawRect(tint, Offset(10f, 10f), Size(12f, 12f), style = stroke)
                    drawPath(path(13f to 20f, 16f to 12f, 19f to 20f), tint, style = stroke)
                    line(14f,17f,18f,17f)
                }
                TerminalDestination.Lights -> {
                    drawCircle(tint, 7f, Offset(12f, 9f), style = stroke)
                    line(8f,16f,8f,19f);line(16f,16f,16f,19f);line(8f,19f,16f,19f);line(10f,22f,14f,22f)
                }
                TerminalDestination.Transfer -> {
                    drawPath(path(3f to 13f,3f to 21f,21f to 21f,21f to 13f),tint,style=stroke)
                    line(12f,2f,12f,16f)
                    drawPath(path(7f to 11f,12f to 16f,17f to 11f),tint,style=stroke)
                }
                TerminalDestination.PasswordManager -> {
                    drawRect(tint, Offset(4f, 10f), Size(16f, 12f), style = stroke)
                    val shackle = Path().apply {
                        moveTo(7f, 10f); lineTo(7f, 7f)
                        cubicTo(7f, 0.5f, 17f, 0.5f, 17f, 7f); lineTo(17f, 10f)
                    }
                    drawPath(shackle, tint, style = stroke)
                    drawCircle(tint, 1.5f, Offset(12f, 15f)); line(12f, 15f, 12f, 18f)
                }
                TerminalDestination.Skills -> {
                    drawRect(tint, topLeft = Offset(4f, 3f), size = Size(16f, 18f), style = Stroke(1.6f))
                    line(8f, 8f, 16f, 8f); line(8f, 12f, 16f, 12f); line(8f, 16f, 13f, 16f)
                }
                TerminalDestination.Settings -> {
                    val gear = Path()
                    repeat(32) { i ->
                        val angle = (Math.PI * 2 * i / 32 - Math.PI / 2).toFloat()
                        val radius = if (i % 4 == 0 || i % 4 == 3) 10.5f else 8.5f
                        val x = 12f + cos(angle) * radius; val y = 12f + sin(angle) * radius
                        if (i == 0) gear.moveTo(x, y) else gear.lineTo(x, y)
                    }
                    gear.close(); drawPath(gear, tint, style = stroke); drawCircle(tint, 3.5f, Offset(12f, 12f), style = stroke)
                }
            }
        }
    }
}
