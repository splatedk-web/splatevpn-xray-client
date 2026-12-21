package com.danieldk.splatevpn.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun FloatingServerListPanel(
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
    content: @Composable () -> Unit
) {
    Column(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().testTag("serverFloatingTabs")) { header() }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithCache {
                    // Dissolve scrolled items cleanly as they pass under the pinned tabs instead of hard-slicing them.
                    val fadeHeightPx = minOf(15.dp.toPx(), size.height * 0.14f)
                    val fadeBrush = if (fadeHeightPx > 0f) {
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.50f to Color.Black.copy(alpha = 0.60f),
                            1f to Color.Black,
                            startY = 0f,
                            endY = fadeHeightPx
                        )
                    } else null
                    onDrawWithContent {
                        drawContent()
                        if (fadeBrush != null) {
                            drawRect(brush = fadeBrush, blendMode = BlendMode.DstIn)
                        }
                    }
                }
                .testTag("serverListUnderlay")
        ) { content() }
    }
}
