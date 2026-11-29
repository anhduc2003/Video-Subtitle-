package dev.videosub.vi.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.videosub.vi.pipeline.SubtitleBand
import kotlin.math.abs

/**
 * The band, drawn over a real frame: drag the middle to move it, drag an edge to resize it. The
 * dimensions a person sees here are exactly the fractions the pipeline later uses, including after
 * rotation, because the preview frame is upright like the export.
 */
@Composable
fun BandEditor(
    preview: Bitmap?,
    band: SubtitleBand?,
    onBandChange: (SubtitleBand) -> Unit,
    modifier: Modifier = Modifier,
) {
    val aspect = preview?.let { it.width.toFloat() / it.height.toFloat() } ?: (16f / 9f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(aspect.coerceIn(0.4f, 2.6f))
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (preview != null) {
            Image(
                bitmap = preview.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        }
        if (band != null) {
            BandOverlay(band = band, onBandChange = onBandChange, modifier = Modifier.matchParentSize())
        }
    }
}

private enum class DragMode { MOVE, TOP, BOTTOM }

private const val MIN_BAND_HEIGHT = 0.05f

@Composable
private fun BandOverlay(
    band: SubtitleBand,
    onBandChange: (SubtitleBand) -> Unit,
    modifier: Modifier = Modifier,
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var startBand by remember { mutableStateOf(band) }
    var mode by remember { mutableStateOf(DragMode.MOVE) }
    var deltaY by remember { mutableStateOf(0f) }
    val handleRadius = with(LocalDensity.current) { 26.dp.toPx() }

    Canvas(
        modifier = modifier
            .onSizeChanged { canvasSize = it }
            .pointerInput(band, canvasSize) {
                detectDragGestures(
                    onDragStart = { offset ->
                        if (canvasSize.height == 0 || canvasSize.width == 0) return@detectDragGestures
                        startBand = band
                        deltaY = 0f
                        val topPx = band.top * canvasSize.height
                        val bottomPx = band.bottom * canvasSize.height
                        mode = when {
                            abs(offset.y - topPx) <= handleRadius -> DragMode.TOP
                            abs(offset.y - bottomPx) <= handleRadius -> DragMode.BOTTOM
                            else -> DragMode.MOVE
                        }
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        if (canvasSize.height == 0 || canvasSize.width == 0) return@detectDragGestures
                        deltaY += amount.y / canvasSize.height
                        onBandChange(startBand.dragged(mode, deltaY))
                    },
                )
            },
    ) {
        val frameWidth = size.width
        val frameHeight = size.height
        val top = band.top * frameHeight
        val bottom = band.bottom * frameHeight
        val left = band.left * frameWidth
        val right = band.right * frameWidth
        val scrim = Color.Black.copy(alpha = 0.42f)

        drawRect(scrim, Offset.Zero, Size(frameWidth, top))
        drawRect(scrim, Offset(0f, bottom), Size(frameWidth, frameHeight - bottom))
        drawRect(scrim, Offset(0f, top), Size(left, bottom - top))
        drawRect(scrim, Offset(right, top), Size(frameWidth - right, bottom - top))

        drawRoundRect(
            color = Color.White.copy(alpha = 0.92f),
            topLeft = Offset(left, top),
            size = Size(right - left, bottom - top),
            cornerRadius = CornerRadius(10f, 10f),
            style = Stroke(width = 2.dp.toPx()),
        )
        val handleWidth = 44.dp.toPx()
        val handleHeight = 5.dp.toPx()
        listOf(top, bottom).forEach { y ->
            drawRoundRect(
                color = Color.White,
                topLeft = Offset((frameWidth - handleWidth) / 2f, y - handleHeight / 2f),
                size = Size(handleWidth, handleHeight),
                cornerRadius = CornerRadius(handleHeight / 2f, handleHeight / 2f),
            )
        }
    }
}

private fun SubtitleBand.dragged(mode: DragMode, deltaY: Float): SubtitleBand {
    val height = bottom - top
    return when (mode) {
        DragMode.MOVE -> {
            val newTop = (top + deltaY).coerceIn(0f, 1f - height)
            copy(top = newTop, bottom = newTop + height)
        }
        DragMode.TOP -> copy(top = (top + deltaY).coerceIn(0f, bottom - MIN_BAND_HEIGHT))
        DragMode.BOTTOM -> copy(bottom = (bottom + deltaY).coerceIn(top + MIN_BAND_HEIGHT, 1f))
    }.clampToFrame()
}
