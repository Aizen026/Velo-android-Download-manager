package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.data.model.DownloadSegmentEntity
import com.example.data.model.SegmentStatus
import com.example.engine.LiveSegmentSnapshot
import com.example.ui.theme.LocalGlassColors

/**
 * Multi-lane chunk visualizer plotting every byte-range segment proportionally across the file.
 * Active lanes animate with a subtle velocity shimmer and split lanes highlight cleanly.
 */
@Composable
fun StreamLaneBar(
    totalBytes: Long,
    fallbackProgress: Float,
    liveSegments: List<LiveSegmentSnapshot>,
    persistedSegments: List<DownloadSegmentEntity>,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    barHeight: Dp = 10.dp
) {
    val glass = LocalGlassColors.current
    val primary = MaterialTheme.colorScheme.primary
    val trackColor = if (glass.isDark) Color(0x28FFFFFF) else Color(0x220F172A)
    val dividerColor = if (glass.isDark) Color(0x66080B12) else Color(0x88FFFFFF)

    val shimmerPhase = if (isActive) {
        val transition = rememberInfiniteTransition(label = "lane_shimmer")
        val phase by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1500, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "lane_shimmer_phase"
        )
        phase
    } else {
        0f
    }

    val segmentsToDraw: List<Triple<Long, Long, Triple<Long, SegmentStatus, Boolean>>> = when {
        liveSegments.isNotEmpty() -> liveSegments.map {
            Triple(it.startByte, it.endByte, Triple(it.currentByte, it.status, it.wasStolen))
        }
        persistedSegments.isNotEmpty() -> persistedSegments.sortedBy { it.startByte }.map {
            Triple(it.startByte, it.endByte, Triple(it.currentByte, it.statusEnum, it.wasStolen))
        }
        else -> emptyList()
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(barHeight)
    ) {
        val corner = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(
            color = trackColor,
            size = size,
            cornerRadius = corner
        )

        if (totalBytes <= 0L || segmentsToDraw.isEmpty()) {
            val fillW = (size.width * fallbackProgress.coerceIn(0f, 1f))
            if (fillW > 0f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(primary, glass.ambientGlowSecondary, glass.ambientGlowTertiary)
                    ),
                    size = Size(fillW, size.height),
                    cornerRadius = corner
                )
            }
            return@Canvas
        }

        val totalDouble = totalBytes.toDouble()
        segmentsToDraw.forEachIndexed { idx, (startByte, endByte, meta) ->
            val (currentByte, status, wasStolen) = meta
            if (endByte < startByte) return@forEachIndexed

            val startX = ((startByte.toDouble() / totalDouble) * size.width).toFloat().coerceIn(0f, size.width)
            val endX = (((endByte + 1L).toDouble() / totalDouble) * size.width).toFloat().coerceIn(startX, size.width)
            val segW = (endX - startX).coerceAtLeast(1f)

            val doneBytes = (currentByte - startByte).coerceIn(0L, endByte - startByte + 1L)
            val segTotal = (endByte - startByte + 1L).coerceAtLeast(1L)
            val filledW = (segW * (doneBytes.toDouble() / segTotal.toDouble()).toFloat()).coerceIn(0f, segW)

            val baseLaneColor = when (status) {
                SegmentStatus.FAILED -> glass.danger
                else -> glass.lanePalette[idx % glass.lanePalette.size]
            }

            if (wasStolen && filledW < segW) {
                drawRect(
                    color = baseLaneColor.copy(alpha = 0.14f),
                    topLeft = Offset(startX, 0f),
                    size = Size(segW, size.height)
                )
            }

            if (filledW > 0.5f) {
                val laneBrush = if (status == SegmentStatus.ACTIVE && isActive) {
                    val shimmerX = startX + filledW * shimmerPhase
                    Brush.horizontalGradient(
                        colors = listOf(
                            baseLaneColor.copy(alpha = 0.85f),
                            Color.White.copy(alpha = 0.65f),
                            baseLaneColor
                        ),
                        startX = (shimmerX - 48f).coerceAtLeast(startX),
                        endX = (shimmerX + 48f).coerceAtMost(startX + filledW + 1f)
                    )
                } else {
                    Brush.horizontalGradient(
                        colors = listOf(baseLaneColor.copy(alpha = 0.9f), baseLaneColor),
                        startX = startX,
                        endX = startX + filledW
                    )
                }

                drawRoundRect(
                    brush = laneBrush,
                    topLeft = Offset(startX, 0f),
                    size = Size(filledW, size.height),
                    cornerRadius = CornerRadius(
                        if (idx == 0) size.height / 2f else 2f,
                        if (idx == 0) size.height / 2f else 2f
                    )
                )
            }

            if (idx > 0 && segmentsToDraw.size > 1) {
                drawLine(
                    color = dividerColor,
                    start = Offset(startX, 0f),
                    end = Offset(startX, size.height),
                    strokeWidth = 1.5.dp.toPx()
                )
            }
        }
    }
}

