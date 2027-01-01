package app.voinalyzer.cmp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.voinalyzer.cmp.model.TargetRanges
import app.voinalyzer.cmp.model.TimelinePoint
import kotlin.math.*

/**
 * 1. Quiet Ledger Live Pitch Curve — flat tonal plate, dashed horizontal gridlines,
 * Ink Blue smooth curve with soft area wash and subtle target band.
 */
@Composable
fun LivePitchCanvas(
    historyHz: List<Double?>,
    target: TargetRanges,
    modifier: Modifier = Modifier
        .fillMaxWidth()
        .height(176.dp),
) {
    val c = LedgerColors
    val measurer = rememberTextMeasurer()
    val axisStyle = TextStyle(
        color = c.inkTertiary,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    )

    Canvas(
        modifier = modifier
            .background(c.plate, RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        val leftPad = 34.dp.toPx()
        val topPad = 8.dp.toPx()
        val bottomPad = 8.dp.toPx()
        val rightPad = 6.dp.toPx()
        val w = (size.width - leftPad - rightPad).coerceAtLeast(1f)
        val h = (size.height - topPad - bottomPad).coerceAtLeast(1f)

        val minHz = 65.0
        val maxHz = 350.0
        fun yOf(hz: Double): Float =
            topPad + h * (1f - ((hz.coerceIn(minHz, maxHz) - minHz) / (maxHz - minHz)).toFloat())

        // Soft dashed horizontal hairlines (Featherline E2 chart grammar)
        val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
        for (hz in listOf(100.0, 180.0, 260.0, 340.0)) {
            val y = yOf(hz)
            drawLine(c.hairline, Offset(leftPad, y), Offset(leftPad + w, y), 1f, pathEffect = dash)
            val txt = measurer.measure("${hz.toInt()}", axisStyle)
            drawText(txt, topLeft = Offset(0f, y - txt.size.height / 2f))
        }

        // Subtle target zone tint (no loud borders)
        val yTop = yOf(target.f0MaxHz)
        val yBot = yOf(target.f0MinHz)
        drawRect(
            color = c.inkBlue.copy(alpha = if (c.isDark) 0.12f else 0.08f),
            topLeft = Offset(leftPad, yTop),
            size = Size(w, (yBot - yTop).coerceAtLeast(2f)),
        )

        if (historyHz.size >= 2) {
            val dx = w / (historyHz.size - 1).coerceAtLeast(1)
            val linePath = Path()
            val fillPath = Path()
            var drawing = false
            var segStartX = leftPad
            var lastPt: Offset? = null
            var inTarget = false

            for (i in historyHz.indices) {
                val f0 = historyHz[i]
                if (f0 == null) {
                    if (drawing && lastPt != null) {
                        fillPath.lineTo(lastPt.x, topPad + h)
                        fillPath.lineTo(segStartX, topPad + h)
                        fillPath.close()
                    }
                    drawing = false
                    continue
                }
                val x = leftPad + i * dx
                val y = yOf(f0)
                if (!drawing) {
                    linePath.moveTo(x, y)
                    fillPath.moveTo(x, y)
                    segStartX = x
                    drawing = true
                } else {
                    linePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
                lastPt = Offset(x, y)
                inTarget = f0 in target.f0MinHz..target.f0MaxHz
            }
            if (drawing && lastPt != null) {
                fillPath.lineTo(lastPt.x, topPad + h)
                fillPath.lineTo(segStartX, topPad + h)
                fillPath.close()
            }

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(c.inkBlue.copy(alpha = 0.16f), c.inkBlue.copy(alpha = 0.0f)),
                    startY = topPad,
                    endY = topPad + h,
                ),
            )
            drawPath(
                path = linePath,
                color = c.inkBlue,
                style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            lastPt?.let { pt ->
                drawCircle(c.canvas, radius = 6.dp.toPx(), center = pt)
                drawCircle(if (inTarget) c.inkBlue else c.rose, radius = 4.dp.toPx(), center = pt)
            }
        }
    }
}

/**
 * 2. 2D Fullness Matrix — quiet tonal canvas, diagonal balance band, Ink Blue point & Rose A->B compare.
 */
@Composable
fun FullnessMatrixCanvas(
    sizeScore: Double?,
    weightScore: Double?,
    target: TargetRanges,
    trail: List<Pair<Double, Double>> = emptyList(),
    compareFrom: Pair<Double, Double>? = null,
    modifier: Modifier = Modifier
        .fillMaxWidth()
        .height(206.dp),
) {
    val c = LedgerColors
    val measurer = rememberTextMeasurer()
    val quadStyle = TextStyle(color = c.inkTertiary, fontSize = 11.sp, fontWeight = FontWeight.Medium)

    Canvas(
        modifier = modifier
            .background(c.plate, RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) {
        val leftPad = 24.dp.toPx()
        val bottomPad = 20.dp.toPx()
        val topPad = 6.dp.toPx()
        val rightPad = 8.dp.toPx()
        val w = (size.width - leftPad - rightPad).coerceAtLeast(1f)
        val h = (size.height - topPad - bottomPad).coerceAtLeast(1f)

        fun xOf(sz: Double): Float = leftPad + (sz.coerceIn(0.0, 100.0) / 100.0).toFloat() * w
        fun yOf(wt: Double): Float = topPad + (1f - (wt.coerceIn(0.0, 100.0) / 100.0).toFloat()) * h

        val dash = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
        for (v in listOf(25.0, 50.0, 75.0)) {
            drawLine(c.hairline, Offset(xOf(v), topPad), Offset(xOf(v), topPad + h), 1f, pathEffect = dash)
            drawLine(c.hairline, Offset(leftPad, yOf(v)), Offset(leftPad + w, yOf(v)), 1f, pathEffect = dash)
        }

        // Natural fullness diagonal band
        val band = Path().apply {
            moveTo(xOf(0.0), yOf(100.0))
            lineTo(xOf(100.0), yOf(38.0))
            lineTo(xOf(100.0), yOf(2.0))
            lineTo(xOf(0.0), yOf(66.0))
            close()
        }
        drawPath(band, color = c.inkBlue.copy(alpha = if (c.isDark) 0.08f else 0.06f))

        // Target zone (soft rounded tint, no harsh stroke)
        val tx0 = xOf(target.sizeMin)
        val tx1 = xOf(target.sizeMax)
        val ty0 = yOf(target.weightMax)
        val ty1 = yOf(target.weightMin)
        drawRect(
            color = c.inkBlue.copy(alpha = if (c.isDark) 0.20f else 0.14f),
            topLeft = Offset(tx0, ty0),
            size = Size((tx1 - tx0).coerceAtLeast(2f), (ty1 - ty0).coerceAtLeast(2f)),
        )

        // Minimal corner labels
        drawText(measurer.measure("浑厚", quadStyle), topLeft = Offset(leftPad + 6f, topPad + 4f))
        val over = measurer.measure("过满", quadStyle)
        drawText(over, topLeft = Offset(leftPad + w - over.size.width - 6f, topPad + 4f))
        val hollow = measurer.measure("空洞", quadStyle)
        drawText(hollow, topLeft = Offset(leftPad + 6f, topPad + h - hollow.size.height - 4f))
        val bright = measurer.measure("明亮", quadStyle)
        drawText(bright, topLeft = Offset(leftPad + w - bright.size.width - 6f, topPad + h - bright.size.height - 4f))

        val xAxis = measurer.measure("明亮度 →", quadStyle)
        drawText(xAxis, topLeft = Offset(leftPad + (w - xAxis.size.width) / 2f, topPad + h + 4f))
        drawText(measurer.measure("重", quadStyle), topLeft = Offset(2f, topPad))
        val botY = measurer.measure("轻", quadStyle)
        drawText(botY, topLeft = Offset(2f, topPad + h - botY.size.height))

        // Live trail
        trail.forEachIndexed { idx, (s, wt) ->
            val a = ((idx + 1).toFloat() / trail.size.toFloat()) * 0.45f
            drawCircle(c.inkBlue.copy(alpha = a), radius = 3.dp.toPx(), center = Offset(xOf(s), yOf(wt)))
        }

        // Compare A -> B vector
        if (compareFrom != null && sizeScore != null && weightScore != null) {
            val pA = Offset(xOf(compareFrom.first), yOf(compareFrom.second))
            val pB = Offset(xOf(sizeScore), yOf(weightScore))
            drawLine(c.rose, pA, pB, strokeWidth = 2.dp.toPx(), pathEffect = dash)
            drawCircle(c.rose, radius = 4.5.dp.toPx(), center = pA)
        }

        // Current point
        if (sizeScore != null && weightScore != null) {
            val pt = Offset(xOf(sizeScore), yOf(weightScore))
            drawCircle(c.inkBlue.copy(alpha = 0.22f), radius = 10.dp.toPx(), center = pt)
            drawCircle(c.inkBlue, radius = 5.dp.toPx(), center = pt)
            drawCircle(c.canvas, radius = 2.dp.toPx(), center = pt)
        }
    }
}

/**
 * 3. Quiet 6-Pillar Spider Radar — Ink Blue current, Rose baseline compare.
 */
@Composable
fun RadarPillarCanvas(
    scores: Map<String, Double>,
    compareScores: Map<String, Double>? = null,
    modifier: Modifier = Modifier
        .fillMaxWidth()
        .height(216.dp),
) {
    val c = LedgerColors
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(
        color = c.inkSecondary,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    )

    val axes = listOf(
        "pitch" to "音高",
        "resonance" to "共鸣",
        "weight" to "重量",
        "style" to "语调",
        "stability" to "稳定",
        "health" to "健康",
    )

    Canvas(
        modifier = modifier
            .background(c.plate, RoundedCornerShape(16.dp))
            .padding(8.dp)
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val radius = (min(size.width, size.height) * 0.34f).coerceAtLeast(24f)
        val n = axes.size

        fun vertex(i: Int, frac: Float): Offset {
            val angle = -PI / 2.0 + i * (2.0 * PI / n)
            return Offset(cx + (radius * frac * cos(angle)).toFloat(), cy + (radius * frac * sin(angle)).toFloat())
        }

        for (ring in listOf(0.33f, 0.66f, 1.0f)) {
            val p = Path()
            for (i in 0 until n) {
                val pt = vertex(i, ring)
                if (i == 0) p.moveTo(pt.x, pt.y) else p.lineTo(pt.x, pt.y)
            }
            p.close()
            drawPath(p, c.hairline, style = Stroke(width = 1f))
        }

        for (i in 0 until n) {
            drawLine(c.hairline, Offset(cx, cy), vertex(i, 1f), 1f)
            val lblPt = vertex(i, 1.24f)
            val v = scores[axes[i].first]?.roundToInt() ?: 0
            val text = measurer.measure("${axes[i].second} $v", labelStyle)
            drawText(
                text,
                topLeft = Offset(
                    (lblPt.x - text.size.width / 2f).coerceIn(2f, (size.width - text.size.width - 2f).coerceAtLeast(2f)),
                    (lblPt.y - text.size.height / 2f).coerceIn(2f, (size.height - text.size.height - 2f).coerceAtLeast(2f)),
                ),
            )
        }

        if (compareScores != null) {
            val pA = Path()
            for (i in 0 until n) {
                val v = ((compareScores[axes[i].first] ?: 0.0) / 100.0).coerceIn(0.05, 1.0).toFloat()
                val pt = vertex(i, v)
                if (i == 0) pA.moveTo(pt.x, pt.y) else pA.lineTo(pt.x, pt.y)
            }
            pA.close()
            drawPath(pA, c.rose.copy(alpha = 0.16f))
            drawPath(pA, c.rose, style = Stroke(width = 1.6.dp.toPx()))
        }

        val pMain = Path()
        for (i in 0 until n) {
            val v = ((scores[axes[i].first] ?: 0.0) / 100.0).coerceIn(0.05, 1.0).toFloat()
            val pt = vertex(i, v)
            if (i == 0) pMain.moveTo(pt.x, pt.y) else pMain.lineTo(pt.x, pt.y)
        }
        pMain.close()
        drawPath(pMain, c.inkBlue.copy(alpha = 0.20f))
        drawPath(pMain, c.inkBlue, style = Stroke(width = 2.dp.toPx()))
        for (i in 0 until n) {
            val v = ((scores[axes[i].first] ?: 0.0) / 100.0).coerceIn(0.05, 1.0).toFloat()
            drawCircle(c.inkBlue, radius = 3.dp.toPx(), center = vertex(i, v))
        }
    }
}

/**
 * 4. Quiet Timeline Drift Chart — F0 (Ink Blue solid) + Weight (Rose dashed).
 */
@Composable
fun TimelineDriftCanvas(
    timeline: List<TimelinePoint>,
    target: TargetRanges,
    modifier: Modifier = Modifier
        .fillMaxWidth()
        .height(160.dp),
) {
    val c = LedgerColors
    val measurer = rememberTextMeasurer()
    val axisStyle = TextStyle(color = c.inkTertiary, fontSize = 11.sp, fontFeatureSettings = "tnum")

    if (timeline.size < 2) {
        Box(
            modifier = modifier
                .background(c.plate, RoundedCornerShape(16.dp))
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("时长不足，无法绘制趋势", fontSize = 13.sp, color = c.inkSecondary)
        }
        return
    }

    Canvas(
        modifier = modifier
            .background(c.plate, RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        val leftPad = 34.dp.toPx()
        val bottomPad = 18.dp.toPx()
        val topPad = 8.dp.toPx()
        val rightPad = 8.dp.toPx()
        val w = (size.width - leftPad - rightPad).coerceAtLeast(1f)
        val h = (size.height - topPad - bottomPad).coerceAtLeast(1f)

        val maxT = timeline.last().timeSec.coerceAtLeast(1.0)
        val minHz = 70.0
        val maxHz = 340.0
        fun xOf(t: Double): Float = leftPad + (t / maxT).toFloat() * w
        fun yF0(hz: Double): Float = topPad + (1f - ((hz.coerceIn(minHz, maxHz) - minHz) / (maxHz - minHz)).toFloat()) * h
        fun yWt(wt: Double): Float = topPad + (1f - (wt.coerceIn(0.0, 100.0) / 100.0).toFloat()) * h

        val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
        for (hz in listOf(100.0, 180.0, 260.0)) {
            val y = yF0(hz)
            drawLine(c.hairline, Offset(leftPad, y), Offset(leftPad + w, y), 1f, pathEffect = dash)
            val t = measurer.measure("${hz.toInt()}", axisStyle)
            drawText(t, topLeft = Offset(0f, y - t.size.height / 2f))
        }

        drawRect(
            color = c.inkBlue.copy(alpha = if (c.isDark) 0.12f else 0.08f),
            topLeft = Offset(leftPad, yF0(target.f0MaxHz)),
            size = Size(w, (yF0(target.f0MinHz) - yF0(target.f0MaxHz)).coerceAtLeast(2f)),
        )

        val f0Path = Path()
        var started = false
        for (pt in timeline) {
            val f0 = pt.f0Hz ?: continue
            val x = xOf(pt.timeSec); val y = yF0(f0)
            if (!started) { f0Path.moveTo(x, y); started = true } else f0Path.lineTo(x, y)
        }
        if (started) drawPath(f0Path, c.inkBlue, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))

        val wtPath = Path()
        var wtStarted = false
        for (pt in timeline) {
            val wt = pt.weightScore ?: continue
            val x = xOf(pt.timeSec); val y = yWt(wt)
            if (!wtStarted) { wtPath.moveTo(x, y); wtStarted = true } else wtPath.lineTo(x, y)
        }
        if (wtStarted) drawPath(wtPath, c.rose, style = Stroke(1.6.dp.toPx(), pathEffect = dash))

        drawText(measurer.measure("0s", axisStyle), topLeft = Offset(leftPad, topPad + h + 4f))
        val endTxt = measurer.measure("${maxT.roundToInt()}s", axisStyle)
        drawText(endTxt, topLeft = Offset(leftPad + w - endTxt.size.width, topPad + h + 4f))
    }
}
