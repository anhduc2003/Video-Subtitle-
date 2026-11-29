package dev.videosub.vi.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.videosub.vi.pipeline.SubtitleBand
import dev.videosub.vi.ui.theme.LocalAppColors
import dev.videosub.vi.ui.theme.VType
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A video in a rounded frame: the picture is fitted, never cropped, and the letterbox is part of the
 * card. Everything drawn on top (the subtitle band, the compare divider) lives in the fitted rect,
 * so a fraction of the frame means the same thing here as it does in the renderer.
 */
@Composable
fun VideoStage(
    aspectRatio: Float,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    overlay: @Composable BoxScope.() -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = LocalAppColors.current
    val ratio = aspectRatio.coerceIn(0.35f, 2.4f)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(colors.videoBase)
            .border(1.dp, colors.hairline, RoundedCornerShape(cornerRadius)),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .aspectRatio(ratio),
        ) {
            content()
            overlay()
        }
    }
}

/**
 * The detected band over the preview. Drag the middle to move it, drag a corner to resize it: the
 * handles are drawn at the corners because that is where a person's thumb expects to grab a box.
 */
@Composable
fun BandOverlay(
    band: SubtitleBand,
    onBandChange: (SubtitleBand) -> Unit,
    modifier: Modifier = Modifier,
    editable: Boolean = true,
) {
    val colors = LocalAppColors.current
    var grab = GrabMode.MOVE
    var startBand = band
    var frame = Size.Zero

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(band, editable) {
                if (!editable) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    frame = Size(size.width.toFloat(), size.height.toFloat())
                    if (frame.width <= 0f || frame.height <= 0f) return@awaitEachGesture
                    startBand = band
                    grab = grabModeAt(down.position, band, frame, 44.dp.toPx())
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        change.consume()
                        onBandChange(startBand.draggedBy(grab, change.position, down.position, frame))
                    }
                }
            },
    ) {
        val left = band.left * size.width
        val top = band.top * size.height
        val right = band.right * size.width
        val bottom = band.bottom * size.height
        val bandWidth = (right - left).coerceAtLeast(1f)
        val bandHeight = (bottom - top).coerceAtLeast(1f)
        val scrim = Color.Black.copy(alpha = 0.46f)

        drawRect(scrim, Offset.Zero, Size(size.width, top))
        drawRect(scrim, Offset(0f, bottom), Size(size.width, size.height - bottom))
        drawRect(scrim, Offset(0f, top), Size(left, bandHeight))
        drawRect(scrim, Offset(right, top), Size(size.width - right, bandHeight))

        drawRoundRect(
            brush = Brush.verticalGradient(
                listOf(colors.accent.copy(alpha = 0.18f), colors.accentWarm.copy(alpha = 0.11f)),
                startY = top,
                endY = bottom,
            ),
            topLeft = Offset(left, top),
            size = Size(bandWidth, bandHeight),
            cornerRadius = CornerRadius(10.dp.toPx()),
        )
        drawRoundRect(
            color = colors.accent.copy(alpha = 0.95f),
            topLeft = Offset(left, top),
            size = Size(bandWidth, bandHeight),
            cornerRadius = CornerRadius(10.dp.toPx()),
            style = Stroke(width = 1.5.dp.toPx()),
        )

        if (editable) {
            val handle = 7.dp.toPx()
            val ring = Color.Black.copy(alpha = 0.55f)
            listOf(
                Offset(left, top), Offset(right, top),
                Offset(left, bottom), Offset(right, bottom),
            ).forEach { corner ->
                drawCircle(color = ring, radius = handle + 3.dp.toPx(), center = corner)
                drawCircle(color = colors.accent, radius = handle, center = corner)
                drawCircle(
                    color = Color.Black.copy(alpha = 0.30f),
                    radius = handle * 0.36f,
                    center = corner,
                )
            }
        }
    }
}

