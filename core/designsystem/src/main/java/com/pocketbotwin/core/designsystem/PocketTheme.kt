package com.pocketbotwin.core.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.luminance

val LocalPocketPreferences = staticCompositionLocalOf { com.pocketbotwin.core.model.Preferences() }

private val LocalPocketColors = staticCompositionLocalOf { PocketColors.Light }

object PocketTheme {
    val colors: PocketColors
        @Composable @ReadOnlyComposable get() = LocalPocketColors.current
}

/** Explicit first-install light default; the composition root resolves follow-system preferences. */
@Composable
fun PocketTheme(dark: Boolean = false, preferences: com.pocketbotwin.core.model.Preferences = com.pocketbotwin.core.model.Preferences(), content: @Composable () -> Unit) {
    val colors = when(preferences.theme) {
        com.pocketbotwin.core.model.ThemeMode.EVA_UNIT_01 -> PocketColors.Unit01
        com.pocketbotwin.core.model.ThemeMode.EVA_UNIT_02 -> PocketColors.Unit02
        com.pocketbotwin.core.model.ThemeMode.EVA_UNIT_03 -> PocketColors.Unit03
        else -> if(dark) PocketColors.Dark else PocketColors.Light
    }
    val scheme = if (colors.isDark) darkColorScheme() else lightColorScheme()
    CompositionLocalProvider(LocalPocketColors provides colors, LocalPocketPreferences provides preferences) {
        MaterialTheme(
            colorScheme = scheme.copy(
                primary = colors.accentStrong,
                onPrimary = if (colors.isDark) colors.onAccent else colors.surface,
                primaryContainer = colors.accent,
                onPrimaryContainer = colors.onAccent,
                secondary = colors.accentStrong,
                onSecondary = if (colors.isDark) colors.onAccent else colors.surface,
                secondaryContainer = colors.surfaceRaised,
                onSecondaryContainer = colors.ink,
                tertiary = colors.warning,
                onTertiary = colors.canvas,
                tertiaryContainer = colors.warningSurface,
                onTertiaryContainer = colors.warning,
                background = colors.canvas,
                onBackground = colors.ink,
                surface = colors.surface,
                onSurface = colors.ink,
                surfaceVariant = colors.surfaceRaised,
                onSurfaceVariant = colors.inkMuted,
                surfaceTint = colors.accentStrong,
                surfaceBright = colors.surfaceRaised,
                surfaceDim = colors.canvas,
                surfaceContainerLowest = colors.canvas,
                surfaceContainerLow = colors.surface,
                surfaceContainer = colors.surface,
                surfaceContainerHigh = colors.surfaceRaised,
                surfaceContainerHighest = colors.surfaceRaised,
                outline = colors.outline,
                outlineVariant = colors.outlineSubtle,
                error = colors.error,
                onError = if (colors.isDark) colors.errorSurface else colors.surface,
                errorContainer = colors.errorSurface,
                onErrorContainer = colors.error,
                inverseSurface = colors.userBubble,
                inverseOnSurface = colors.onUserBubble,
                inversePrimary = if(colors.userBubble.luminance()>.5f) colors.onUserBubble
                    else if(colors.isDark) colors.accentStrong else PocketColors.Dark.accentStrong,
            ),
            typography = PocketTypography.material,
            shapes = PocketShapes.material,
            content = content,
        )
    }
}
