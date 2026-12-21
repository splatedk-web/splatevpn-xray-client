package com.danieldk.splatevpn.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import com.danieldk.splatevpn.ui.theme.LocalUiPerformanceSettings

// Keep a single text layout and accessibility node. Only the changing digit cells move.
@Composable
fun RollingCounterText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight = FontWeight.Bold,
    fontFamily: FontFamily = FontFamily.Monospace,
    letterSpacing: TextUnit = TextUnit.Unspecified
) {
    val enabled = LocalUiPerformanceSettings.current.animationsEnabled
    val counter = remember(enabled) { CounterLayout() }
    val roll = counter.roll
    LaunchedEffect(roll) {
        if (roll != null) {
            roll.progress.animateTo(1f, tween(280, easing = FastOutSlowInEasing))
            if (counter.roll === roll) counter.roll = null
        }
    }

    Text(
        text = text, color = color, fontSize = fontSize, fontWeight = fontWeight,
        fontFamily = fontFamily, letterSpacing = letterSpacing,
        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (enabled) counter.update(it) },
        modifier = modifier.drawWithContent {
            val motion = counter.roll
            if (motion == null) {
                drawContent()
            } else {
                val offset = motion.travel * motion.progress.value
                clipPath(motion.cells, ClipOp.Difference) { this@drawWithContent.drawContent() }
                clipPath(motion.cells) {
                    translate(top = -offset) { drawText(motion.previous, color = color) }
                    translate(top = motion.travel - offset) { this@drawWithContent.drawContent() }
                }
            }
        }
    )
}

private class DigitRoll(val previous: TextLayoutResult, val cells: Path, val travel: Float) {
    val progress = Animatable(0f)
}

private class CounterLayout {
    private var last: TextLayoutResult? = null
    var roll by mutableStateOf<DigitRoll?>(null)

    fun update(next: TextLayoutResult) {
        val old = last
        last = next
        if (old == null) return
        val before = old.layoutInput.text.text
        val after = next.layoutInput.text.text
        if (before == after && old.size == next.size) return
        roll = null
        // A unit or format change (e.g. 59:59 → 01:00:00) uses the new layout immediately.
        if (before.length != after.length || old.size != next.size ||
            old.hasVisualOverflow || next.hasVisualOverflow || old.firstBaseline != next.firstBaseline
        ) return
        val em = with(next.layoutInput.density) { next.layoutInput.style.fontSize.toPx() }
        val top = (next.firstBaseline - em * 0.94f).coerceAtLeast(0f)
        val bottom = (next.firstBaseline + em * 0.22f).coerceAtMost(next.size.height.toFloat())
        val cells = Path()
        for (i in after.indices) {
            if (before[i] == after[i]) continue
            if (!before[i].isDigit() || !after[i].isDigit()) return
            val bounds = next.getBoundingBox(i)
            if (bounds != old.getBoundingBox(i)) return
            cells.addRect(Rect(bounds.left, top, bounds.right, bottom))
        }
        if (!cells.isEmpty) roll = DigitRoll(old, cells, bottom - top)
    }
}