private enum class GrabMode { MOVE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

private fun grabModeAt(position: Offset, band: SubtitleBand, frame: Size, radius: Float): GrabMode {
    val corners = listOf(
        GrabMode.TOP_LEFT to Offset(band.left * frame.width, band.top * frame.height),
        GrabMode.TOP_RIGHT to Offset(band.right * frame.width, band.top * frame.height),
        GrabMode.BOTTOM_LEFT to Offset(band.left * frame.width, band.bottom * frame.height),
        GrabMode.BOTTOM_RIGHT to Offset(band.right * frame.width, band.bottom * frame.height),
    )
    val nearest = corners.minByOrNull { (_, offset) ->
        hypot((position.x - offset.x).toDouble(), (position.y - offset.y).toDouble())
    } ?: return GrabMode.MOVE
    val (mode, offset) = nearest
    val distance = hypot((position.x - offset.x).toDouble(), (position.y - offset.y).toDouble())
    return if (distance <= radius) mode else GrabMode.MOVE
}

private fun SubtitleBand.draggedBy(
    mode: GrabMode,
    position: Offset,
    origin: Offset,
    frame: Size,
): SubtitleBand {
    if (frame.width <= 0f || frame.height <= 0f) return this
    val dx = (position.x - origin.x) / frame.width
    val dy = (position.y - origin.y) / frame.height
    val minWidth = 0.12f
    val minHeight = 0.03f
    val moved = when (mode) {
        GrabMode.MOVE -> {
            val width = (right - left)
            val height = (bottom - top)
            val newLeft = (left + dx).coerceIn(0f, 1f - width)
            val newTop = (top + dy).coerceIn(0f, 1f - height)
            copy(left = newLeft, top = newTop, right = newLeft + width, bottom = newTop + height)
        }
        GrabMode.TOP_LEFT -> copy(
            left = (left + dx).coerceIn(0f, right - minWidth),
            top = (top + dy).coerceIn(0f, bottom - minHeight),
        )
        GrabMode.TOP_RIGHT -> copy(
            right = (right + dx).coerceIn(left + minWidth, 1f),
            top = (top + dy).coerceIn(0f, bottom - minHeight),
        )
        GrabMode.BOTTOM_LEFT -> copy(
            left = (left + dx).coerceIn(0f, right - minWidth),
            bottom = (bottom + dy).coerceIn(top + minHeight, 1f),
        )
        GrabMode.BOTTOM_RIGHT -> copy(
            right = (right + dx).coerceIn(left + minWidth, 1f),
            bottom = (bottom + dy).coerceIn(top + minHeight, 1f),
        )
    }
    return moved
}

/**
 * Before/after: the translated frame sits on top, the original is revealed from the left as the
 * handle moves. Pressing without moving shows the original for as long as the finger is down, which
 * is the fastest way to answer "did it change anything?".
 */
@Composable
fun CompareFrame(
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    onHoldChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    before: @Composable BoxScope.() -> Unit,
    after: @Composable BoxScope.() -> Unit,
) {
    val colors = LocalAppColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(colors.videoBase)
            .border(1.dp, colors.hairline, RoundedCornerShape(cornerRadius))
            .pointerInput(Unit) {
                val slop = 6.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    onHoldChange(true)
                    var startX = down.position.x
                    var dragging = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if (!dragging && abs(change.position.x - startX) > slop) {
                            dragging = true
                            onHoldChange(false)
                        }
                        if (dragging) {
                            onFractionChange((change.position.x / size.width.toFloat()).coerceIn(0.02f, 0.98f))
                        }
                        change.consume()
                    }
                    onHoldChange(false)
                }
            },
    ) {
        Box(Modifier.fillMaxSize()) { after() }
        Box(
            Modifier
                .fillMaxSize()
                .drawWithContent {
                    clipRect(right = size.width * fraction.coerceIn(0f, 1f)) {
                        this@drawWithContent.drawContent()
                    }
                },
        ) { before() }

        Canvas(Modifier.fillMaxSize()) {
            val edge = size.width * fraction.coerceIn(0f, 1f)
            // The split lives at `edge`; the grabber stays whole even when the split sits on an edge,
            // otherwise the control clips itself at exactly the position it starts from.
            val x = edge.coerceIn(26.dp.toPx(), size.width - 26.dp.toPx())
            drawLine(
                color = Color.Black.copy(alpha = 0.35f),
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 6.dp.toPx(),
            )
            drawLine(
                color = Color.White.copy(alpha = 0.92f),
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 2.dp.toPx(),
            )
            val center = Offset(x, size.height / 2f)
            drawCircle(color = Color.White.copy(alpha = 0.92f), radius = 17.dp.toPx(), center = center)
            val arrow = 5.dp.toPx()
            drawPath(
                path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(center.x - arrow * 1.6f, center.y)
                    lineTo(center.x - arrow * 0.3f, center.y - arrow)
                    lineTo(center.x - arrow * 0.3f, center.y + arrow)
                    close()
                },
                color = Color(0xFF16120E),
            )
            drawPath(
                path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(center.x + arrow * 1.6f, center.y)
                    lineTo(center.x + arrow * 0.3f, center.y - arrow)
                    lineTo(center.x + arrow * 0.3f, center.y + arrow)
                    close()
                },
                color = Color(0xFF16120E),
            )
        }

        if (fraction > 0.06f) {
            Text(
                text = "Gốc",
                style = VType.caption,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(50))
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            )
        }
        Text(
            text = "Đã dịch",
            style = VType.caption,
            color = Color(0xFF1B1004),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp)
                .background(colors.accent.copy(alpha = 0.92f), RoundedCornerShape(50))
                .padding(horizontal = 9.dp, vertical = 4.dp),
        )
    }
}

/** Shared image scale for stills, so the two halves of the compare line up exactly. */
val FrameContentScale: ContentScale = ContentScale.Crop
