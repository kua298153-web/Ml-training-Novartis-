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

/**
 * Crisp Jetpack Compose Canvas visualization for standardized S(t|x) PFS risk-tertile curves.
 */
@Composable
fun SurvivalTertileChart(
    modifier: Modifier = Modifier,
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val lowRiskColor = Color(0xFF047857)
    val midRiskColor = Color(0xFFB45309)
    val highRiskColor = Color(0xFFB91C1C)

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            val w = size.width
            val h = size.height
            // Horizontal survival grid lines (0%, 25%, 50%, 75%, 100%)
            for (i in 0..4) {
                val y = h * (i / 4f)
                drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
            }

            fun drawStepCurve(points: List<Pair<Float, Float>>, color: Color) {
                val p = Path()
                points.forEachIndexed { idx, (tx, sy) ->
                    val x = tx * w
                    val y = (1f - sy) * h
                    if (idx == 0) {
                        p.moveTo(x, y)
                    } else {
                        val prevY = (1f - points[idx - 1].second) * h
                        p.lineTo(x, prevY)
                        p.lineTo(x, y)
                    }
                }
                drawPath(p, color = color, style = Stroke(width = 4.5f, cap = StrokeCap.Round))
            }

            drawStepCurve(
                listOf(0f to 1f, 0.18f to 0.96f, 0.38f to 0.90f, 0.62f to 0.84f, 0.85f to 0.78f, 1f to 0.74f),
                lowRiskColor,
            )
            drawStepCurve(
                listOf(0f to 1f, 0.15f to 0.91f, 0.33f to 0.79f, 0.56f to 0.66f, 0.80f to 0.56f, 1f to 0.48f),
                midRiskColor,
            )
            drawStepCurve(
                listOf(0f to 1f, 0.12f to 0.82f, 0.28f to 0.61f, 0.48f to 0.42f, 0.72f to 0.28f, 1f to 0.19f),
                highRiskColor,
            )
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
