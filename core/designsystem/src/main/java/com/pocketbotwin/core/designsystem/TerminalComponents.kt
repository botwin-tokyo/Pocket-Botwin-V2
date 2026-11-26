package com.pocketbotwin.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Native Surface with a geometric cut outline. Its content is never rasterized. */
@Composable
fun ClippedPanel(
    modifier: Modifier = Modifier,
    containerColor: Color = PocketTheme.colors.surface,
    contentColor: Color = PocketTheme.colors.ink,
    borderColor: Color = PocketTheme.colors.outline,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val panelContent: @Composable () -> Unit = {
        Column(Modifier.padding(contentPadding), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
    if (onClick == null) {
        Surface(modifier, shape = PocketShapes.panel, color = containerColor, contentColor = contentColor,
            border = BorderStroke(1.dp, borderColor), content = panelContent)
    } else {
        Surface(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), shape = PocketShapes.panel,
            color = containerColor, contentColor = contentColor, border = BorderStroke(1.dp, borderColor), content = panelContent)
    }
}

@Composable
fun SectionHeader(
    title: String,
    subtitle: String? = null,
    code: String? = LocalTerminalDestination.current?.code,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = PocketTheme.colors
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 8.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title, style = if (compact) MaterialTheme.typography.headlineMedium else PocketTypography.display,
                    color = colors.accentStrong, modifier = Modifier.semantics { heading() })
                if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
            }
            PageNumberBadge(code)
        }
        Canvas(Modifier.fillMaxWidth().height(3.dp).clearAndSetSemantics { }) {
            drawLine(colors.accent, Offset.Zero, Offset(size.width, 0f), strokeWidth = 2.dp.toPx())
        }
    }
}

/** The selected navigation destination owns the number, including on its nested screens. */
@Composable
fun PageNumberBadge(code: String? = LocalTerminalDestination.current?.code) {
    if (code.isNullOrBlank()) return
    val color = PocketTheme.colors.accentStrong
    Surface(shape = PocketShapes.small, color = Color.Transparent, border = BorderStroke(1.dp, color)) {
        Text(code, color = color, style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp))
    }
}

/** A short decorative rule; no state or interaction is conveyed only by this pattern. */
@Composable
fun HazardDivider(modifier: Modifier = Modifier) {
    val colors = PocketTheme.colors
    Canvas(modifier.fillMaxWidth().height(10.dp).clip(PocketShapes.small).clearAndSetSemantics { }) {
        val unit = 14.dp.toPx()
        val hazardWidth = size.width * 0.58f
        var x = -unit
        while (x < hazardWidth) {
            val path = Path().apply {
                moveTo(x, size.height); lineTo(x + size.height, 0f)
                lineTo(x + size.height + unit * 0.62f, 0f); lineTo(x + unit * 0.62f, size.height); close()
            }
            drawPath(path, colors.ink)
            x += unit
        }
        val accentPath = Path().apply {
            moveTo(hazardWidth, size.height); lineTo(hazardWidth + size.height, 0f)
            lineTo(size.width, 0f); lineTo(size.width, 2.dp.toPx())
            lineTo(hazardWidth + size.height + 2.dp.toPx(), 2.dp.toPx())
            lineTo(hazardWidth + 2.dp.toPx(), size.height); close()
        }
        drawPath(accentPath, colors.accent)
    }
}

enum class ConnectionVisualState { NotConfigured, Connecting, Connected, Offline, Error }

@Composable
fun ConnectionBadge(
    label: String,
    detail: String? = null,
    state: ConnectionVisualState = ConnectionVisualState.Offline,
    modifier: Modifier = Modifier,
) {
    val colors = PocketTheme.colors
    val color = when (state) {
        ConnectionVisualState.Connected -> colors.success
        ConnectionVisualState.Connecting -> colors.warning
        ConnectionVisualState.Error -> colors.error
        ConnectionVisualState.NotConfigured, ConnectionVisualState.Offline -> colors.inkMuted
    }
    Row(modifier.semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Canvas(Modifier.size(9.dp).clearAndSetSemantics { }) { drawCircle(color) }
        Column {
            Text(label, style = MaterialTheme.typography.labelMedium, color = color)
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.inkMuted)
        }
    }
}

