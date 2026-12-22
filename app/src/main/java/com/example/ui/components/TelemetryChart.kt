package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.example.data.model.TrafficPoint
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.CyanTelemetry
import com.example.ui.theme.EmeraldPulse
import java.util.Locale

enum class ChartMetricMode {
    BYTES,
    REQUESTS
}

@Composable
fun TelemetryChart(
    points: List<TrafficPoint>,
    mode: ChartMetricMode,
    modifier: Modifier = Modifier,
    chartHeight: androidx.compose.ui.unit.Dp = 104.dp
) {
    val strings = LocalAppStrings.current
    val lineColor = if (mode == ChartMetricMode.BYTES) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.secondary
    }
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    val values = points.map { pt ->
        if (mode == ChartMetricMode.BYTES) pt.bytesPerSec.toFloat() else pt.requestsPerSec.toFloat()
    }
    val rawMax = values.maxOrNull() ?: 0f
    val maxVal = if (rawMax <= 0f) {
        if (mode == ChartMetricMode.BYTES) 1024f else 5f
    } else {
        rawMax * 1.2f
    }

    val peakValue = if (mode == ChartMetricMode.BYTES) {
        Formatters.formatBandwidth(rawMax.toLong())
    } else {
        "${rawMax.toInt()} req/s"
    }
    val peakLabel = String.format(Locale.US, strings.telemetryPeakFmt, peakValue)

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = peakLabel,
                style = MaterialTheme.typography.labelSmall,
                color = lineColor
            )
            Text(
                text = strings.telemetryWindow60s,
                style = MaterialTheme.typography.labelSmall,
                color = labelColor
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(chartHeight)
                .padding(vertical = 2.dp)
        ) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas

            // Horizontal telemetry grid lines
            val gridSteps = 3
            for (i in 0..gridSteps) {
                val y = h - (h * i / gridSteps.toFloat())
                drawLine(
                    color = gridColor.copy(alpha = 0.55f),
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = 1.dp.toPx()
                )
            }

            if (values.size < 2) return@Canvas

            val stepX = w / (values.size - 1).toFloat()
            val coords = values.mapIndexed { idx, v ->
                val x = idx * stepX
                val ratio = (v / maxVal).coerceIn(0f, 1f)
                val y = h - (ratio * (h - 6.dp.toPx())) - 3.dp.toPx()
                Offset(x, y)
            }

            val linePath = Path().apply {
                moveTo(coords.first().x, coords.first().y)
                for (i in 1 until coords.size) {
                    val prev = coords[i - 1]
                    val curr = coords[i]
                    val midX = (prev.x + curr.x) / 2f
                    cubicTo(midX, prev.y, midX, curr.y, curr.x, curr.y)
                }
            }

            val fillPath = Path().apply {
                addPath(linePath)
                lineTo(coords.last().x, h)
                lineTo(coords.first().x, h)
                close()
            }

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        lineColor.copy(alpha = 0.35f),
                        lineColor.copy(alpha = 0.02f)
                    ),
                    startY = 0f,
                    endY = h
                )
            )

            drawPath(
                path = linePath,
                color = lineColor,
                style = Stroke(
                    width = 2.4.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )

            // Live pulse dot at rightmost edge
            val last = coords.last()
            drawCircle(
                color = lineColor.copy(alpha = 0.28f),
                radius = 7.dp.toPx(),
                center = last
            )
            drawCircle(
                color = lineColor,
                radius = 3.5.dp.toPx(),
                center = last
            )
            drawCircle(
                color = Color.White,
                radius = 1.5.dp.toPx(),
                center = last
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "-60s",
                style = MaterialTheme.typography.labelSmall,
                color = labelColor
            )
            Text(
                text = "-30s",
                style = MaterialTheme.typography.labelSmall,
                color = labelColor
            )
            Text(
                text = strings.telemetryNow,
                style = MaterialTheme.typography.labelSmall,
                color = lineColor
            )
        }
    }
}
