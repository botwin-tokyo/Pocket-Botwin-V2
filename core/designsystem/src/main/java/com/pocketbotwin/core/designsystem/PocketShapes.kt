package com.pocketbotwin.core.designsystem

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

object PocketShapes {
    val panel = CutCornerShape(topStart = 10.dp, topEnd = 10.dp, bottomEnd = 10.dp, bottomStart = 10.dp)
    val button = CutCornerShape(8.dp)
    val small = CutCornerShape(4.dp)
    val sheet = CutCornerShape(topStart = 18.dp, topEnd = 18.dp)
    val material = Shapes(extraSmall = small, small = small, medium = button, large = panel, extraLarge = sheet)
}

object PocketSpacing {
    val hairline = 1.dp
    val small = 8.dp
    val medium = 16.dp
    val large = 24.dp
    val minimumTouchTarget = 48.dp
}
