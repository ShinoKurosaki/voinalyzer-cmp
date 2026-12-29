package app.voinalyzer.cmp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.voinalyzer.cmp.model.TargetRanges
import app.voinalyzer.cmp.model.TimelinePoint
import kotlin.math.*

/**
 * 1. Real-time scrolling F0 pitch monitor with shaded target band.
 */
@Composable
fun LivePitchCanvas(
    historyHz: List<Double?>,
    target: TargetRanges,
    modifier: Modifier = Modifier
        .fillMaxWidth()
        .height(176.dp),
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = VoinalyzerTokens.OnSurfaceVariant, fontSize = 10.sp)
    val bandLabelStyle = TextStyle(color = VoinalyzerTokens.Primary, fontSize = 10.sp)

    Canvas(
        modifier = modifier
            .background(VoinalyzerTokens.SurfaceLow, RoundedCornerShape(6.dp))
            .border(1.dp, VoinalyzerTokens.OutlineVariant, RoundedCornerShape(6.dp))
            .padding(8.dp)
    ) {
        val leftPad = 42.dp.toPx()
        val topPad = 8.dp.toPx()
        val bottomPad = 12.dp.toPx()
        val rightPad = 8.dp.toPx()
        val w = (size.width - leftPad - rightPad).coerceAtLeast(1f)
        val h = (size.height - topPad - bottomPad).coerceAtLeast(1f)

        val minHz = 65.0
        val maxHz = 360.0
        fun yOf(hz: Double): Float {
            val frac = ((hz.coerceIn(minHz, maxHz) - minHz) / (maxHz - minHz)).toFloat()
            return topPad + h * (1f - frac)
        }

        // Grid ticks
        val ticks = listOf(80.0, 140.0, 200.0, 260.0, 320.0)
        for (hz in ticks) {
            val y = yOf(hz)
            drawLine(
                color = VoinalyzerTokens.OutlineVariant.copy(alpha = 0.65f),
                start = Offset(leftPad, y),
                end = Offset(leftPad + w, y),
                strokeWidth = 1f,
            )
            val txt = measurer.measure("${hz.toInt()}", labelStyle)
            drawText(txt, topLeft = Offset(4f, y - txt.size.height / 2f))
        }

        // Target shaded zone
        val yTop = yOf(target.f0MaxHz)
        val yBot = yOf(target.f0MinHz)
        drawRect(
            color = VoinalyzerTokens.Primary.copy(alpha = 0.14f),
            topLeft = Offset(leftPad, yTop),
            size = Size(w, (yBot - yTop).coerceAtLeast(2f)),
        )
        drawLine(
            color = VoinalyzerTokens.Primary.copy(alpha = 0.45f),
            start = Offset(leftPad, yTop),
            end = Offset(leftPad + w, yTop),
            strokeWidth = 1f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
        )
        drawLine(
            color = VoinalyzerTokens.Primary.copy(alpha = 0.45f),
            start = Offset(leftPad, yBot),
            end = Offset(leftPad + w, yBot),
            strokeWidth = 1f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
        )
        val targetTag = measurer.measure(
            "目标 ${target.f0MinHz.toInt()}–${target.f0MaxHz.toInt()} Hz",
            bandLabelStyle,
        )
        drawText(targetTag, topLeft = Offset(leftPad + w - targetTag.size.width - 4f, yTop + 3f))

        // Pitch trace
        if (historyHz.size >= 2) {
            val maxPts = historyHz.size
            val dx = w / (maxPts - 1).coerceAtLeast(1)
            val path = Path()
            var drawing = false
            var lastPoint: Offset? = null
            var lastInTarget = false

            for (i in historyHz.indices) {
                val f0 = historyHz[i]
                if (f0 == null) {
                    drawing = false
                    continue
                }
                val x = leftPad + i * dx
                val y = yOf(f0)
                if (!drawing) {
                    path.moveTo(x, y)
                    drawing = true
                } else {
                    path.lineTo(x, y)
                }
                lastPoint = Offset(x, y)
                lastInTarget = f0 in target.f0MinHz..target.f0MaxHz
            }

            drawPath(
                path = path,
                color = VoinalyzerTokens.Primary,
                style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
            )
            lastPoint?.let { pt ->
                drawCircle(
                    color = if (lastInTarget) VoinalyzerTokens.Tertiary else VoinalyzerTokens.Warn,
                    radius = 4.5.dp.toPx(),
                    center = pt,
                )
            }
        }
    }
}

