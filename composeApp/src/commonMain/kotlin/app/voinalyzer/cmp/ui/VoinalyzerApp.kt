package app.voinalyzer.cmp.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.voinalyzer.cmp.audio.PlatformAudioRecorder
import app.voinalyzer.cmp.audio.currentTimeMillis
import app.voinalyzer.cmp.audio.formatOneDecimal
import app.voinalyzer.cmp.audio.formatTwoDecimals
import app.voinalyzer.cmp.dsp.VoiceAnalyzer
import app.voinalyzer.cmp.io.HistoryRepository
import app.voinalyzer.cmp.io.PlatformStorage
import app.voinalyzer.cmp.io.WavCodec
import app.voinalyzer.cmp.ml.PlatformOnnxEngine
import app.voinalyzer.cmp.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class AppTab(val label: String, val icon: ImageVector) {
    LIVE("实时监测", Icons.Outlined.GraphicEq),
    GUIDED("90秒体检", Icons.Outlined.Mic),
    REPORT("全景报告", Icons.Outlined.Assessment),
    HISTORY("历史对比", Icons.AutoMirrored.Outlined.CompareArrows),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoinalyzerApp(
    platformName: String,
    requestMicPermission: ((Boolean) -> Unit) -> Unit,
    pickWavFile: (onPicked: (String, ByteArray) -> Unit, onError: (String) -> Unit) -> Unit,
) {
    VoinalyzerTheme {
        val scope = rememberCoroutineScope()
        val recorder = remember { PlatformAudioRecorder() }
        val onnxStatus = remember { PlatformOnnxEngine.getStatus() }

        var activeTab by remember { mutableStateOf(AppTab.LIVE) }
        var targetProfile by remember { mutableStateOf(TargetProfile.MTF) }
        var customTarget by remember { mutableStateOf(HistoryRepository.loadCustomTarget()) }

        val target = if (targetProfile == TargetProfile.CUSTOM && customTarget != null) {
            customTarget!!
        } else {
            DEFAULT_TARGETS.getValue(targetProfile)
        }

        // Live monitor state
        var isLiveRunning by remember { mutableStateOf(false) }
        var isLiveRecordingForReport by remember { mutableStateOf(false) }
        var liveTelemetry by remember { mutableStateOf(LiveTelemetry(voiced = false, rmsDb = -80.0, clipping = false)) }
        var pitchHistory by remember { mutableStateOf<List<Double?>>(List(72) { null }) }
        var fullnessTrail by remember { mutableStateOf<List<Pair<Double, Double>>>(emptyList()) }

        // Guided 90s protocol state
        var activeStepIdx by remember { mutableStateOf(0) }
        var isStepRecording by remember { mutableStateOf(false) }
        val recordedSteps = remember { mutableStateMapOf<String, Pair<FloatArray, Int>>() }

        // Analysis, full in-session reports, and persisted history
        var isAnalyzing by remember { mutableStateOf(false) }
        var statusBanner by remember { mutableStateOf<String?>(null) }
        var errorBanner by remember { mutableStateOf<String?>(null) }
        val fullReports = remember { mutableStateMapOf<String, VoiceReport>() }
        val historyItems = remember {
            mutableStateListOf<SavedHistoryItem>().apply {
                addAll(HistoryRepository.loadHistory())
            }
        }
        var selectedReportId by remember { mutableStateOf<String?>(null) }
        var compareAId by remember { mutableStateOf<String?>(historyItems.getOrNull(1)?.id) }
        var compareBId by remember { mutableStateOf<String?>(historyItems.getOrNull(0)?.id) }

        val currentReport = selectedReportId?.let { fullReports[it] } ?: fullReports.values.maxByOrNull { it.timestampMs }

        DisposableEffect(Unit) {
            onDispose {
                if (recorder.isRecording) recorder.stop()
            }
        }

        fun runOfflineAnalysis(
            samples: FloatArray,
            sr: Int,
            label: String,
            saveWav: Boolean = true,
            asCustomReference: Boolean = false,
        ) {
            if (isAnalyzing) return
            errorBanner = null
            statusBanner = if (asCustomReference) "正在提取参考声学标尺..." else "正在本地离线执行多维声学分析..."
            isAnalyzing = true
            scope.launch {
                try {
                    val report = withContext(Dispatchers.Default) {
                        val now = currentTimeMillis()
                        val id = "rep_$now"
                        val wavPath = if (saveWav) {
                            PlatformStorage.saveRecordingWav(id, WavCodec.encodeMonoPcm16(samples, sr))
                        } else null
                        VoiceAnalyzer.analyzeFull(
                            samples = samples,
                            sampleRate = sr,
                            targetProfile = if (asCustomReference) TargetProfile.ANDROGYNOUS else targetProfile,
                            label = label,
                            id = id,
                            timestampMs = now,
                            customTarget = customTarget,
                            enableOnnx = true,
                            savedWavPath = wavPath,
                        )
                    }
                    if (asCustomReference) {
                        val refTarget = VoiceAnalyzer.buildCustomTarget(report, label.removePrefix("参考声 · "))
                        customTarget = refTarget
                        HistoryRepository.saveCustomTarget(refTarget)
                        targetProfile = TargetProfile.CUSTOM
                        statusBanner = "已建档「${refTarget.labelZh}」：F0 ${refTarget.f0MinHz.toInt()}–${refTarget.f0MaxHz.toInt()} Hz · VTL ${formatTwoDecimals(refTarget.vtlMinCm)}–${formatTwoDecimals(refTarget.vtlMaxCm)} cm"
                    } else {
                        fullReports[report.id] = report
                        val item = HistoryRepository.toHistoryItem(report)
                        historyItems.add(0, item)
                        HistoryRepository.saveHistory(historyItems)
                        selectedReportId = report.id
                        if (historyItems.size >= 2) {
                            compareBId = historyItems[0].id
                            if (compareAId == null || compareAId == compareBId) {
                                compareAId = historyItems[1].id
                            }
                        }
                        statusBanner = null
                        activeTab = AppTab.REPORT
                    }
                } catch (t: Throwable) {
                    statusBanner = null
                    errorBanner = t.message ?: "声学分析失败，请确认音频包含清晰人声。"
                } finally {
                    isAnalyzing = false
                }
            }
        }

        fun importWavAndRun(asCustomReference: Boolean) {
            pickWavFile(
                { fileName, bytes ->
                    try {
                        val decoded = WavCodec.decode(bytes)
                        val title = if (asCustomReference) "参考声 · $fileName" else "导入 · $fileName"
                        runOfflineAnalysis(
                            samples = decoded.samples,
                            sr = decoded.sampleRate,
                            label = title,
                            saveWav = false,
                            asCustomReference = asCustomReference,
                        )
                    } catch (t: Throwable) {
                        errorBanner = t.message ?: "WAV 解码失败。"
                    }
                },
                { msg -> errorBanner = msg },
            )
        }

        fun startMicSession(recordBuffer: Boolean, onStarted: () -> Unit) {
            errorBanner = null
            requestMicPermission { granted ->
                if (!granted) {
                    errorBanner = "未获得麦克风权限。你仍可在「90秒体检」页导入本地 WAV 文件或点击内置合成样本体验完整分析。"
                    return@requestMicPermission
                }
                recorder.start(
                    recordBuffer = recordBuffer,
                    onLiveChunk = { chunk, sr ->
                        val tel = VoiceAnalyzer.analyzeLiveChunk(chunk, sr, target)
                        scope.launch(Dispatchers.Main) {
                            liveTelemetry = tel
                            pitchHistory = (pitchHistory + tel.f0Hz).takeLast(72)
                            if (tel.voiced && tel.sizeScore != null && tel.weightScore != null) {
                                fullnessTrail = (fullnessTrail + (tel.sizeScore to tel.weightScore)).takeLast(28)
                            }
                        }
                    },
                    onError = { msg ->
                        scope.launch(Dispatchers.Main) {
                            isLiveRunning = false
                            isLiveRecordingForReport = false
                            isStepRecording = false
                            errorBanner = msg
                        }
                    },
                )
                onStarted()
            }
        }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                Surface(color = VoinalyzerTokens.SurfaceLow, tonalElevation = 0.dp) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White)
                                        .border(1.dp, VoinalyzerTokens.OutlineVariant, RoundedCornerShape(6.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Canvas(modifier = Modifier.size(22.dp)) {
                                        val w = size.width
                                        val h = size.height
                                        val barColor = Color(0xFF949496)
                                        val specs = listOf(
                                            Triple(0.20f, 0.085f, 0.20f),
                                            Triple(0.35f, 0.095f, 0.42f),
                                            Triple(0.50f, 0.105f, 0.68f),
                                            Triple(0.65f, 0.095f, 0.42f),
                                            Triple(0.80f, 0.085f, 0.20f),
                                        )
                                        for ((cxN, swN, lenN) in specs) {
                                            val x = w * cxN
                                            val sw = w * swN
                                            val halfLen = (h * lenN * 0.5f - sw * 0.5f).coerceAtLeast(0.5f)
                                            drawLine(
                                                color = barColor,
                                                start = Offset(x, h * 0.5f - halfLen),
                                                end = Offset(x, h * 0.5f + halfLen),
                                                strokeWidth = sw,
                                                cap = StrokeCap.Round,
                                            )
                                        }
                                    }
                                }
                                Column {
                                    Text(
                                        "Voinalyzer CMP",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = VoinalyzerTokens.OnSurface,
                                    )
                                    Text(
                                        "$platformName · ${if (onnxStatus.sileroVadReady) "Silero ONNX 就绪" else "纯 DSP 离线"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VoinalyzerTokens.OnSurfaceVariant,
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (onnxStatus.genderModelReady) {
                                    StatusTag("wav2vec2", VoinalyzerTokens.TertiaryContainer, VoinalyzerTokens.Tertiary)
                                }
                                StatusTag("MD3", VoinalyzerTokens.SurfaceContainer, VoinalyzerTokens.Primary)
                            }
                        }

                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            TargetProfile.entries.forEachIndexed { idx, prof ->
                                SegmentedButton(
                                    selected = targetProfile == prof,
                                    onClick = { targetProfile = prof },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = idx,
                                        count = TargetProfile.entries.size,
                                        baseShape = RoundedCornerShape(6.dp),
                                    ),
                                    colors = SegmentedButtonDefaults.colors(
                                        activeContainerColor = VoinalyzerTokens.PrimaryContainer,
                                        activeContentColor = VoinalyzerTokens.OnPrimaryContainer,
                                        inactiveContainerColor = VoinalyzerTokens.SurfaceContainer,
                                        inactiveContentColor = VoinalyzerTokens.OnSurfaceVariant,
                                        activeBorderColor = VoinalyzerTokens.Outline,
                                        inactiveBorderColor = VoinalyzerTokens.OutlineVariant,
                                    ),
                                    icon = {},
                                ) {
                                    Text(prof.shortZh, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            },
            bottomBar = {
                NavigationBar(containerColor = VoinalyzerTokens.SurfaceLow, tonalElevation = 0.dp) {
                    AppTab.entries.forEach { tab ->
                        val selected = activeTab == tab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { activeTab = tab },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = VoinalyzerTokens.OnPrimaryContainer,
                                selectedTextColor = VoinalyzerTokens.Primary,
                                indicatorColor = VoinalyzerTokens.PrimaryContainer,
                                unselectedIconColor = VoinalyzerTokens.OnSurfaceVariant,
                                unselectedTextColor = VoinalyzerTokens.OnSurfaceVariant,
                            ),
                        )
                    }
                }
            },
        ) { innerPadding ->
            Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                HorizontalDivider(color = VoinalyzerTokens.OutlineVariant, thickness = 1.dp)

                if (statusBanner != null) {
                    BannerStrip(
                        text = statusBanner!!,
                        container = VoinalyzerTokens.PrimaryContainer,
                        content = VoinalyzerTokens.OnPrimaryContainer,
                        showProgress = isAnalyzing,
                        onDismiss = if (!isAnalyzing) ({ statusBanner = null }) else null,
                    )
                }
                if (errorBanner != null) {
                    BannerStrip(
                        text = errorBanner!!,
                        container = VoinalyzerTokens.ErrorContainer,
                        content = VoinalyzerTokens.OnErrorContainer,
                        onDismiss = { errorBanner = null },
                    )
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (activeTab) {
                        AppTab.LIVE -> LiveMonitorScreen(
                            target = target,
                            isLiveRunning = isLiveRunning,
                            isRecordingForReport = isLiveRecordingForReport,
                            telemetry = liveTelemetry,
                            pitchHistory = pitchHistory,
                            fullnessTrail = fullnessTrail,
                            onToggleLive = {
                                if (isLiveRunning) {
                                    recorder.stop()
                                    isLiveRunning = false
                                    isLiveRecordingForReport = false
                                } else {
                                    if (isStepRecording) { recorder.stop(); isStepRecording = false }
                                    pitchHistory = List(72) { null }
                                    fullnessTrail = emptyList()
                                    startMicSession(recordBuffer = false) {
                                        isLiveRunning = true
                                        isLiveRecordingForReport = false
                                    }
                                }
                            },
                            onToggleRecordReport = {
                                if (isLiveRecordingForReport) {
                                    val (pcm, sr) = recorder.stop()
                                    isLiveRunning = false
                                    isLiveRecordingForReport = false
                                    runOfflineAnalysis(pcm, sr, "自由录音 (${target.profile.shortZh})", saveWav = true)
                                } else {
                                    if (isLiveRunning || isStepRecording) {
                                        recorder.stop()
                                        isLiveRunning = false
                                        isStepRecording = false
                                    }
                                    pitchHistory = List(72) { null }
                                    fullnessTrail = emptyList()
                                    startMicSession(recordBuffer = true) {
                                        isLiveRunning = true
                                        isLiveRecordingForReport = true
                                    }
                                }
                            },
                        )

                        AppTab.GUIDED -> GuidedAssessmentScreen(
                            target = target,
                            customTarget = customTarget,
                            onnxStatus = onnxStatus,
                            activeStepIdx = activeStepIdx,
                            isStepRecording = isStepRecording,
                            liveTelemetry = liveTelemetry,
                            recordedSteps = recordedSteps,
                            isAnalyzing = isAnalyzing,
                            onSelectStep = { idx -> if (!isStepRecording) activeStepIdx = idx },
                            onToggleStepRecord = {
                                val step = MANDARIN_90S_STEPS[activeStepIdx]
                                if (isStepRecording) {
                                    val (pcm, sr) = recorder.stop()
                                    isStepRecording = false
                                    if (pcm.isNotEmpty()) recordedSteps[step.id] = pcm to sr
                                } else {
                                    if (isLiveRunning) {
                                        recorder.stop(); isLiveRunning = false; isLiveRecordingForReport = false
                                    }
                                    startMicSession(recordBuffer = true) { isStepRecording = true }
                                }
                            },
                            onAnalyzeCombined = {
                                if (isStepRecording) {
                                    val step = MANDARIN_90S_STEPS[activeStepIdx]
                                    val (pcm, sr) = recorder.stop()
                                    isStepRecording = false
                                    if (pcm.isNotEmpty()) recordedSteps[step.id] = pcm to sr
                                }
                                val ordered = MANDARIN_90S_STEPS.mapNotNull { recordedSteps[it.id] }
                                if (ordered.isEmpty()) {
                                    errorBanner = "请先录制至少 1 个步骤，或导入本地 WAV 文件 / 运行内置合成样本。"
                                } else {
                                    val baseSr = ordered.first().second
                                    val total = ordered.sumOf { it.first.size }
                                    val merged = FloatArray(total)
                                    var off = 0
                                    for ((buf, _) in ordered) { buf.copyInto(merged, off); off += buf.size }
                                    runOfflineAnalysis(merged, baseSr, "90秒引导体检 (${ordered.size}段)", saveWav = true)
                                }
                            },
                            onImportWavAnalyze = { importWavAndRun(asCustomReference = false) },
                            onImportWavReference = { importWavAndRun(asCustomReference = true) },
                            onRunSyntheticDemo = { kind, title ->
                                val synth = VoiceAnalyzer.synthesizeTestVoice(kind, 44100)
                                runOfflineAnalysis(synth, 44100, "演示样本 · $title", saveWav = false)
                            },
                        )

                        AppTab.REPORT -> ReportScreen(
                            report = currentReport,
                            onGoGuided = { activeTab = AppTab.GUIDED },
                        )

                        AppTab.HISTORY -> HistoryCompareScreen(
                            items = historyItems,
                            fullReports = fullReports,
                            selectedReportId = selectedReportId,
                            compareAId = compareAId,
                            compareBId = compareBId,
                            target = target,
                            onViewReport = { id ->
                                if (fullReports.containsKey(id)) {
                                    selectedReportId = id
                                    activeTab = AppTab.REPORT
                                } else {
                                    statusBanner = "该历史记录为上次会话持久化的摘要，支持下方 A/B 雷达与象限对比。"
                                }
                            },
                            onSelectCompareA = { compareAId = it },
                            onSelectCompareB = { compareBId = it },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusTag(text: String, bg: Color, fg: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = bg,
        border = BorderStroke(1.dp, VoinalyzerTokens.OutlineVariant),
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = fg,
        )
    }
}

@Composable
private fun BannerStrip(
    text: String,
    container: Color,
    content: Color,
    showProgress: Boolean = false,
    onDismiss: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(container)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showProgress) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = content)
        }
        Text(text = text, color = content, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        if (onDismiss != null) {
            Text(
                "关闭",
                color = content,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.clickable(onClick = onDismiss),
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = VoinalyzerTokens.SurfaceContainer,
        border = BorderStroke(1.dp, VoinalyzerTokens.OutlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = VoinalyzerTokens.OnSurface)
                if (subtitle != null) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = VoinalyzerTokens.OnSurfaceVariant)
                }
            }
            content()
        }
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    hint: String? = null,
    accent: Color = VoinalyzerTokens.OnSurface,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = VoinalyzerTokens.SurfaceLow,
        border = BorderStroke(1.dp, VoinalyzerTokens.OutlineVariant),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = VoinalyzerTokens.OnSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium, color = accent, maxLines = 1)
            if (hint != null) {
                Text(hint, style = MaterialTheme.typography.labelSmall, color = VoinalyzerTokens.OnSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun LiveMonitorScreen(
    target: TargetRanges,
    isLiveRunning: Boolean,
    isRecordingForReport: Boolean,
    telemetry: LiveTelemetry,
    pitchHistory: List<Double?>,
    fullnessTrail: List<Pair<Double, Double>>,
    onToggleLive: () -> Unit,
    onToggleRecordReport: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SectionCard(
                title = "原生低延迟实时声学监测",
                subtitle = "目标：${target.labelZh} · 音高 ${target.f0MinHz.toInt()}–${target.f0MaxHz.toInt()} Hz · VTL ${formatOneDecimal(target.vtlMinCm)}–${formatOneDecimal(target.vtlMaxCm)} cm",
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onToggleLive,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isLiveRunning && !isRecordingForReport) VoinalyzerTokens.ErrorContainer else VoinalyzerTokens.PrimaryContainer,
                            contentColor = if (isLiveRunning && !isRecordingForReport) VoinalyzerTokens.OnErrorContainer else VoinalyzerTokens.OnPrimaryContainer,
                        ),
                    ) {
                        Icon(
                            if (isLiveRunning && !isRecordingForReport) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (isLiveRunning && !isRecordingForReport) "停止实时监测" else "开启实时监测")
                    }

                    OutlinedButton(
                        onClick = onToggleRecordReport,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, if (isRecordingForReport) VoinalyzerTokens.Error else VoinalyzerTokens.Outline),
                    ) {
                        Icon(
                            if (isRecordingForReport) Icons.Outlined.StopCircle else Icons.Outlined.FiberManualRecord,
                            contentDescription = null,
                            tint = if (isRecordingForReport) VoinalyzerTokens.Error else VoinalyzerTokens.Secondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (isRecordingForReport) "停止并出报告" else "录制并出报告",
                            color = if (isRecordingForReport) VoinalyzerTokens.Error else VoinalyzerTokens.OnSurface,
                        )
                    }
                }

                val normLevel = ((telemetry.rmsDb + 60.0) / 56.0).coerceIn(0.0, 1.0).toFloat()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (telemetry.clipping) "削波过载" else if (telemetry.voiced) "浊音激活" else "静音待机",
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            telemetry.clipping -> VoinalyzerTokens.Error
                            telemetry.voiced -> VoinalyzerTokens.Tertiary
                            else -> VoinalyzerTokens.OnSurfaceVariant
                        },
                    )
                    LinearProgressIndicator(
                        progress = { normLevel },
                        modifier = Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)),
                        color = if (telemetry.clipping) VoinalyzerTokens.Error else VoinalyzerTokens.Primary,
                        trackColor = VoinalyzerTokens.SurfaceHighest,
                    )
                    Text("${formatOneDecimal(telemetry.rmsDb)} dB", style = MaterialTheme.typography.labelSmall, color = VoinalyzerTokens.OnSurfaceVariant)
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = "实时音高 F0",
                        value = telemetry.f0Hz?.let { "${formatOneDecimal(it)} Hz" } ?: "--",
                        hint = if (telemetry.inPitchTarget) "已命中目标带" else "目标 ${target.f0MinHz.toInt()}–${target.f0MaxHz.toInt()}",
                        accent = if (telemetry.inPitchTarget) VoinalyzerTokens.Tertiary else VoinalyzerTokens.Primary,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "共鸣亮度 / VTL",
                        value = telemetry.sizeScore?.let { "${it.roundToInt()}/100" } ?: "--",
                        hint = telemetry.vtlCm?.let { "VTL ${formatTwoDecimals(it)} cm" } ?: "待检测",
                        accent = VoinalyzerTokens.Primary,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = "声音重量",
                        value = telemetry.weightScore?.let { "${it.roundToInt()}/100" } ?: "--",
                        hint = "目标 ${target.weightMin.toInt()}–${target.weightMax.toInt()}",
                        accent = VoinalyzerTokens.Secondary,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "饱满度象限",
                        value = telemetry.quadrantZh ?: "--",
                        hint = "尺寸×重量联动",
                        accent = VoinalyzerTokens.OnSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item {
            SectionCard(
                title = "实时音高轨迹（F0 曲线 + 目标阴影带）",
                subtitle = "160ms 滑动窗口，含 Iseli-Alwan H1*-H2* 共振峰补偿，100% 本地内存直算",
            ) {
                LivePitchCanvas(historyHz = pitchHistory, target = target)
            }
        }

        item {
            SectionCard(
                title = "尺寸 × 重量饱满度实时定位",
                subtitle = "点位落入斜向平衡带与目标框内时，发声既自然又省力",
            ) {
                FullnessMatrixCanvas(
                    sizeScore = telemetry.sizeScore,
                    weightScore = telemetry.weightScore,
                    target = target,
                    trail = fullnessTrail,
                )
            }
        }
    }
}