/**
 * Smooth real-time throughput area graph plotting live transfer speeds.
 */
@Composable
fun ThroughputSparkline(
    samples: List<Long>,
    modifier: Modifier = Modifier,
    graphHeight: Dp = 112.dp
) {
    val glass = LocalGlassColors.current
    val primary = MaterialTheme.colorScheme.primary
    val gridColor = if (glass.isDark) Color(0x1EFFFFFF) else Color(0x1C0F172A)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(graphHeight)
    ) {
        val w = size.width
        val h = size.height
        val padTop = 8.dp.toPx()
        val padBottom = 6.dp.toPx()
        val chartH = (h - padTop - padBottom).coerceAtLeast(1f)

        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
        listOf(0.25f, 0.5f, 0.75f).forEach { ratio ->
            val y = padTop + chartH * ratio
            drawLine(
                color = gridColor,
                start = Offset(0f, y),
                end = Offset(w, y),
                strokeWidth = 1.dp.toPx(),
                pathEffect = dashEffect
            )
        }

        val points = if (samples.size < 2) listOf(0L, 0L) else samples
        val maxVal = (points.maxOrNull() ?: 1L).coerceAtLeast(1024L).toFloat()
        val stepX = w / (points.size - 1).coerceAtLeast(1)

        val linePath = Path()
        val fillPath = Path()

        points.forEachIndexed { index, speed ->
            val x = index * stepX
            val normalized = (speed.toFloat() / maxVal).coerceIn(0f, 1f)
            val y = padTop + chartH * (1f - normalized)

            if (index == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, h)
                fillPath.lineTo(x, y)
            } else {
                val prevX = (index - 1) * stepX
                val prevNorm = (points[index - 1].toFloat() / maxVal).coerceIn(0f, 1f)
                val prevY = padTop + chartH * (1f - prevNorm)
                val ctrlX = (prevX + x) / 2f
                linePath.cubicTo(ctrlX, prevY, ctrlX, y, x, y)
                fillPath.cubicTo(ctrlX, prevY, ctrlX, y, x, y)
            }
        }
        fillPath.lineTo(w, h)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    primary.copy(alpha = 0.34f),
                    glass.ambientGlowSecondary.copy(alpha = 0.12f),
                    Color.Transparent
                ),
                startY = padTop,
                endY = h
            )
        )

        drawPath(
            path = linePath,
            brush = Brush.horizontalGradient(
                colors = listOf(
                    glass.ambientGlowSecondary,
                    primary,
                    glass.ambientGlowTertiary
                )
            ),
            style = Stroke(
                width = 2.5.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        val lastNorm = (points.last().toFloat() / maxVal).coerceIn(0f, 1f)
        val lastY = padTop + chartH * (1f - lastNorm)
        drawCircle(
            color = primary.copy(alpha = 0.28f),
            radius = 7.dp.toPx(),
            center = Offset(w - 2.dp.toPx(), lastY)
        )
        drawCircle(
            color = primary,
            radius = 3.5.dp.toPx(),
            center = Offset(w - 2.dp.toPx(), lastY)
        )
    }
}
