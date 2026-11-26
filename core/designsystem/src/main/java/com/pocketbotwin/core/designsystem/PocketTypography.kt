package com.pocketbotwin.core.designsystem

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Local OFL fonts; Android's locale-aware fallback resolves Japanese and other absent glyphs. */
object PocketTypography {
    val condensed = FontFamily(Font(R.font.barlow_condensed_bold, FontWeight.Bold))
    val readable = FontFamily(
        Font(R.font.barlow_regular, FontWeight.Normal),
        Font(R.font.barlow_semibold, FontWeight.SemiBold),
    )
    val display = TextStyle(fontFamily = condensed, fontWeight = FontWeight.Bold, fontSize = 54.sp, lineHeight = 54.sp, letterSpacing = (-0.7).sp)
    val headline = TextStyle(fontFamily = condensed, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 32.sp)
    val label = TextStyle(fontFamily = condensed, fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 18.sp, letterSpacing = 0.8.sp)
    val body = TextStyle(fontFamily = readable, fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 24.sp)
    val material = Typography(
        displayLarge = display.copy(fontSize = 72.sp, lineHeight = 72.sp),
        displayMedium = display,
        displaySmall = display.copy(fontSize = 42.sp, lineHeight = 44.sp),
        headlineLarge = headline.copy(fontSize = 36.sp, lineHeight = 40.sp),
        headlineMedium = headline,
        headlineSmall = headline.copy(fontSize = 24.sp, lineHeight = 28.sp),
        titleLarge = headline.copy(fontSize = 23.sp, lineHeight = 28.sp),
        titleMedium = body.copy(fontWeight = FontWeight.SemiBold, fontSize = 18.sp),
        titleSmall = body.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
        bodyLarge = body,
        bodyMedium = body.copy(fontSize = 15.sp, lineHeight = 21.sp),
        bodySmall = body.copy(fontSize = 13.sp, lineHeight = 18.sp),
        labelLarge = label.copy(fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = 0.25.sp),
        labelMedium = label,
        labelSmall = label.copy(fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.5.sp),
    )
}
