package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

internal object CalculatorEngine {
    fun evaluate(left: String, op: String, right: String): String {
        val a = left.toBigDecimalOrNull() ?: return "0"
        val b = right.toBigDecimalOrNull() ?: return left
        val res = try {
            when (op) {
                "+" -> a.add(b)
                "-" -> a.subtract(b)
                "×" -> a.multiply(b)
                "÷" -> if (b.compareTo(BigDecimal.ZERO) == 0) return "Error"
                    else a.divide(b, 8, RoundingMode.HALF_UP)
                else -> b
            }
        } catch (_: Exception) {
            return "Error"
        }
        return res.round(MathContext(10)).stripTrailingZeros().toPlainString()
    }
}

/**
 * Fully functional Calculator cover screen for Stealth Mode (#24).
 * Entering [secretCode] and pressing "=" unlocks the real app.
 */
@Composable
fun StealthCalculatorGate(
    secretCode: String,
    duressCode: String = "",
    onUnlock: () -> Unit,
    onDuress: () -> Unit = {}
) {
    var display by remember { mutableStateOf("0") }
    var accumulator by remember { mutableStateOf<String?>(null) }
    var pendingOp by remember { mutableStateOf<String?>(null) }
    var resetOnNextDigit by remember { mutableStateOf(false) }

    fun pressDigit(d: String) {
        if (display == "Error" || resetOnNextDigit) {
            display = if (d == ".") "0." else d
            resetOnNextDigit = false
            return
        }
        if (d == "." && "." in display) return
        display = if (display == "0" && d != ".") d else (display + d).take(14)
    }

    fun pressOp(op: String) {
        if (display == "Error") return
        if (accumulator != null && pendingOp != null && !resetOnNextDigit) {
            val evaluated = CalculatorEngine.evaluate(accumulator!!, pendingOp!!, display)
            display = evaluated
            accumulator = if (evaluated == "Error") null else evaluated
        } else {
            accumulator = display
        }
        pendingOp = op
        resetOnNextDigit = true
    }

    fun pressEquals() {
        val normalizedSecret = secretCode.filter { it.isDigit() }.ifEmpty { "1337" }
        val normalizedDuress = duressCode.filter { it.isDigit() }
        if (pendingOp == null && normalizedDuress.isNotEmpty() && display == normalizedDuress) {
            onDuress()
            return
        }
        if (pendingOp == null && display == normalizedSecret) {
            onUnlock()
            return
        }
        if (accumulator != null && pendingOp != null) {
            display = CalculatorEngine.evaluate(accumulator!!, pendingOp!!, display)
            accumulator = null
            pendingOp = null
            resetOnNextDigit = true
        }
    }

    fun pressClear() {
        display = "0"
        accumulator = null
        pendingOp = null
        resetOnNextDigit = false
    }

    fun pressBackspace() {
        if (display == "Error" || resetOnNextDigit) {
            display = "0"
            resetOnNextDigit = false
        } else {
            display = if (display.length <= 1) "0" else display.dropLast(1)
        }
    }

    fun pressPercent() {
        val v = display.toBigDecimalOrNull() ?: return
        display = v.divide(BigDecimal(100), 8, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }

    val darkSystem = androidx.compose.foundation.isSystemInDarkTheme()
    val bg = if (darkSystem) Color(0xFF0E0E10) else Color(0xFFF4F5F7)
    val numBg = if (darkSystem) Color(0xFF232327) else Color(0xFFFFFFFF)
    val fnBg = if (darkSystem) Color(0xFF3A3A42) else Color(0xFFE2E5EC)
    val opBg = Color(0xFFF59E0B)
    val primaryInk = if (darkSystem) Color.White else Color(0xFF111827)
    val secondaryInk = if (darkSystem) Color(0xFF9CA3AF) else Color(0xFF6B7280)
    val dynamicFontSize = when {
        display.length >= 12 -> 32.sp
        display.length >= 9 -> 42.sp
        else -> 56.sp
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .systemBarsPadding()
            .padding(horizontal = 18.dp, vertical = 20.dp)
            .testTag("stealth_calculator_gate"),
        verticalArrangement = Arrangement.Bottom
    ) {
        if (accumulator != null && pendingOp != null) {
            Text(
                text = "$accumulator $pendingOp",
                color = secondaryInk,
                fontSize = 22.sp,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
            )
        }
        Text(
            text = display,
            color = primaryInk,
            fontSize = dynamicFontSize,
            fontWeight = FontWeight.Light,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 16.dp)
                .testTag("stealth_calc_display")
        )

        val rows = listOf(
            listOf("C", "⌫", "%", "÷"),
            listOf("7", "8", "9", "×"),
            listOf("4", "5", "6", "-"),
            listOf("1", "2", "3", "+"),
            listOf("0", ".", "=")
        )

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in rows) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    for (key in row) {
                        val weight = if (key == "0") 2f else 1f
                        val buttonColor = when (key) {
                            "C", "⌫", "%" -> fnBg
                            "÷", "×", "-", "+", "=" -> opBg
                            else -> numBg
                        }
                        val textColor = when (key) {
                            "÷", "×", "-", "+", "=" -> Color.White
                            else -> primaryInk
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(weight)
                                .height(72.dp)
                                .clip(CircleShape)
                                .background(buttonColor)
                                .clickable {
                                    when (key) {
                                        "C" -> pressClear()
                                        "⌫" -> pressBackspace()
                                        "%" -> pressPercent()
                                        "÷", "×", "-", "+" -> pressOp(key)
                                        "=" -> pressEquals()
                                        else -> pressDigit(key)
                                    }
                                }
                                .testTag("calc_key:$key")
                        ) {
                            Text(
                                text = key,
                                color = textColor,
                                fontSize = 26.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}
