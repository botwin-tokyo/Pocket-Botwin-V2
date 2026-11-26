package com.pocketbotwin.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketColorsTest {
    private fun contrast(a: Color, b: Color): Float {
        val first = a.luminance()
        val second = b.luminance()
        return (maxOf(first, second) + .05f) / (minOf(first, second) + .05f)
    }

    @Test fun semanticTextPairsMeetNormalTextContrastInBothThemes() {
        for (colors in listOf(PocketColors.Light, PocketColors.Dark, PocketColors.Unit01, PocketColors.Unit02, PocketColors.Unit03)) {
            val pairs = listOf(
                "body / canvas" to (colors.ink to colors.canvas),
                "body / surface" to (colors.ink to colors.surface),
                "body / raised" to (colors.ink to colors.surfaceRaised),
                "muted / canvas" to (colors.inkMuted to colors.canvas),
                "muted / surface" to (colors.inkMuted to colors.surface),
                "interactive / canvas" to (colors.accentStrong to colors.canvas),
                "interactive / surface" to (colors.accentStrong to colors.surface),
                "rail text" to (colors.railInk to colors.rail),
                "selected rail text" to (colors.onRailSelected to colors.railSelected),
                "bubble text" to (colors.onUserBubble to colors.userBubble),
                "mint button" to (colors.onAccent to colors.accent),
                "error" to (colors.error to colors.errorSurface),
                "warning" to (colors.warning to colors.warningSurface),
                "success" to (colors.success to colors.surface),
            )
            for ((name, pair) in pairs) {
                val ratio = contrast(pair.first, pair.second)
                assertTrue("${if (colors.isDark) "Dark" else "Light"}: $name = $ratio", ratio >= 4.5f)
            }
        }
    }

    @Test fun EssentialOutlinesAndFocusIndicatorsMeetNonTextContrast() {
        for (colors in listOf(PocketColors.Light, PocketColors.Dark, PocketColors.Unit01, PocketColors.Unit02, PocketColors.Unit03)) {
            for (background in listOf(colors.canvas, colors.surface, colors.surfaceRaised)) {
                assertTrue(contrast(colors.outline, background) >= 3f)
                assertTrue(contrast(colors.focus, background) >= 3f)
            }
            assertTrue(contrast(colors.accent, colors.railSelected) >= 3f)
        }
    }
}
