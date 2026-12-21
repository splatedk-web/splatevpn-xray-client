package com.danieldk.splatevpn.ui.components

import android.os.Build
import android.view.View
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.floor
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalView

internal val LocalGlassTransparency = compositionLocalOf { 0f }
internal val LocalGlassBlurEnabled = compositionLocalOf { true }
internal val LocalGlassBackdrop = compositionLocalOf<GlassBackdrop?> { null }

/** Minimum interval between offscreen blur re-captures (~20 Hz for slow ambient motion). */
internal const val BLUR_CAPTURE_MIN_INTERVAL_NANOS = 50_000_000L

/** Only the decorative backdrop is recorded: foreground controls/text are never blurred. */
internal class GlassBackdrop(val blurred: GraphicsLayer, val ownerView: android.view.View, val cropToSample: Boolean = false) {
    var origin by mutableStateOf(Offset.Zero)
    var revision by mutableIntStateOf(0)
        private set
    var ready by mutableStateOf(false)
    var sampleBounds by mutableStateOf<Rect?>(null)
    private var frameNumber = 0
    private var lastBlurRecordNanos = 0L
    private var lastRecordedSize = Size.Zero

    /** Caps expensive offscreen blur passes at ~20 Hz while immediately updating on first frame or resize. */
    fun shouldRecordBlur(size: Size, nowNanos: Long = System.nanoTime()): Boolean {
        if (!ready || size != lastRecordedSize) return true
        return nowNanos - lastBlurRecordNanos >= BLUR_CAPTURE_MIN_INTERVAL_NANOS
    }

    fun markRecorded(size: Size = lastRecordedSize, nowNanos: Long = System.nanoTime()) {
        ready = true
        lastRecordedSize = size
        lastBlurRecordNanos = nowNanos
        // Reading revision here would subscribe the producer to its own writes, redrawing forever.
        revision = ++frameNumber
    }
}

/** Keep the complete blur kernel around the visible dock, at native resolution. */
internal fun dockBlurRegion(sample: Rect?, origin: Offset, size: Size, radius: Float): Rect {
    val bounds = Rect(Offset.Zero, size)
    val requested = sample?.translate(-origin) ?: return bounds
    val padded = requested.inflate(ceil(radius * 3f)).intersect(bounds)
    if (padded.isEmpty) return bounds
    return Rect(floor(padded.left), floor(padded.top), ceil(padded.right), ceil(padded.bottom))
}

/** Records the screen below the dock, excluding the dock itself to avoid feedback. */
@Composable
internal fun rememberDockBackdrop(): Pair<GlassBackdrop?, Modifier> {
    val transparency = LocalGlassTransparency.current
    val blurEnabled = LocalGlassBlurEnabled.current
    if (!blurEnabled || Build.VERSION.SDK_INT < 31 || transparency <= .001f) return null to Modifier
    val view = LocalView.current
    val artwork = LocalGlassBackdrop.current?.takeIf { it.ownerView.rootView === view.rootView }
    val source = rememberGraphicsLayer()
    val blurred = rememberGraphicsLayer()
    val backdrop = remember(blurred, view) { GlassBackdrop(blurred, view, cropToSample = true) }
    val location = remember { IntArray(2) }
    var sourceOrigin by remember { mutableStateOf(Offset.Zero) }
    val radius = with(LocalDensity.current) { (14 + transparency * 14).dp.toPx() }
    blurred.renderEffect = remember(radius) { BlurEffect(radius, radius, TileMode.Clamp) }
    val capture = Modifier.onGloballyPositioned { coordinates ->
        view.getLocationOnScreen(location)
        sourceOrigin = coordinates.positionInRoot() + Offset(location[0].toFloat(), location[1].toFloat())
    }.drawWithContent {
        // Artwork motion also refreshes the composite sampled by the dock.
        @Suppress("UNUSED_VARIABLE") val artworkRevision = artwork?.revision
        val crop = dockBlurRegion(backdrop.sampleBounds, sourceOrigin, size, radius)
        val nowNanos = System.nanoTime()
        if (size.width >= 1f && size.height >= 1f && crop.width >= 1f && crop.height >= 1f && backdrop.shouldRecordBlur(crop.size, nowNanos)) {
            source.record { this@drawWithContent.drawContent() }
            blurred.record(size = IntSize(crop.width.toInt(), crop.height.toInt())) {
                translate(-crop.left, -crop.top) {
                if (artwork?.ready == true) {
                    val delta = artwork.origin - sourceOrigin
                    translate(delta.x, delta.y) { drawLayer(artwork.blurred) }
                }
                drawLayer(source)
                }
            }
            drawLayer(source)
            backdrop.origin = sourceOrigin + crop.topLeft
            backdrop.markRecorded(crop.size, nowNanos)
        } else {
            drawContent()
        }
    }
    return backdrop to capture
}

@Composable
internal fun Modifier.sampleGlassBackdrop(): Modifier {
    if (!LocalGlassBlurEnabled.current || Build.VERSION.SDK_INT < 31) return this
    val backdrop = LocalGlassBackdrop.current ?: return this
    val view = LocalView.current
    // Dialogs inherit composition locals, but their opaque window hides this source.
    // Replaying another window's layer paints unrelated artwork inside dialog controls.
    if (backdrop.ownerView.rootView !== view.rootView) return this
    return this.then(SampleGlassBackdropElement(backdrop, view))
}

private data class SampleGlassBackdropElement(
    val backdrop: GlassBackdrop,
    val view: View
) : ModifierNodeElement<SampleGlassBackdropNode>() {
    override fun create() = SampleGlassBackdropNode(backdrop, view)
    override fun update(node: SampleGlassBackdropNode) {
        if (node.backdrop !== backdrop || node.view !== view) {
            node.backdrop = backdrop
            node.view = view
            node.invalidateDraw()
        }
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "sampleGlassBackdrop"
    }
}

private class SampleGlassBackdropNode(
    var backdrop: GlassBackdrop,
    var view: View
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private val location = IntArray(2)
    private var origin = Offset.Zero

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        view.getLocationOnScreen(location)
        val nextOrigin = coordinates.positionInRoot() + Offset(location[0].toFloat(), location[1].toFloat())
        if (nextOrigin != origin) {
            origin = nextOrigin
            invalidateDraw()
        }
        if (backdrop.cropToSample) {
            val nextBounds = Rect(nextOrigin, Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()))
            if (backdrop.sampleBounds != nextBounds) {
                backdrop.sampleBounds = nextBounds
            }
        }
    }

    override fun ContentDrawScope.draw() {
        @Suppress("UNUSED_VARIABLE") val revision = backdrop.revision
        if (backdrop.ready) {
            val delta = backdrop.origin - origin
            translate(delta.x, delta.y) { drawLayer(backdrop.blurred) }
        }
        drawContent()
    }
}
