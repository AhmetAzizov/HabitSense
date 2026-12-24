package com.azizov.habitsense.ui.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.azizov.habitsense.ui.theme.HabitSenseTheme
import com.patrykandpatrick.vico.compose.axis.horizontal.rememberBottomAxis
import com.patrykandpatrick.vico.compose.axis.vertical.rememberStartAxis
import com.patrykandpatrick.vico.compose.chart.Chart
import com.patrykandpatrick.vico.compose.chart.column.columnChart
import com.patrykandpatrick.vico.compose.chart.line.lineChart
import com.patrykandpatrick.vico.compose.chart.scroll.rememberChartScrollSpec
import com.patrykandpatrick.vico.compose.m3.style.m3ChartStyle
import com.patrykandpatrick.vico.compose.style.ProvideChartStyle
import com.patrykandpatrick.vico.core.axis.AxisItemPlacer
import com.patrykandpatrick.vico.core.axis.AxisPosition
import com.patrykandpatrick.vico.core.axis.formatter.AxisValueFormatter
import com.patrykandpatrick.vico.core.chart.values.AxisValuesOverrider
import com.patrykandpatrick.vico.core.entry.entryModelOf
import com.patrykandpatrick.vico.core.entry.entryOf
import kotlin.math.roundToInt

data class ChartPoint(val x: Int, val y: Float)

enum class TrendChartType {
    LINE,
    COLUMN,
}

@Composable
fun TrendChart(
    points: List<ChartPoint>,
    xLabels: List<String>,
    labelSpacing: Int,
    type: TrendChartType,
    modifier: Modifier = Modifier,
    minY: Float? = null,
    maxY: Float? = null,
) {
    val model = remember(points) { entryModelOf(points.map { entryOf(it.x, it.y) }) }
    val overrider = remember(xLabels.size, minY, maxY) {
        AxisValuesOverrider.fixed(
            minX = 0f,
            maxX = (xLabels.size - 1).coerceAtLeast(0).toFloat(),
            minY = minY,
            maxY = maxY,
        )
    }
    val bottomFormatter = remember(xLabels) {
        AxisValueFormatter<AxisPosition.Horizontal.Bottom> { value, _ ->
            xLabels.getOrNull(value.roundToInt()) ?: ""
        }
    }
    val itemPlacer = remember(labelSpacing) {
        AxisItemPlacer.Horizontal.default(spacing = labelSpacing)
    }
    val style = m3ChartStyle(
        axisLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        axisGuidelineColor = MaterialTheme.colorScheme.outlineVariant,
        axisLineColor = MaterialTheme.colorScheme.outline,
    )
    ProvideChartStyle(style) {
        // Must be inside ProvideChartStyle, otherwise the chart uses Vico's grey defaults.
        val chart = when (type) {
            TrendChartType.LINE -> lineChart(axisValuesOverrider = overrider)
            TrendChartType.COLUMN -> columnChart(axisValuesOverrider = overrider)
        }
        Chart(
            chart = chart,
            model = model,
            modifier = modifier,
            startAxis = rememberStartAxis(),
            bottomAxis = rememberBottomAxis(
                valueFormatter = bottomFormatter,
                itemPlacer = itemPlacer,
                guideline = null,
            ),
            chartScrollSpec = rememberChartScrollSpec(isScrollEnabled = false),
            isZoomEnabled = false,
            getXStep = { 1f },
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun TrendChartPreview() {
    HabitSenseTheme {
        TrendChart(
            points = (0..6).map { ChartPoint(it, 50f + it * 5) },
            xLabels = listOf("1", "2", "3", "4", "5", "6", "7"),
            labelSpacing = 1,
            type = TrendChartType.LINE,
            minY = 0f,
            maxY = 100f,
        )
    }
}