/**
 * 2. 2D Fullness Matrix (X = Resonance Size/Brightness 0-100, Y = Vocal Weight 0-100).
 * Supports single dot, live trail, and A -> B comparison arrow.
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
        .height(220.dp),
) {
    val measurer = rememberTextMeasurer()
    val axisStyle = TextStyle(color = VoinalyzerTokens.OnSurfaceVariant, fontSize = 10.sp)
    val quadStyle = TextStyle(color = VoinalyzerTokens.OnSurfaceVariant.copy(alpha = 0.72f), fontSize = 10.sp)

    Canvas(
        modifier = modifier
            .background(VoinalyzerTokens.SurfaceLow, RoundedCornerShape(6.dp))
            .border(1.dp, VoinalyzerTokens.OutlineVariant, RoundedCornerShape(6.dp))
            .padding(10.dp)
    ) {
        val leftPad = 36.dp.toPx()
        val bottomPad = 24.dp.toPx()
        val topPad = 10.dp.toPx()
        val rightPad = 12.dp.toPx()
        val w = (size.width - leftPad - rightPad).coerceAtLeast(1f)
        val h = (size.height - topPad - bottomPad).coerceAtLeast(1f)

        fun xOf(sz: Double): Float = leftPad + (sz.coerceIn(0.0, 100.0) / 100.0).toFloat() * w
        fun yOf(wt: Double): Float = topPad + (1f - (wt.coerceIn(0.0, 100.0) / 100.0).toFloat()) * h

        // Subtle grid
        for (v in listOf(0.0, 25.0, 50.0, 75.0, 100.0)) {
            val gx = xOf(v)
            val gy = yOf(v)
            drawLine(VoinalyzerTokens.OutlineVariant.copy(alpha = 0.5f), Offset(gx, topPad), Offset(gx, topPad + h), 1f)
            drawLine(VoinalyzerTokens.OutlineVariant.copy(alpha = 0.5f), Offset(leftPad, gy), Offset(leftPad + w, gy), 1f)
        }

        // Natural fullness diagonal band: weight = 84 - 0.64 * size (+/- 18)
        val bandPath = Path().apply {
            moveTo(xOf(0.0), yOf((84.0 + 18.0).coerceIn(0.0, 100.0)))
            lineTo(xOf(100.0), yOf((20.0 + 18.0).coerceIn(0.0, 100.0)))
            lineTo(xOf(100.0), yOf((20.0 - 18.0).coerceIn(0.0, 100.0)))
            lineTo(xOf(0.0), yOf((84.0 - 18.0).coerceIn(0.0, 100.0)))
            close()
        }
        drawPath(bandPath, color = VoinalyzerTokens.Tertiary.copy(alpha = 0.10f))
        drawLine(
            color = VoinalyzerTokens.Tertiary.copy(alpha = 0.45f),
            start = Offset(xOf(0.0), yOf(84.0)),
            end = Offset(xOf(100.0), yOf(20.0)),
            strokeWidth = 1.2f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
        )

        // Target zone box
        val tx0 = xOf(target.sizeMin)
        val tx1 = xOf(target.sizeMax)
        val ty0 = yOf(target.weightMax)
        val ty1 = yOf(target.weightMin)
        drawRect(
            color = VoinalyzerTokens.Primary.copy(alpha = 0.16f),
            topLeft = Offset(tx0, ty0),
            size = Size((tx1 - tx0).coerceAtLeast(2f), (ty1 - ty0).coerceAtLeast(2f)),
        )
        drawRect(
            color = VoinalyzerTokens.Primary.copy(alpha = 0.55f),
            topLeft = Offset(tx0, ty0),
            size = Size((tx1 - tx0).coerceAtLeast(2f), (ty1 - ty0).coerceAtLeast(2f)),
            style = Stroke(width = 1.2.dp.toPx()),
        )

        // Quadrant tags
        drawText(measurer.measure("浑厚平衡", quadStyle), topLeft = Offset(leftPad + 6f, topPad + 6f))
        val overTag = measurer.measure("过满 / 嗡嗡", quadStyle)
        drawText(overTag, topLeft = Offset(leftPad + w - overTag.size.width - 6f, topPad + 6f))
        val hollowTag = measurer.measure("空洞 / 发虚", quadStyle)
        drawText(hollowTag, topLeft = Offset(leftPad + 6f, topPad + h - hollowTag.size.height - 6f))
        val brightTag = measurer.measure("明亮平衡", quadStyle)
        drawText(brightTag, topLeft = Offset(leftPad + w - brightTag.size.width - 6f, topPad + h - brightTag.size.height - 6f))

        // Axis labels
        val xLabel = measurer.measure("共鸣亮度 / 小空间 →", axisStyle)
        drawText(xLabel, topLeft = Offset(leftPad + (w - xLabel.size.width) / 2f, topPad + h + 6f))
        val yTop = measurer.measure("重", axisStyle)
        val yBot = measurer.measure("轻", axisStyle)
        drawText(yTop, topLeft = Offset(10f, topPad))
        drawText(yBot, topLeft = Offset(10f, topPad + h - yBot.size.height))

        // Trail dots
        if (trail.isNotEmpty()) {
            trail.forEachIndexed { idx, (s, wt) ->
                val alpha = ((idx + 1).toFloat() / trail.size.toFloat()) * 0.6f
                drawCircle(
                    color = VoinalyzerTokens.Primary.copy(alpha = alpha),
                    radius = 3.dp.toPx(),
                    center = Offset(xOf(s), yOf(wt)),
                )
            }
        }

        // Compare arrow (A -> B)
        if (compareFrom != null && sizeScore != null && weightScore != null) {
            val pA = Offset(xOf(compareFrom.first), yOf(compareFrom.second))
            val pB = Offset(xOf(sizeScore), yOf(weightScore))
            drawCircle(VoinalyzerTokens.Secondary, radius = 5.dp.toPx(), center = pA)
            drawLine(
                color = VoinalyzerTokens.Warn,
                start = pA,
                end = pB,
                strokeWidth = 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 4f)),
            )
        }

        // Current point
        if (sizeScore != null && weightScore != null) {
            val pt = Offset(xOf(sizeScore), yOf(weightScore))
            drawCircle(VoinalyzerTokens.Primary.copy(alpha = 0.28f), radius = 10.dp.toPx(), center = pt)
            drawCircle(VoinalyzerTokens.Primary, radius = 5.5.dp.toPx(), center = pt)
            drawCircle(VoinalyzerTokens.OnSurface, radius = 2.dp.toPx(), center = pt)
        }
    }
}

/**
 * 3. 6-Pillar Spider Radar Chart with optional A/B overlay.
 */
