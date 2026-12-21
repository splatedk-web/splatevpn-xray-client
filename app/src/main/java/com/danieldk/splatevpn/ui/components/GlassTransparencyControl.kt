package com.danieldk.splatevpn.ui.components

import com.danieldk.splatevpn.ui.components.SplateTextButton as TextButton
import com.danieldk.splatevpn.ui.components.SplateSwitch as Switch

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import kotlin.math.roundToInt

@Composable
internal fun GlassTransparencyControl(
    value: Float,
    onPreview: (Float) -> Unit,
    onCommit: () -> Unit,
    onReset: () -> Unit,
    blurEnabled: Boolean,
    onBlurChange: (Boolean) -> Unit
) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    Column(
        Modifier.fillMaxWidth().liquidGlass(cornerRadius = 18).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SplateGlassSlider(
            value = value,
            onValueChange = onPreview,
            onValueChangeFinished = onCommit,
            label = strings.glassTransparencyTitle,
            valueLabel = "${(value * 100).roundToInt()}%",
            startCaption = strings.glassMoreSolid,
            endCaption = strings.glassMoreClear,
            modifier = Modifier.testTag("glassTransparencySlider")
        )
        Text(strings.glassTransparencySubtitle, color = colors.textSecondary, fontSize = 11.sp, lineHeight = 16.sp)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(strings.glassBlurTitle, color = colors.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(strings.glassBlurSubtitle, color = colors.textSecondary, fontSize = 10.sp, lineHeight = 14.sp)
            }
            Switch(
                checked = blurEnabled,
                onCheckedChange = onBlurChange,
                enabled = android.os.Build.VERSION.SDK_INT >= 31,
                modifier = Modifier.semantics { contentDescription = strings.glassBlurTitle }
            )
        }
        if (android.os.Build.VERSION.SDK_INT < 31) {
            Text(strings.glassLegacyHint, color = colors.textSecondary, fontSize = 10.sp)
        }
        if (value > .005f) {
            TextButton(onClick = onReset, contentPadding = PaddingValues(horizontal = 0.dp)) {
                Text(strings.glassDefault, fontSize = 11.sp)
            }
        }
    }
}