@Composable
fun InlineError(message: String, onRetry: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    val colors = PocketTheme.colors
    ClippedPanel(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        containerColor = colors.errorSurface, contentColor = colors.error, borderColor = colors.error,
        contentPadding = PaddingValues(12.dp)) {
        Text(message, style = MaterialTheme.typography.bodyMedium)
        if (onRetry != null) TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) { Text("Retry") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfirmationSheet(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmLabel: String = "Confirm",
    dismissLabel: String = "Cancel",
    destructive: Boolean = false,
) {
    val colors = PocketTheme.colors
    ModalBottomSheet(onDismissRequest = onDismiss, shape = PocketShapes.sheet, containerColor = colors.surface,
        contentColor = colors.ink) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
            Text(message, style = MaterialTheme.typography.bodyLarge)
            Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = PocketShapes.button,
                colors = ButtonDefaults.buttonColors(containerColor = if (destructive) colors.error else colors.accentStrong,
                    contentColor = if (destructive && colors.isDark) colors.errorSurface else if (colors.isDark) colors.onAccent else colors.surface)) {
                Text(confirmLabel)
            }
            OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = PocketShapes.button) {
                Text(dismissLabel)
            }
        }
    }
}

@Composable
fun EmptyState(
    title: String,
    description: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    ClippedPanel(modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp)) {
        Text("READY WHEN YOU ARE", style = MaterialTheme.typography.labelMedium, color = PocketTheme.colors.accentStrong)
        Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        Text(description, style = MaterialTheme.typography.bodyLarge, color = PocketTheme.colors.inkMuted)
        if (actionLabel != null && onAction != null) SuggestionButton(actionLabel, onAction, Modifier.fillMaxWidth())
    }
}

@Composable
fun TerminalTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    isError: Boolean = false,
    supportingText: String? = null,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
) {
    val colors = PocketTheme.colors
    OutlinedTextField(value = value, onValueChange = onValueChange,
        modifier = modifier.heightIn(min = 56.dp),
        label = label?.let { { Text(it) } },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = supportingText?.let { { Text(it) } },
        isError = isError, singleLine = singleLine, minLines = minLines, maxLines = maxLines,
        shape = PocketShapes.button, textStyle = MaterialTheme.typography.bodyLarge,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.ink, unfocusedTextColor = colors.ink,
            focusedBorderColor = colors.focus, unfocusedBorderColor = colors.outline,
            focusedContainerColor = colors.surface, unfocusedContainerColor = colors.surface,
            focusedPlaceholderColor = colors.inkMuted, unfocusedPlaceholderColor = colors.inkMuted,
            focusedLabelColor = colors.accentStrong, unfocusedLabelColor = colors.inkMuted,
            cursorColor = colors.focus,
        ))
}

@Composable
fun SuggestionButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = PocketTheme.colors
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp),
        shape = PocketShapes.button, border = BorderStroke(1.dp, if (enabled) colors.outline else colors.outlineSubtle),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.ink, disabledContentColor = colors.disabledInk,
            disabledContainerColor = colors.disabledContainer)) {
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(10.dp))
        Canvas(Modifier.size(12.dp).clearAndSetSemantics { }) {
            val stroke = 1.5.dp.toPx()
            drawLine(if (enabled) colors.ink else colors.disabledInk, Offset(size.width * .25f, 0f), Offset(size.width * .75f, size.height * .5f), stroke, StrokeCap.Square)
            drawLine(if (enabled) colors.ink else colors.disabledInk, Offset(size.width * .75f, size.height * .5f), Offset(size.width * .25f, size.height), stroke, StrokeCap.Square)
        }
    }
}