@Composable
private fun GuidedAssessmentScreen(
    target: TargetRanges,
    customTarget: TargetRanges?,
    onnxStatus: app.voinalyzer.cmp.ml.OnnxStatus,
    activeStepIdx: Int,
    isStepRecording: Boolean,
    liveTelemetry: LiveTelemetry,
    recordedSteps: Map<String, Pair<FloatArray, Int>>,
    isAnalyzing: Boolean,
    onSelectStep: (Int) -> Unit,
    onToggleStepRecord: () -> Unit,
    onAnalyzeCombined: () -> Unit,
    onImportWavAnalyze: () -> Unit,
    onImportWavReference: () -> Unit,
    onRunSyntheticDemo: (String, String) -> Unit,
) {
    val step = MANDARIN_90S_STEPS[activeStepIdx]
    val recorded = recordedSteps[step.id]

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SectionCard(
                title = "90 秒中文标准引导体检",
                subtitle = "逐段录制单元音、滑音、短文朗读、音量抗压与即兴口语，自动合并并本地持久化保存",
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MANDARIN_90S_STEPS.forEachIndexed { idx, s ->
                        val done = recordedSteps.containsKey(s.id)
                        val selected = idx == activeStepIdx
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = when {
                                selected -> VoinalyzerTokens.PrimaryContainer
                                done -> VoinalyzerTokens.TertiaryContainer
                                else -> VoinalyzerTokens.SurfaceLow
                            },
                            border = BorderStroke(1.dp, if (selected) VoinalyzerTokens.Primary else VoinalyzerTokens.OutlineVariant),
                            modifier = Modifier.weight(1f).clickable { onSelectStep(idx) },
                        ) {
                            Column(
                                modifier = Modifier.padding(vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("第${s.order}步", style = MaterialTheme.typography.labelMedium, color = if (selected) VoinalyzerTokens.OnPrimaryContainer else VoinalyzerTokens.OnSurface)
                                Text(if (done) "已录" else "${s.durationSec}s", style = MaterialTheme.typography.labelSmall, color = if (done) VoinalyzerTokens.Tertiary else VoinalyzerTokens.OnSurfaceVariant)
                            }
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = VoinalyzerTokens.SurfaceLow,
                    border = BorderStroke(1.dp, VoinalyzerTokens.OutlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${step.order}. ${step.title}（建议 ${step.durationSec} 秒）", style = MaterialTheme.typography.titleSmall, color = VoinalyzerTokens.Primary)
                        Text(step.instruction, style = MaterialTheme.typography.bodySmall, color = VoinalyzerTokens.OnSurfaceVariant)
                        Surface(shape = RoundedCornerShape(4.dp), color = VoinalyzerTokens.SurfaceContainer, modifier = Modifier.fillMaxWidth()) {
                            Text(step.prompt, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodyMedium, color = VoinalyzerTokens.OnSurface)
                        }
                        if (recorded != null) {
                            val sec = recorded.first.size.toDouble() / recorded.second
                            Text("本步已录制 ${formatOneDecimal(sec)} 秒（${recorded.second} Hz 原生 PCM）", style = MaterialTheme.typography.labelSmall, color = VoinalyzerTokens.Tertiary)
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onToggleStepRecord,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isStepRecording) VoinalyzerTokens.ErrorContainer else VoinalyzerTokens.PrimaryContainer,
                            contentColor = if (isStepRecording) VoinalyzerTokens.OnErrorContainer else VoinalyzerTokens.OnPrimaryContainer,
                        ),
                    ) {
                        Icon(if (isStepRecording) Icons.Outlined.Stop else Icons.Outlined.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isStepRecording) "结束本步录音" else if (recorded != null) "重录本步" else "开始录制本步")
                    }

                    Button(
                        onClick = onAnalyzeCombined,
                        enabled = !isAnalyzing && (recordedSteps.isNotEmpty() || isStepRecording),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VoinalyzerTokens.TertiaryContainer,
                            contentColor = VoinalyzerTokens.OnTertiaryContainer,
                        ),
                    ) {
                        Icon(Icons.Outlined.Analytics, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("生成全景报告 (${recordedSteps.size}/5)")
                    }
                }

                if (isStepRecording) {
                    Text(
                        "正在录音中 · 当前电平 ${formatOneDecimal(liveTelemetry.rmsDb)} dB · 实时音高 ${liveTelemetry.f0Hz?.let { "${formatOneDecimal(it)} Hz" } ?: "--"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = VoinalyzerTokens.Primary,
                    )
                }
            }
        }

        item {
            SectionCard(
                title = "WAV 文件导入 & 自定义参考声标尺",
                subtitle = customTarget?.let { "当前参考声：${it.labelZh}（F0 ${it.f0MinHz.toInt()}–${it.f0MaxHz.toInt()} Hz · VTL ${formatTwoDecimals(it.vtlMinCm)}–${formatTwoDecimals(it.vtlMaxCm)} cm）" }
                    ?: "支持导入 8/16/24/32-bit PCM 或 Float WAV 文件进行离线分析，或导入理想音色建立个人专属参考区",
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onImportWavAnalyze,
                        enabled = !isAnalyzing,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, VoinalyzerTokens.Outline),
                    ) {
                        Icon(Icons.Outlined.AudioFile, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("导入 WAV 分析")
                    }
                    OutlinedButton(
                        onClick = onImportWavReference,
                        enabled = !isAnalyzing,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, VoinalyzerTokens.Outline),
                    ) {
                        Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("设为参考声标尺")
                    }
                }
                Text(
                    "ONNX 状态：Silero VAD v5 [${if (onnxStatus.sileroVadReady) "已启用" else "DSP接管"}] · wav2vec2 感知模型 [${if (onnxStatus.genderModelReady) "已启用" else "DSP接管"}]",
                    style = MaterialTheme.typography.labelSmall,
                    color = VoinalyzerTokens.OnSurfaceVariant,
                )
            }
        }

        item {
            SectionCard(
                title = "内置物理合成样本速测（免麦克风验证）",
                subtitle = "离线合成 4 种典型嗓音状态，立即验证当前「${target.profile.shortZh}」目标区的完整报告",
            ) {
                val demos = listOf(
                    "fem_balanced" to "女性明亮平衡样本",
                    "masc_balanced" to "男性浑厚平衡样本",
                    "overfull_buzzy" to "过满 / 嗡嗡感样本",
                    "underfull_hollow" to "空洞 / 漏气样本",
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    demos.chunked(2).forEach { pair ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { (kind, label) ->
                                OutlinedButton(
                                    onClick = { onRunSyntheticDemo(kind, label) },
                                    enabled = !isAnalyzing,
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.weight(1f),
                                    border = BorderStroke(1.dp, VoinalyzerTokens.OutlineVariant),
                                ) {
                                    Text(label, style = MaterialTheme.typography.labelMedium, color = VoinalyzerTokens.OnSurface)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportScreen(
    report: VoiceReport?,
    onGoGuided: () -> Unit,
) {
    if (report == null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Outlined.Assessment, contentDescription = null, tint = VoinalyzerTokens.OnSurfaceVariant, modifier = Modifier.size(40.dp))
            Spacer(Modifier.height(10.dp))
            Text("暂无本次会话分析报告", style = MaterialTheme.typography.titleMedium, color = VoinalyzerTokens.OnSurface)
            Spacer(Modifier.height(4.dp))
            Text(
                "请先在「实时监测」录制自由语音，或在「90秒体检」完成引导录制 / 导入 WAV / 运行演示样本。",
                style = MaterialTheme.typography.bodySmall,
                color = VoinalyzerTokens.OnSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = onGoGuided,
                shape = RoundedCornerShape(6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VoinalyzerTokens.PrimaryContainer,
                    contentColor = VoinalyzerTokens.OnPrimaryContainer,
                ),
            ) {
                Text("前往 90 秒体检 / WAV 导入")
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            val qColor = when (report.quality.status) {
                "good" -> VoinalyzerTokens.Tertiary
                "warn" -> VoinalyzerTokens.Warn
                else -> VoinalyzerTokens.Error
            }
            SectionCard(
                title = report.label,
                subtitle = "目标：${report.target.labelZh} · ${report.quality.sampleRateHz} Hz · 有效人声 ${formatOneDecimal(report.quality.speechDurationSec)}s / ${formatOneDecimal(report.quality.durationSec)}s · SNR ${formatOneDecimal(report.quality.snrDb)} dB · VAD=${report.quality.vadBackend}",
            ) {
                Text(report.diagnostics.summaryZh, style = MaterialTheme.typography.bodyMedium, color = VoinalyzerTokens.OnSurface)

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = "录音质检",
                        value = when (report.quality.status) { "good" -> "良好"; "warn" -> "可分析"; else -> "偏低" },
                        hint = "带宽 ${report.quality.effectiveBandwidthHz.roundToInt()} Hz",
                        accent = qColor,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "听觉女性倾向参考",
                        value = report.advanced.overallFeminineTendency?.let { "${it.roundToInt()}%" } ?: "--",
                        hint = if (report.advanced.perceptualBackend == "wav2vec2_age_gender_onnx") "wav2vec2 ONNX" else "DSP 物理合成",
                        accent = VoinalyzerTokens.Primary,
                        modifier = Modifier.weight(1f),
                    )
                }

                if (report.quality.warnings.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        report.quality.warnings.forEach { w ->
                            Text("• $w", style = MaterialTheme.typography.bodySmall, color = VoinalyzerTokens.Warn)
                        }
                    }
                }
            }
        }

        item {
            SectionCard(
                title = "六大支柱参考雷达图",
                subtitle = "音高 / 共鸣尺寸 / 声音重量 / 语调风格 / 耐力稳定 / 健康安全（0–100）",
            ) {
                RadarPillarCanvas(scores = report.diagnostics.pillarScores)
            }
        }

        item {
            SectionCard(
                title = "尺寸 × 重量饱满度象限",
                subtitle = "${report.fullness.labelZh} — ${report.fullness.explanationZh}",
            ) {
                FullnessMatrixCanvas(
                    sizeScore = report.fullness.sizeScore,
                    weightScore = report.fullness.weightScore,
                    target = report.target,
                )
            }
        }

        item {
            SectionCard(
                title = "时间轴耐力漂移曲线",
                subtitle = "音高漂移 ${report.stability.f0DriftStPerMin?.let { "${formatOneDecimal(it)} 半音/分" } ?: "N/A"} · 换声断层 ${report.stability.pitchBreakCount} 次",
            ) {
                TimelineDriftCanvas(timeline = report.stability.timeline, target = report.target)
            }
        }

        item {
            SectionCard(title = "一、核心声学四维（含数据解读）") {
                DetailRow(
                    "音高 (Pitch · Viterbi DP)",
                    "中位数 ${report.pitch.f0MedianHz?.let { "${formatOneDecimal(it)} Hz" } ?: "N/A"} · P10–P90: ${report.pitch.f0P10Hz?.roundToInt() ?: "--"}–${report.pitch.f0P90Hz?.roundToInt() ?: "--"} Hz · 目标区占比 ${report.pitch.targetZoneRatio?.let { "${(it * 100).roundToInt()}%" } ?: "N/A"}",
                    report.diagnostics.metricNotes["pitch"],
                )
                DetailRow(
                    "声道尺寸 (Size)",
                    "估算 VTL ${report.resonance.vtlCm?.let { "${formatTwoDecimals(it)} cm" } ?: "N/A"} · 亮度 ${report.resonance.sizeScore?.let { "${formatOneDecimal(it)}/100" } ?: "N/A"} · F1=${report.resonance.f1Hz?.roundToInt() ?: "--"} / F2=${report.resonance.f2Hz?.roundToInt() ?: "--"} / F3=${report.resonance.f3Hz?.roundToInt() ?: "--"} / F4=${report.resonance.f4Hz?.roundToInt() ?: "--"} Hz",
                    report.diagnostics.metricNotes["resonance"],
                )
                DetailRow(
                    "声音重量 (Weight · H1*-H2*)",
                    "重量 ${report.weight.weightScore?.let { "${formatOneDecimal(it)}/100" } ?: "N/A"} · 气声 ${report.weight.breathinessScore?.let { "${formatOneDecimal(it)}/100" } ?: "N/A"} · H1*-H2*=${report.weight.h1H2Db?.let { "${formatOneDecimal(it)} dB" } ?: "N/A"} · Alpha=${report.weight.alphaRatioDb?.let { "${formatOneDecimal(it)} dB" } ?: "N/A"} · HNR=${report.weight.hnrDb?.let { "${formatOneDecimal(it)} dB" } ?: "N/A"}",
                    report.diagnostics.metricNotes["weight"],
                )
                DetailRow(
                    "饱满度 (Fullness)",
                    "${report.fullness.labelZh}（偏差 ${report.fullness.balanceGap?.let { formatOneDecimal(it) } ?: "N/A"}）",
                    report.fullness.explanationZh,
                )
            }
        }

        item {
            SectionCard(title = "二、风格构音、稳定性与高阶物理声学") {
                DetailRow(
                    "清擦音与元音空间",
                    "清擦音 COG ${report.style.fricativeCogHz?.let { "${it.roundToInt()} Hz" } ?: "N/A"} · 近似元音空间 VSA ${report.style.vsaHz2?.let { "${it.roundToInt()} Hz²" } ?: "N/A"}",
                    report.diagnostics.metricNotes["fricative"],
                )
                DetailRow(
                    "起音、中文语调与分句尾音",
                    "起音 ${report.style.onsetAttackMs?.let { "${formatOneDecimal(it)} ms" } ?: "N/A"} · 去字调起伏 ${report.style.macroIntonationSdSt?.let { "${formatTwoDecimals(it)} st" } ?: "N/A"} · 句尾轻扬 ${report.advanced.uptalkRatio?.let { "${(it * 100).roundToInt()}%" } ?: "N/A"} · 句首→尾落差 ${report.advanced.clauseDropSt?.let { "${formatOneDecimal(it)} st" } ?: "N/A"}",
                    "气泡音 ${report.style.vocalFryRatio?.let { "${(it * 100).roundToInt()}%" } ?: "N/A"} · 鼻化度 A1–P0 ${report.style.nasalityA1P0Db?.let { "${formatOneDecimal(it)} dB" } ?: "N/A"}",
                )
                DetailRow(
                    "嗓音健康与周期微扰",
                    "Jitter ${report.stability.jitterPct?.let { "${formatTwoDecimals(it)}%" } ?: "N/A"} · Shimmer ${report.stability.shimmerPct?.let { "${formatTwoDecimals(it)}%" } ?: "N/A"} · 挤压风险 ${report.stability.strainRisk.uppercase()} · 漏气风险 ${report.stability.breathinessRisk.uppercase()}",
                    report.stability.healthNotes.firstOrNull(),
                )
                DetailRow(
                    "声门逆滤波 (IAIF) 与精细声道几何",
                    "开商 OQ=${report.advanced.glottalOq?.let { formatTwoDecimals(it) } ?: "N/A"} · NAQ=${report.advanced.glottalNaq?.let { formatTwoDecimals(it) } ?: "N/A"} · 带宽 B1=${report.resonance.b1Hz?.roundToInt() ?: "--"} / B2=${report.resonance.b2Hz?.roundToInt() ?: "--"} / B3=${report.resonance.b3Hz?.roundToInt() ?: "--"} / B4=${report.resonance.b4Hz?.roundToInt() ?: "--"} Hz",
                    "梨状窝反共振峰零点 ${report.advanced.piriformZeroHz?.let { "${it.roundToInt()} Hz" } ?: "N/A"} · F2/F1=${report.advanced.f2F1Ratio ?: "--"} · F3/F2=${report.advanced.f3F2Ratio ?: "--"}",
                )
                DetailRow(
                    "心理声学 (Bark)、呼吸群与 VOT",
                    "感知尖锐度 ${report.advanced.sharpnessAcum?.let { "${formatTwoDecimals(it)} acum" } ?: "N/A"} · 4Hz 语流波动 ${report.advanced.modulation4HzScore?.let { "${it.roundToInt()}/100" } ?: "N/A"} · VOT 代理 ${report.advanced.votProxyMs?.let { "${it.roundToInt()} ms" } ?: "N/A"}",
                    "换气吸气 ${report.advanced.breathCount} 次（重心 ${report.advanced.breathCentroidHz?.let { "${it.roundToInt()} Hz" } ?: "N/A"}）· 平均呼吸群 ${report.advanced.avgBreathGroupSec?.let { "${formatOneDecimal(it)}s" } ?: "N/A"}",
                )
            }
        }

        item {
            SectionCard(
                title = "三、定制分步训练处方",
                subtitle = "按优先级从高到低排列，每次练习控制在 10–15 分钟，出现喉咙干涩或刺痛请立即停练补水",
            ) {
                if (report.diagnostics.strengths.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("优势与已达标项", style = MaterialTheme.typography.labelMedium, color = VoinalyzerTokens.Tertiary)
                        report.diagnostics.strengths.forEach { s ->
                            Text("✓ $s", style = MaterialTheme.typography.bodySmall, color = VoinalyzerTokens.OnSurface)
                        }
                    }
                    HorizontalDivider(color = VoinalyzerTokens.OutlineVariant)
                }

                report.diagnostics.trainingPlan.forEach { ex ->
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = VoinalyzerTokens.SurfaceLow,
                        border = BorderStroke(1.dp, VoinalyzerTokens.OutlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(shape = RoundedCornerShape(4.dp), color = VoinalyzerTokens.PrimaryContainer) {
                                    Text(ex.priority, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = VoinalyzerTokens.OnPrimaryContainer)
                                }
                                Text(ex.title, style = MaterialTheme.typography.titleSmall, color = VoinalyzerTokens.OnSurface)
                            }
                            Text("针对：${ex.targetIssue}", style = MaterialTheme.typography.labelSmall, color = VoinalyzerTokens.Secondary)
                            Text("目标：${ex.goalZh}", style = MaterialTheme.typography.bodySmall, color = VoinalyzerTokens.OnSurface)
                            ex.steps.forEachIndexed { i, st ->
                                Text("${i + 1}. $st", style = MaterialTheme.typography.bodySmall, color = VoinalyzerTokens.OnSurfaceVariant)
                            }
                            Text("自查标准：${ex.selfCheck}", style = MaterialTheme.typography.labelSmall, color = VoinalyzerTokens.Tertiary)
                            Text("建议剂量：${ex.dosage}", style = MaterialTheme.typography.labelSmall, color = VoinalyzerTokens.OnSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(title: String, metrics: String, note: String?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoinalyzerTokens.SurfaceLow, RoundedCornerShape(6.dp))
            .border(1.dp, VoinalyzerTokens.OutlineVariant, RoundedCornerShape(6.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = VoinalyzerTokens.Primary)
        Text(metrics, style = MaterialTheme.typography.bodySmall, color = VoinalyzerTokens.OnSurface)
        if (!note.isNullOrBlank()) {
            Text(note, style = MaterialTheme.typography.bodySmall, color = VoinalyzerTokens.OnSurfaceVariant)
        }
    }
}

@Composable
private fun HistoryCompareScreen(
    items: List<SavedHistoryItem>,
    fullReports: Map<String, VoiceReport>,
    selectedReportId: String?,
    compareAId: String?,
    compareBId: String?,
    target: TargetRanges,
    onViewReport: (String) -> Unit,
    onSelectCompareA: (String) -> Unit,
    onSelectCompareB: (String) -> Unit,
) {
    if (items.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.AutoMirrored.Outlined.CompareArrows, contentDescription = null, tint = VoinalyzerTokens.OnSurfaceVariant, modifier = Modifier.size(38.dp))
            Spacer(Modifier.height(8.dp))
            Text("暂无本地历史记录", style = MaterialTheme.typography.titleMedium, color = VoinalyzerTokens.OnSurface)
            Text("分析记录会自动持久化保存在本机，生成 2 份及以上即可在此做雷达与象限 A/B 对比。", style = MaterialTheme.typography.bodySmall, color = VoinalyzerTokens.OnSurfaceVariant)
        }
        return
    }

    val itemA = items.firstOrNull { it.id == compareAId }
    val itemB = items.firstOrNull { it.id == compareBId }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (itemA != null && itemB != null && itemA.id != itemB.id) {
            item {
                SectionCard(
                    title = "A / B 纵向进步对比（跨会话持久化）",
                    subtitle = "基准 A（柔灰紫）：${itemA.label}  →  当前 B（板岩蓝）：${itemB.label}",
                ) {
                    RadarPillarCanvas(scores = itemB.pillarScores, compareScores = itemA.pillarScores)
                    FullnessMatrixCanvas(
                        sizeScore = itemB.sizeScore,
                        weightScore = itemB.weightScore,
                        target = target,
                        compareFrom = if (itemA.sizeScore != null && itemA.weightScore != null) itemA.sizeScore to itemA.weightScore else null,
                    )
                    val df0 = if (itemA.f0MedianHz != null && itemB.f0MedianHz != null) itemB.f0MedianHz - itemA.f0MedianHz else null
                    val dvtl = if (itemA.vtlCm != null && itemB.vtlCm != null) itemB.vtlCm - itemA.vtlCm else null
                    val dwt = if (itemA.weightScore != null && itemB.weightScore != null) itemB.weightScore - itemA.weightScore else null
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricTile("F0 变化", df0?.let { "${if (it >= 0) "+" else ""}${formatOneDecimal(it)} Hz" } ?: "--", modifier = Modifier.weight(1f))
                        MetricTile("VTL 变化", dvtl?.let { "${if (it >= 0) "+" else ""}${formatTwoDecimals(it)} cm" } ?: "--", modifier = Modifier.weight(1f))
                        MetricTile("重量变化", dwt?.let { "${if (it >= 0) "+" else ""}${formatOneDecimal(it)}" } ?: "--", modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        items(items, key = { it.id }) { rep ->
            val isA = rep.id == compareAId
            val isB = rep.id == compareBId
            val isViewing = rep.id == selectedReportId
            val hasFull = fullReports.containsKey(rep.id)
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = VoinalyzerTokens.SurfaceContainer,
                border = BorderStroke(1.dp, if (isViewing) VoinalyzerTokens.Primary else VoinalyzerTokens.OutlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(rep.label, style = MaterialTheme.typography.titleSmall, color = VoinalyzerTokens.OnSurface)
                        Text(rep.profile.shortZh, style = MaterialTheme.typography.labelSmall, color = VoinalyzerTokens.Primary)
                    }
                    Text(
                        "F0 ${rep.f0MedianHz?.let { "${formatOneDecimal(it)} Hz" } ?: "--"} · VTL ${rep.vtlCm?.let { "${formatTwoDecimals(it)} cm" } ?: "--"} · 重量 ${rep.weightScore?.roundToInt() ?: "--"} · ${rep.fullnessLabelZh}",
                        style = MaterialTheme.typography.bodySmall,
                        color = VoinalyzerTokens.OnSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasFull) {
                            OutlinedButton(
                                onClick = { onViewReport(rep.id) },
                                shape = RoundedCornerShape(6.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("查看报告", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        FilterChip(
                            selected = isA,
                            onClick = { onSelectCompareA(rep.id) },
                            label = { Text("设为基准 A", style = MaterialTheme.typography.labelSmall) },
                            shape = RoundedCornerShape(6.dp),
                        )
                        FilterChip(
                            selected = isB,
                            onClick = { onSelectCompareB(rep.id) },
                            label = { Text("设为对比 B", style = MaterialTheme.typography.labelSmall) },
                            shape = RoundedCornerShape(6.dp),
                        )
                    }
                }
            }
        }
    }
}