@Composable
fun RadarPillarCanvas(
    scores: Map<String, Double>,
    compareScores: Map<String, Double>? = null,
    modifier: Modifier = Modifier
        .fillMaxWidth()
        .height(226.dp),
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = VoinalyzerTokens.OnSurfaceVariant, fontSize = 11.sp)

    val axes = listOf(
        "pitch" to "音高",
        "resonance" to "共鸣尺寸",
        "weight" to "声音重量",
        "style" to "语调风格",
        "stability" to "耐力稳定",
        "health" to "健康安全",
    )

    Canvas(
        modifier = modifier
            .background(VoinalyzerTokens.SurfaceLow, RoundedCornerShape(6.dp))
            .border(1.dp, VoinalyzerTokens.OutlineVariant, RoundedCornerShape(6.dp))
            .padding(8.dp)
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val radius = (min(size.width, size.height) * 0.34f).coerceAtLeast(20f)
        val n = axes.size

        fun vertex(i: Int, frac: Float): Offset {
            val angle = -PI / 2.0 + i * (2.0 * PI / n)
            return Offset(
                cx + (radius * frac * cos(angle)).toFloat(),
                cy + (radius * frac * sin(angle)).toFloat(),
            )
        }

        // Concentric rings
        for (ring in listOf(0.25f, 0.5f, 0.75f, 1.0f)) {
            val p = Path()
            for (i in 0 until n) {
                val pt = vertex(i, ring)
                if (i == 0) p.moveTo(pt.x, pt.y) else p.lineTo(pt.x, pt.y)
            }
            p.close()
            drawPath(p, VoinalyzerTokens.OutlineVariant.copy(alpha = 0.7f), style = Stroke(width = 1f))
        }

        // Spokes + labels
        for (i in 0 until n) {
            val outer = vertex(i, 1f)
            drawLine(VoinalyzerTokens.OutlineVariant.copy(alpha = 0.6f), Offset(cx, cy), outer, 1f)
            val lblPt = vertex(i, 1.24f)
            val scoreVal = scores[axes[i].first]?.roundToInt() ?: 0
            val text = measurer.measure("${axes[i].second} $scoreVal", labelStyle)
            drawText(
                text,
                topLeft = Offset(
                    (lblPt.x - text.size.width / 2f).coerceIn(2f, (size.width - text.size.width - 2f).coerceAtLeast(2f)),
                    (lblPt.y - text.size.height / 2f).coerceIn(2f, (size.height - text.size.height - 2f).coerceAtLeast(2f)),
                ),
            )
        }

        // Optional A baseline polygon
        if (compareScores != null) {
            val pA = Path()
            for (i in 0 until n) {
                val v = ((compareScores[axes[i].first] ?: 0.0) / 100.0).coerceIn(0.05, 1.0).toFloat()
                val pt = vertex(i, v)
                if (i == 0) pA.moveTo(pt.x, pt.y) else pA.lineTo(pt.x, pt.y)
            }
            pA.close()
            drawPath(pA, VoinalyzerTokens.Secondary.copy(alpha = 0.18f))
            drawPath(pA, VoinalyzerTokens.Secondary, style = Stroke(width = 1.6.dp.toPx()))
        }

        // Current polygon
        val pMain = Path()
        for (i in 0 until n) {
            val v = ((scores[axes[i].first] ?: 0.0) / 100.0).coerceIn(0.05, 1.0).toFloat()
            val pt = vertex(i, v)
            if (i == 0) pMain.moveTo(pt.x, pt.y) else pMain.lineTo(pt.x, pt.y)
        }
        pMain.close()
        drawPath(pMain, VoinalyzerTokens.Primary.copy(alpha = 0.24f))
        drawPath(pMain, VoinalyzerTokens.Primary, style = Stroke(width = 2.dp.toPx()))
        for (i in 0 until n) {
            val v = ((scores[axes[i].first] ?: 0.0) / 100.0).coerceIn(0.05, 1.0).toFloat()
            drawCircle(VoinalyzerTokens.Primary, radius = 3.2.dp.toPx(), center = vertex(i, v))
        }
    }
}

