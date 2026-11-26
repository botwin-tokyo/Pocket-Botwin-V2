package com.pocketbotwin.feature.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.pocketbotwin.core.designsystem.LocalPocketPreferences
import kotlin.math.roundToInt

/** Keep controls composed so collapsing the header does not stop active speech or reset dialogs. */
@Composable
internal fun CollapsibleHomeHeader(expanded: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val reduceMotion = LocalPocketPreferences.current.accessibility.reduceMotion
    val fraction by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 240),
        label = "Home header expansion",
    )
    Column(
        Modifier.fillMaxWidth().clipToBounds()
            .then(if (!expanded) Modifier.clearAndSetSemantics {} else Modifier)
            .layout { measurable, constraints ->
                val header = measurable.measure(constraints.copy(minHeight = 0))
                val height = (header.height * fraction).roundToInt()
                layout(header.width, height) { header.placeRelative(0, height - header.height) }
            },
        content = content,
    )
}
