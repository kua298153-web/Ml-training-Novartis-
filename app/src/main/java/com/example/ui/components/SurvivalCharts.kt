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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.example.data.SurvivalCurves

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
            text = "No survival curve points available (requires at least 9 evaluation rows).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(vertical = 8.dp),
        )
        return
    }

    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val lowRiskColor = Color(0xFF047857)
    val midRiskColor = Color(0xFFB45309)
    val highRiskColor = Color(0xFFB91C1C)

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

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Surface(shape = RoundedCornerShape(99.dp), color = color, modifier = Modifier.size(9.dp)) {}
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