/**
 * 4. Timeline drift chart (Pitch F0 & Vocal Weight across recording duration).
 */
@Composable
fun TimelineDriftCanvas(
    timeline: List<TimelinePoint>,
    target: TargetRanges,
    modifier: Modifier = Modifier
        .fillMaxWidth()
        .height(168.dp),
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = VoinalyzerTokens.OnSurfaceVariant, fontSize = 10.sp)

    if (timeline.size < 2) {
        Box(
            modifier = modifier
                .background(VoinalyzerTokens.SurfaceLow, RoundedCornerShape(6.dp))
                .border(1.dp, VoinalyzerTokens.OutlineVariant, RoundedCornerShape(6.dp))
                .padding(12.dp)
        ) {
            Text(
                "有效时间窗较少，录制 6 秒以上连续说话可展示完整耐力漂移曲线。",
                style = MaterialTheme.typography.bodySmall,
                color = VoinalyzerTokens.OnSurfaceVariant,
            )
        }
        return
    }

    Canvas(
        modifier = modifier
            .background(VoinalyzerTokens.SurfaceLow, RoundedCornerShape(6.dp))
            .border(1.dp, VoinalyzerTokens.OutlineVariant, RoundedCornerShape(6.dp))
            .padding(8.dp)
    ) {
        val leftPad = 38.dp.toPx()
        val bottomPad = 20.dp.toPx()
        val topPad = 14.dp.toPx()
        val rightPad = 10.dp.toPx()
        val w = (size.width - leftPad - rightPad).coerceAtLeast(1f)
        val h = (size.height - topPad - bottomPad).coerceAtLeast(1f)

        val maxT = timeline.last().timeSec.coerceAtLeast(1.0)
        val minHz = 70.0
        val maxHz = 340.0
        fun xOf(t: Double): Float = leftPad + (t / maxT).toFloat() * w
        fun yF0(hz: Double): Float = topPad + (1f - ((hz.coerceIn(minHz, maxHz) - minHz) / (maxHz - minHz)).toFloat()) * h
        fun yWt(wt: Double): Float = topPad + (1f - (wt.coerceIn(0.0, 100.0) / 100.0).toFloat()) * h

        // Target F0 band
        val yT0 = yF0(target.f0MaxHz)
        val yT1 = yF0(target.f0MinHz)
        drawRect(
            color = VoinalyzerTokens.Primary.copy(alpha = 0.12f),
            topLeft = Offset(leftPad, yT0),
            size = Size(w, (yT1 - yT0).coerceAtLeast(2f)),
        )

        // Y grid
        for (hz in listOf(100.0, 180.0, 260.0)) {
            val y = yF0(hz)
            drawLine(VoinalyzerTokens.OutlineVariant.copy(alpha = 0.5f), Offset(leftPad, y), Offset(leftPad + w, y), 1f)
            val t = measurer.measure("${hz.toInt()}", labelStyle)
            drawText(t, topLeft = Offset(4f, y - t.size.height / 2f))
        }

        // F0 polyline
        val f0Path = Path()
        var started = false
        for (pt in timeline) {
            val f0 = pt.f0Hz ?: continue
            val x = xOf(pt.timeSec)
            val y = yF0(f0)
            if (!started) {
                f0Path.moveTo(x, y)
                started = true
            } else {
                f0Path.lineTo(x, y)
            }
        }
        if (started) {
            drawPath(f0Path, VoinalyzerTokens.Primary, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        }

        // Weight polyline (secondary muted rose)
        val wtPath = Path()
        var wtStarted = false
        for (pt in timeline) {
            val wt = pt.weightScore ?: continue
            val x = xOf(pt.timeSec)
            val y = yWt(wt)
            if (!wtStarted) {
                wtPath.moveTo(x, y)
                wtStarted = true
            } else {
                wtPath.lineTo(x, y)
            }
        }
        if (wtStarted) {
            drawPath(
                wtPath,
                VoinalyzerTokens.Secondary,
                style = Stroke(width = 1.6.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))),
            )
        }

        // Legend & X endpoints
        val leg = measurer.measure("实线: F0音高(Hz)  虚线: 声音重量(0-100)", labelStyle)
        drawText(leg, topLeft = Offset(leftPad + 4f, 0f))
        drawText(measurer.measure("0s", labelStyle), topLeft = Offset(leftPad, topPad + h + 4f))
        val endTxt = measurer.measure("${maxT.roundToInt()}s", labelStyle)
        drawText(endTxt, topLeft = Offset(leftPad + w - endTxt.size.width, topPad + h + 4f))
    }
}
