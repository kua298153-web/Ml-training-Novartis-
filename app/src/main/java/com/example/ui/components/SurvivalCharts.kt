package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.example.data.CalibrationBin
import com.example.data.SurvivalCurves
import com.example.ui.theme.LocalStatusColors

/**
 * Renders genuine Kaplan-Meier observed PFS step curves stratified by predicted risk tertiles.
 * Shows an honest empty state if no trained curve payload was returned by the backend.
 */
@Composable
fun SurvivalTertileChart(
    curves: SurvivalCurves?,
    modifier: Modifier = Modifier,
) {
    if (curves == null || (curves.low.isEmpty() && curves.mid.isEmpty() && curves.high.isEmpty())) {
        Text(
            text = "No survival curve points available (requires at least 9 evaluation episodes).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(vertical = 8.dp),
        )
        return
    }

    val status = LocalStatusColors.current
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val lowRiskColor = status.completedFg
    val midRiskColor = status.warningFg
    val highRiskColor = status.errorFg

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp)
                .padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            val w = size.width
            val h = size.height
            for (i in 0..4) {
                val y = h * (i / 4f)
                drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
            }

            fun drawStepCurve(points: List<Pair<Float, Float>>, color: Color) {
                if (points.isEmpty()) return
                val p = Path()
                points.forEachIndexed { idx, (tx, sy) ->
                    val x = tx.coerceIn(0f, 1f) * w
                    val y = (1f - sy.coerceIn(0f, 1f)) * h
                    if (idx == 0) {
                        p.moveTo(x, y)
                    } else {
                        val prevY = (1f - points[idx - 1].second.coerceIn(0f, 1f)) * h
                        p.lineTo(x, prevY)
                        p.lineTo(x, y)
                    }
                }
                drawPath(p, color = color, style = Stroke(width = 4.5f, cap = StrokeCap.Round))
            }

            drawStepCurve(curves.low, lowRiskColor)
            drawStepCurve(curves.mid, midRiskColor)
            drawStepCurve(curves.high, highRiskColor)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
        ) {
            LegendDot("Low Risk T1", lowRiskColor)
            LegendDot("Mid Risk T2", midRiskColor)
            LegendDot("High Risk T3", highRiskColor)
        }
    }
}

/**
 * Renders observed KM survival vs. mean predicted survival tertile calibration plot.
 */
@Composable
fun CalibrationPlot(
    bins: List<CalibrationBin>,
    modifier: Modifier = Modifier,
) {
    if (bins.isEmpty()) {
        Text(
            text = "Calibration bins unavailable (requires at least 9 evaluation episodes).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(vertical = 6.dp),
        )
        return
    }

    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val primary = MaterialTheme.colorScheme.primary
    val status = LocalStatusColors.current

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            val w = size.width
            val h = size.height
            for (i in 0..4) {
                val y = h * (i / 4f)
                drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
            }
            // Diagonal ideal calibration line
            drawLine(
                color = status.completedFg.copy(alpha = 0.7f),
                start = Offset(0f, h),
                end = Offset(w, 0f),
                strokeWidth = 2.5f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
            )
            val ordered = bins.sortedBy { it.meanPredicted }
            val path = Path()
            ordered.forEachIndexed { idx, b ->
                val x = b.meanPredicted.toFloat().coerceIn(0f, 1f) * w
                val y = (1f - b.observedKm.toFloat().coerceIn(0f, 1f)) * h
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                drawCircle(color = primary, radius = 9f, center = Offset(x, y))
            }
            if (ordered.size >= 2) {
                drawPath(path, color = primary, style = Stroke(width = 3.5f, cap = StrokeCap.Round))
            }
        }
        bins.forEach { b ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    "${b.bin} @ ${b.horizonDays}d (n=${b.nRows}, ev=${b.nEvents})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "pred=${"%.2f".format(b.meanPredicted)} • obs=${"%.2f".format(b.observedKm)} (|err|=${"%.2f".format(b.absError)})",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Surface(shape = RoundedCornerShape(99.dp), color = color, modifier = Modifier.size(9.dp)) {}
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
