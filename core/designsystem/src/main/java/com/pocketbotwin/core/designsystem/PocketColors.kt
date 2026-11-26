package com.pocketbotwin.core.designsystem

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** Semantic colors. Decorative mint is deliberately not used for small text on cream. */
@Immutable
data class PocketColors(
    val canvas: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val ink: Color,
    val inkMuted: Color,
    val accent: Color,
    val accentStrong: Color,
    val onAccent: Color,
    val outline: Color,
    val outlineSubtle: Color,
    val rail: Color,
    val railInk: Color,
    val railSelected: Color,
    val onRailSelected: Color,
    val userBubble: Color,
    val onUserBubble: Color,
    val error: Color,
    val errorSurface: Color,
    val warning: Color,
    val warningSurface: Color,
    val success: Color,
    val focus: Color,
    val disabledContainer: Color,
    val disabledInk: Color,
    val isDark: Boolean,
) {
    companion object {
        val Light = PocketColors(
            canvas = Color(0xFFF3EFDF), surface = Color(0xFFFAF6E9),
            surfaceRaised = Color(0xFFECE8DA), ink = Color(0xFF202622),
            inkMuted = Color(0xFF555D55), accent = Color(0xFF79CDB0),
            accentStrong = Color(0xFF246B55), onAccent = Color(0xFF162C24),
            outline = Color(0xFF606A61), outlineSubtle = Color(0xFFC2C7B9),
            rail = Color(0xFF222723), railInk = Color(0xFFF3EFDF),
            railSelected = Color(0xFF365A49), onRailSelected = Color(0xFFB2F3D7),
            userBubble = Color(0xFF222723), onUserBubble = Color(0xFFFAF6E9),
            error = Color(0xFF9A342C), errorSurface = Color(0xFFFFE7DE),
            warning = Color(0xFF755212), warningSurface = Color(0xFFF9EBC5),
            success = Color(0xFF246B55), focus = Color(0xFF246B55),
            disabledContainer = Color(0xFFE0E2D6), disabledInk = Color(0xFF646D64),
            isDark = false,
        )
        val Dark = PocketColors(
            canvas = Color(0xFF191F1B), surface = Color(0xFF222B25),
            surfaceRaised = Color(0xFF303B33), ink = Color(0xFFF3EFDF),
            inkMuted = Color(0xFFBEC8BA), accent = Color(0xFF79CDB0),
            accentStrong = Color(0xFF94E0C2), onAccent = Color(0xFF162C24),
            outline = Color(0xFF859586), outlineSubtle = Color(0xFF4D5C4F),
            rail = Color(0xFF111713), railInk = Color(0xFFF3EFDF),
            railSelected = Color(0xFF365A49), onRailSelected = Color(0xFFB2F3D7),
            userBubble = Color(0xFFDDEBDD), onUserBubble = Color(0xFF202622),
            error = Color(0xFFFFB4A6), errorSurface = Color(0xFF48261F),
            warning = Color(0xFFF2CB7C), warningSurface = Color(0xFF3D321D),
            success = Color(0xFF94E0C2), focus = Color(0xFF94E0C2),
            disabledContainer = Color(0xFF334137), disabledInk = Color(0xFF9EAE9E),
            isDark = true,
        )

        val Unit01 = PocketColors(
            canvas = Color(0xFF171222), surface = Color(0xFF241B36),
            surfaceRaised = Color(0xFF342547), ink = Color(0xFFF4EFFA),
            inkMuted = Color(0xFFCBBFDD), accent = Color(0xFFB6EE54),
            accentStrong = Color(0xFFC8FA78), onAccent = Color(0xFF18210A),
            outline = Color(0xFF9F8DB6), outlineSubtle = Color(0xFF564568),
            rail = Color(0xFF100D18), railInk = Color(0xFFF4EFFA),
            railSelected = Color(0xFF4B306A), onRailSelected = Color(0xFFD0FF8A),
            userBubble = Color(0xFF4B306A), onUserBubble = Color(0xFFF4EFFA),
            error = Color(0xFFFFB4A6), errorSurface = Color(0xFF48261F),
            warning = Color(0xFFFFD08A), warningSurface = Color(0xFF3E2A16),
            success = Color(0xFFC8FA78), focus = Color(0xFFC8FA78),
            disabledContainer = Color(0xFF352A43), disabledInk = Color(0xFFAB9ABF),
            isDark = true,
        )

        val Unit02 = PocketColors(
            canvas = Color(0xFF211312), surface = Color(0xFF321C19),
            surfaceRaised = Color(0xFF462620), ink = Color(0xFFFFF2E9),
            inkMuted = Color(0xFFDFC1B7), accent = Color(0xFFFF8E78),
            accentStrong = Color(0xFFFFB49A), onAccent = Color(0xFF30160A),
            outline = Color(0xFFBD9388), outlineSubtle = Color(0xFF70453C),
            rail = Color(0xFF160D0D), railInk = Color(0xFFFFF2E9),
            railSelected = Color(0xFF742C26), onRailSelected = Color(0xFFFFE1B0),
            userBubble = Color(0xFF742C26), onUserBubble = Color(0xFFFFF2E9),
            error = Color(0xFFFFB4A6), errorSurface = Color(0xFF48261F),
            warning = Color(0xFFFFD27D), warningSurface = Color(0xFF3D2C12),
            success = Color(0xFFB7E4A7), focus = Color(0xFFFFD27D),
            disabledContainer = Color(0xFF4A2D27), disabledInk = Color(0xFFC2A199),
            isDark = true,
        )

        val Unit03 = PocketColors(
            canvas = Color(0xFF10151E), surface = Color(0xFF192330),
            surfaceRaised = Color(0xFF263347), ink = Color(0xFFEDF4FF),
            inkMuted = Color(0xFFB7C7DD), accent = Color(0xFF9AC7FF),
            accentStrong = Color(0xFFBCD9FF), onAccent = Color(0xFF101D30),
            outline = Color(0xFF869BB8), outlineSubtle = Color(0xFF41546D),
            rail = Color(0xFF0A0F17), railInk = Color(0xFFEDF4FF),
            railSelected = Color(0xFF283F63), onRailSelected = Color(0xFFE0EDFF),
            userBubble = Color(0xFFBCD9FF), onUserBubble = Color(0xFF101D30),
            error = Color(0xFFFFAAAA), errorSurface = Color(0xFF402127),
            warning = Color(0xFFFF9C9C), warningSurface = Color(0xFF392128),
            success = Color(0xFFA8DDC7), focus = Color(0xFFBCD9FF),
            disabledContainer = Color(0xFF2A3546), disabledInk = Color(0xFF9EADC2),
            isDark = true,
        )
    }
}
