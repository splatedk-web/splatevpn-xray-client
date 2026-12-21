package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.ui.theme.AppThemeColors
import com.danieldk.splatevpn.ui.theme.BackdropStyle
import kotlin.math.PI
import kotlin.math.sin

@Composable
internal fun ThemeCharacterArtwork(
    colors: AppThemeColors,
    modifier: Modifier = Modifier,
    phase: () -> Float = { 0f },
    preview: Boolean = false
) {
    val resource = when (colors.backdrop) {
        BackdropStyle.PONY -> R.drawable.theme_pony_characters
        BackdropStyle.BLOOM -> R.drawable.theme_bloom_character
        else -> return
    }
    BoxWithConstraints(modifier) {
        val isWide = !preview && maxWidth > maxHeight * 0.85f
        val bitmap by rememberThemeBitmap(resource, preview)
        val pony = colors.backdrop == BackdropStyle.PONY
        val alignment = if (pony && !preview) Alignment.BottomCenter else Alignment.BottomEnd
        val targetWidth = when {
            preview -> maxWidth * 0.98f
            isWide -> minOf(maxWidth * 0.46f, maxHeight * (if (pony) 0.78f else 0.62f))
            pony -> maxWidth * 0.98f
            else -> maxWidth * 0.83f
        }
        val targetHeight = when {
            preview -> maxHeight * 0.96f
            isWide -> maxHeight * (if (pony) 0.48f else 0.54f)
            pony -> maxHeight * 0.40f
            else -> maxHeight * 0.48f
        }
        bitmap?.let { Image(it, null,
            Modifier.align(alignment)
                .padding(bottom = if (preview) 0.dp else if (isWide) 48.dp else 62.dp)
                .width(targetWidth)
                .height(targetHeight)
                .graphicsLayer {
                    if (!preview) {
                        translationY = sin(phase() * 2f * PI.toFloat() * 2f) * 4.dp.toPx()
                        rotationZ = sin(phase() * 2f * PI.toFloat()) * .35f
                    }
                },
            contentScale = ContentScale.Fit, alignment = alignment,
            alpha = if (preview) .95f else .82f) }
    }
}
