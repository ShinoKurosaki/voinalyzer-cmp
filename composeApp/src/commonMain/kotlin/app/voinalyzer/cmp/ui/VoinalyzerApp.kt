package app.voinalyzer.cmp.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.voinalyzer.cmp.audio.PlatformAudioPlayer
import app.voinalyzer.cmp.audio.PlatformAudioRecorder
import app.voinalyzer.cmp.audio.currentTimeMillis
import app.voinalyzer.cmp.audio.formatOneDecimal
import app.voinalyzer.cmp.audio.formatTwoDecimals
import app.voinalyzer.cmp.dsp.VoiceAnalyzer
import app.voinalyzer.cmp.io.HistoryRepository
import app.voinalyzer.cmp.io.PlatformStorage
import app.voinalyzer.cmp.io.WavCodec
import app.voinalyzer.cmp.ml.OnnxModelSlot
import app.voinalyzer.cmp.ml.PlatformOnnxEngine
import app.voinalyzer.cmp.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class AppTab(val label: String, val icon: ImageVector) {
    LIVE("实时", Icons.Outlined.GraphicEq),
    GUIDED("体检", Icons.Outlined.Mic),
    REPORT("报告", Icons.Outlined.Assessment),
    HISTORY("历史", Icons.AutoMirrored.Outlined.CompareArrows),
}

@Composable
fun VoinalyzerApp(
    platformName: String,
    requestMicPermission: ((Boolean) -> Unit) -> Unit,
    pickWavFile: (onPicked: (String, ByteArray) -> Unit, onError: (String) -> Unit) -> Unit,
    pickOnnxFile: (slot: OnnxModelSlot, onStaged: (String) -> Unit, onError: (String) -> Unit) -> Unit,
) {
    var darkTheme by remember { mutableStateOf(false) }

    VoinalyzerTheme(darkTheme = darkTheme) {
        val c = LedgerColors
        val scope = rememberCoroutineScope()
        val recorder = remember { PlatformAudioRecorder() }
        val audioPlayer = remember { PlatformAudioPlayer() }
        val snackbarHostState = remember { SnackbarHostState() }

        // Playback state
        var playingPath by remember { mutableStateOf<String?>(null) }
        var isAudioPlaying by remember { mutableStateOf(false) }
        var playPosSec by remember { mutableStateOf(0.0) }
        var playDurSec by remember { mutableStateOf(0.0) }

        var activeTab by remember { mutableStateOf(AppTab.LIVE) }
        var targetProfile by remember { mutableStateOf(TargetProfile.MTF) }
        var customTarget by remember { mutableStateOf(HistoryRepository.loadCustomTarget()) }
        var showTargetMenu by remember { mutableStateOf(false) }
        var showModelsDialog by remember { mutableStateOf(false) }
        var onnxStatus by remember { mutableStateOf(PlatformOnnxEngine.getStatus()) }
        var importingModelSlot by remember { mutableStateOf<OnnxModelSlot?>(null) }

        val target = if (targetProfile == TargetProfile.CUSTOM && customTarget != null) {
            customTarget!!
        } else {
            DEFAULT_TARGETS.getValue(targetProfile)
        }

        // Live state
        var isLiveRunning by remember { mutableStateOf(false) }
        var isLiveRecording by remember { mutableStateOf(false) }
        var liveTelemetry by remember { mutableStateOf(LiveTelemetry(voiced = false, rmsDb = -80.0, clipping = false)) }
        var pitchHistory by remember { mutableStateOf<List<Double?>>(List(72) { null }) }
        var fullnessTrail by remember { mutableStateOf<List<Pair<Double, Double>>>(emptyList()) }

        // Guided 90s state
        var activeStepIdx by remember { mutableStateOf(0) }
        var isStepRecording by remember { mutableStateOf(false) }
        val recordedSteps = remember { mutableStateMapOf<String, Pair<FloatArray, Int>>() }

        // Reports & persisted history
        var isAnalyzing by remember { mutableStateOf(false) }
        val fullReports = remember { mutableStateMapOf<String, VoiceReport>() }
        val historyItems = remember {
            mutableStateListOf<SavedHistoryItem>().apply { addAll(HistoryRepository.loadHistory()) }
        }
        var selectedReportId by remember { mutableStateOf<String?>(null) }
        var compareAId by remember { mutableStateOf<String?>(historyItems.getOrNull(1)?.id) }
        var compareBId by remember { mutableStateOf<String?>(historyItems.getOrNull(0)?.id) }

        val currentReport = selectedReportId?.let { fullReports[it] } ?: fullReports.values.maxByOrNull { it.timestampMs }

        DisposableEffect(Unit) {
            onDispose {
                if (recorder.isRecording) recorder.stop()
                audioPlayer.release()
            }
        }

        fun toast(msg: String) {
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
            }
        }

        fun togglePlayWav(wavPath: String) {
            if (playingPath == wavPath) {
                if (isAudioPlaying) {
                    audioPlayer.pause()
                    isAudioPlaying = false
                } else {
                    audioPlayer.resume()
                    isAudioPlaying = true
                }
            } else {
                playingPath = wavPath
                playPosSec = 0.0
                playDurSec = 0.0
                isAudioPlaying = true
                audioPlayer.play(
                    wavPath = wavPath,
                    onProgress = { pos, dur ->
                        scope.launch(Dispatchers.Main) {
                            playPosSec = pos
                            playDurSec = dur
                        }
                    },
                    onComplete = {
                        scope.launch(Dispatchers.Main) {
                            isAudioPlaying = false
                            playPosSec = 0.0
                        }
                    },
                    onError = { err ->
                        scope.launch(Dispatchers.Main) {
                            isAudioPlaying = false
                            playingPath = null
                            toast(err)
                        }
                    },
                )
            }
        }

        fun seekWav(wavPath: String, sec: Double) {
            if (playingPath == wavPath) {
                audioPlayer.seekTo(sec)
                playPosSec = sec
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
            isAnalyzing = true
            scope.launch {
                try {
                    val report = withContext(Dispatchers.Default) {
                        val now = currentTimeMillis()
                        val id = "rep_$now"
                        val wavPath = if (saveWav && !asCustomReference) {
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
                        val refTarget = VoiceAnalyzer.buildCustomTarget(report, label.removePrefix("参考 · "))
                        customTarget = refTarget
                        HistoryRepository.saveCustomTarget(refTarget)
                        targetProfile = TargetProfile.CUSTOM
                        toast("已设为参考声")
                    } else {
                        fullReports[report.id] = report
                        historyItems.add(0, HistoryRepository.toHistoryItem(report))
                        HistoryRepository.saveHistory(historyItems)
                        selectedReportId = report.id
                        if (historyItems.size >= 2) {
                            compareBId = historyItems[0].id
                            if (compareAId == null || compareAId == compareBId) compareAId = historyItems[1].id
                        }
                        activeTab = AppTab.REPORT
                    }
                } catch (t: Throwable) {
                    toast(t.message ?: "分析失败")
                } finally {
                    isAnalyzing = false
                }
            }
        }

        fun reanalyzeSaved(id: String, label: String, wavPath: String) {
            if (isAnalyzing) return
            isAnalyzing = true
            scope.launch {
                try {
                    val report = withContext(Dispatchers.Default) {
                        val bytes = PlatformStorage.readFileBytes(wavPath)
                            ?: throw IllegalStateException("本地录音文件不存在")
                        val decoded = WavCodec.decode(bytes)
                        VoiceAnalyzer.analyzeFull(
                            samples = decoded.samples,
                            sampleRate = decoded.sampleRate,
                            targetProfile = targetProfile,
                            label = label,
                            id = id,
                            timestampMs = currentTimeMillis(),
                            customTarget = customTarget,
                            enableOnnx = true,
                            savedWavPath = wavPath,
                        )
                    }
                    fullReports[id] = report
                    val updatedItem = HistoryRepository.toHistoryItem(report)
                    val idx = historyItems.indexOfFirst { it.id == id }
                    if (idx >= 0) {
                        historyItems[idx] = updatedItem
                    } else {
                        historyItems.add(0, updatedItem)
                    }
                    HistoryRepository.saveHistory(historyItems)
                    selectedReportId = id
                    activeTab = AppTab.REPORT
                    toast(
                        if (report.advanced.perceptualBackend == "wav2vec2_age_gender_onnx") {
                            "已重新分析 (wav2vec2)"
                        } else {
                            "已重新分析"
                        }
                    )
                } catch (t: Throwable) {
                    toast(t.message ?: "重新分析失败")
                } finally {
                    isAnalyzing = false
                }
            }
        }

        fun importModel(slot: OnnxModelSlot) {
            if (importingModelSlot != null) return
            pickOnnxFile(
                slot,
                { stagedPath ->
                    importingModelSlot = slot
                    scope.launch {
                        val res = withContext(Dispatchers.Default) {
                            PlatformOnnxEngine.validateAndInstallStagedModel(slot, stagedPath)
                        }
                        onnxStatus = PlatformOnnxEngine.getStatus()
                        importingModelSlot = null
                        res.onSuccess { mb ->
                            toast("已导入 ${slot.labelZh} (${formatOneDecimal(mb)} MB)")
                        }.onFailure { err ->
                            toast(err.message ?: "模型校验失败")
                        }
                    }
                },
                { err ->
                    importingModelSlot = null
                    toast(err)
                },
            )
        }

        fun importWav(asCustomReference: Boolean) {
            pickWavFile(
                { fileName, bytes ->
                    try {
                        val decoded = WavCodec.decode(bytes)
                        val cleanName = fileName.removeSuffix(".wav").removeSuffix(".WAV")
                        runOfflineAnalysis(
                            samples = decoded.samples,
                            sr = decoded.sampleRate,
                            label = if (asCustomReference) "参考 · $cleanName" else cleanName,
                            saveWav = !asCustomReference,
                            asCustomReference = asCustomReference,
                        )
                    } catch (t: Throwable) {
                        toast(t.message ?: "无法解析 WAV")
                    }
                },
                { msg -> toast(msg) },
            )
        }

        fun startMic(recordBuffer: Boolean, onStarted: () -> Unit) {
            if (isAudioPlaying) {
                audioPlayer.stop()
                isAudioPlaying = false
                playingPath = null
            }
            requestMicPermission { granted ->
                if (!granted) {
                    toast("未授权麦克风")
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
                                fullnessTrail = (fullnessTrail + (tel.sizeScore to tel.weightScore)).takeLast(24)
                            }
                        }
                    },
                    onError = { msg ->
                        scope.launch(Dispatchers.Main) {
                            isLiveRunning = false
                            isLiveRecording = false
                            isStepRecording = false
                            toast(msg)
                        }
                    },
                )
                onStarted()
            }
        }

        Scaffold(
            containerColor = c.canvas,
            snackbarHost = {
                SnackbarHost(snackbarHostState) { data ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (c.isDark) Color(0xFF2B2D36) else Color(0xFF2F3036),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(
                            data.visuals.message,
                            color = Color(0xFFF2F0F7),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            },
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(c.canvas)
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        VoinalyzerMark(modifier = Modifier.size(22.dp))
                        Text(
                            activeTab.label,
                            style = MaterialTheme.typography.displaySmall,
                            color = c.ink,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box {
                            Surface(
                                shape = CircleShape,
                                color = c.plate,
                                modifier = Modifier.clip(CircleShape).clickable { showTargetMenu = true },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(targetProfile.shortZh, style = MaterialTheme.typography.labelMedium, color = c.inkBlue)
                                    Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(16.dp))
                                }
                            }
                            DropdownMenu(
                                expanded = showTargetMenu,
                                onDismissRequest = { showTargetMenu = false },
                                containerColor = c.plate,
                            ) {
                                TargetProfile.entries.forEach { prof ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                prof.shortZh,
                                                color = if (prof == targetProfile) c.inkBlue else c.ink,
                                                fontWeight = if (prof == targetProfile) FontWeight.SemiBold else FontWeight.Normal,
                                            )
                                        },
                                        onClick = {
                                            targetProfile = prof
                                            showTargetMenu = false
                                        },
                                    )
                                }
                            }
                        }

                        IconButton(onClick = {
                            onnxStatus = PlatformOnnxEngine.getStatus()
                            showModelsDialog = true
                        }) {
                            Icon(
                                Icons.Outlined.Memory,
                                contentDescription = "模型",
                                tint = if (onnxStatus.genderModelReady) c.inkBlue else c.inkSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        IconButton(onClick = { darkTheme = !darkTheme }) {
                            Icon(
                                if (darkTheme) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                                contentDescription = null,
                                tint = c.inkSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            },
            bottomBar = {
                // Featherline floating quiet navigation bar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(c.canvas)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = c.navGlass,
                        shadowElevation = if (c.isDark) 6.dp else 4.dp,
                        modifier = Modifier.fillMaxWidth().height(60.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize().padding(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppTab.entries.forEach { tab ->
                                val selected = activeTab == tab
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(if (selected) c.inkBlueSoft else Color.Transparent)
                                        .clickable { activeTab = tab },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Icon(
                                            tab.icon,
                                            contentDescription = tab.label,
                                            tint = if (selected) c.inkBlue else c.inkSecondary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Text(
                                            tab.label,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            color = if (selected) c.inkBlue else c.inkSecondary,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                when (activeTab) {
                    AppTab.LIVE -> LiveScreen(
                        target = target,
                        isRunning = isLiveRunning,
                        isRecording = isLiveRecording,
                        isAnalyzing = isAnalyzing,
                        telemetry = liveTelemetry,
                        pitchHistory = pitchHistory,
                        fullnessTrail = fullnessTrail,
                        onToggleLive = {
                            if (isLiveRunning) {
                                recorder.stop()
                                isLiveRunning = false
                                isLiveRecording = false
                            } else {
                                if (isStepRecording) { recorder.stop(); isStepRecording = false }
                                pitchHistory = List(72) { null }
                                fullnessTrail = emptyList()
                                startMic(recordBuffer = false) { isLiveRunning = true; isLiveRecording = false }
                            }
                        },
                        onToggleRecord = {
                            if (isLiveRecording) {
                                val (pcm, sr) = recorder.stop()
                                isLiveRunning = false
                                isLiveRecording = false
                                runOfflineAnalysis(pcm, sr, "自由录音", saveWav = true)
                            } else {
                                if (isLiveRunning || isStepRecording) {
                                    recorder.stop(); isLiveRunning = false; isStepRecording = false
                                }
                                pitchHistory = List(72) { null }
                                fullnessTrail = emptyList()
                                startMic(recordBuffer = true) { isLiveRunning = true; isLiveRecording = true }
                            }
                        },
                    )

                    AppTab.GUIDED -> GuidedScreen(
                        activeStepIdx = activeStepIdx,
                        isStepRecording = isStepRecording,
                        recordedSteps = recordedSteps,
                        isAnalyzing = isAnalyzing,
                        onSelectStep = { if (!isStepRecording) activeStepIdx = it },
                        onToggleStepRecord = {
                            val step = MANDARIN_90S_STEPS[activeStepIdx]
                            if (isStepRecording) {
                                val (pcm, sr) = recorder.stop()
                                isStepRecording = false
                                if (pcm.isNotEmpty()) recordedSteps[step.id] = pcm to sr
                            } else {
                                if (isLiveRunning) { recorder.stop(); isLiveRunning = false; isLiveRecording = false }
                                startMic(recordBuffer = true) { isStepRecording = true }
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
                                toast("请先录制或导入音频")
                            } else {
                                val baseSr = ordered.first().second
                                val merged = FloatArray(ordered.sumOf { it.first.size })
                                var off = 0
                                for ((buf, _) in ordered) { buf.copyInto(merged, off); off += buf.size }
                                runOfflineAnalysis(merged, baseSr, "90秒体检", saveWav = true)
                            }
                        },
                        onImportWav = { importWav(false) },
                        onImportReference = { importWav(true) },
                        onDemo = { kind, title ->
                            runOfflineAnalysis(VoiceAnalyzer.synthesizeTestVoice(kind, 44100), 44100, title, saveWav = true)
                        },
                    )

                    AppTab.REPORT -> ReportScreen(
                        report = currentReport,
                        isAnalyzing = isAnalyzing,
                        playingPath = playingPath,
                        isAudioPlaying = isAudioPlaying,
                        playPosSec = playPosSec,
                        playDurSec = playDurSec,
                        onTogglePlay = ::togglePlayWav,
                        onSeek = ::seekWav,
                        onReanalyze = { rep ->
                            val wp = rep.savedWavPath
                            if (!wp.isNullOrBlank()) {
                                reanalyzeSaved(rep.id, rep.label, wp)
                            } else {
                                toast("无关联录音文件")
                            }
                        },
                        onGoGuided = { activeTab = AppTab.GUIDED },
                    )

                    AppTab.HISTORY -> HistoryScreen(
                        items = historyItems,
                        fullReports = fullReports,
                        compareAId = compareAId,
                        compareBId = compareBId,
                        target = target,
                        isAnalyzing = isAnalyzing,
                        playingPath = playingPath,
                        isAudioPlaying = isAudioPlaying,
                        onTogglePlay = ::togglePlayWav,
                        onReanalyze = { item ->
                            val wp = item.savedWavPath
                            if (!wp.isNullOrBlank()) {
                                reanalyzeSaved(item.id, item.label, wp)
                            } else {
                                toast("该记录未保存本地录音")
                            }
                        },
                        onViewReport = { id ->
                            if (fullReports.containsKey(id)) {
                                selectedReportId = id
                                activeTab = AppTab.REPORT
                            } else {
                                val item = historyItems.firstOrNull { it.id == id }
                                val wp = item?.savedWavPath
                                if (item != null && !wp.isNullOrBlank()) {
                                    reanalyzeSaved(item.id, item.label, wp)
                                } else {
                                    toast("已用于对比")
                                }
                            }
                        },
                        onSelectA = { compareAId = it },
                        onSelectB = { compareBId = it },
                    )
                }

                if (showModelsDialog) {
                    ModelsSheetDialog(
                        status = onnxStatus,
                        importingSlot = importingModelSlot,
                        onImport = ::importModel,
                        onDelete = { slot ->
                            PlatformOnnxEngine.deleteModel(slot)
                            onnxStatus = PlatformOnnxEngine.getStatus()
                            toast("已移除 ${slot.labelZh}")
                        },
                        onDismiss = { showModelsDialog = false },
                    )
                }
            }
        }
    }
}

/** Brand 5-bar waveform mark matching the app icon. */
@Composable
private fun VoinalyzerMark(modifier: Modifier = Modifier) {
    val barColor = LedgerColors.inkSecondary
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val specs = listOf(
            Triple(0.16f, 0.11f, 0.28f),
            Triple(0.33f, 0.12f, 0.54f),
            Triple(0.50f, 0.13f, 0.86f),
            Triple(0.67f, 0.12f, 0.54f),
            Triple(0.84f, 0.11f, 0.28f),
        )
        for ((cxN, swN, lenN) in specs) {
            val x = w * cxN
            val sw = w * swN
            val half = (h * lenN * 0.5f - sw * 0.5f).coerceAtLeast(0.5f)
            drawLine(barColor, Offset(x, h * 0.5f - half), Offset(x, h * 0.5f + half), strokeWidth = sw, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun SectionHeader(title: String, trailing: String? = null) {
    val c = LedgerColors
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = c.ink)
        if (trailing != null) {
            Text(trailing, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
        }
    }
}

@Composable
private fun StatPill(text: String, highlighted: Boolean = false) {
    val c = LedgerColors
    Surface(
        shape = CircleShape,
        color = if (highlighted) c.inkBlueSoft else c.plateSubtle,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = if (highlighted) c.inkBlue else c.inkSecondary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun SegmentedRow(
    index: Int,
    count: Int,
    title: String,
    value: String,
    valueColor: Color = LedgerColors.inkBlue,
    detail: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val c = LedgerColors
    var expanded by remember { mutableStateOf(false) }
    val shape = segmentedRowShape(index, count)

    Surface(
        shape = shape,
        color = c.plate,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(enabled = onClick != null || detail != null) {
                if (onClick != null) onClick() else if (detail != null) expanded = !expanded
            },
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    value,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = valueColor,
                    maxLines = 1,
                )
            }
            AnimatedVisibility(visible = expanded && !detail.isNullOrBlank()) {
                Text(
                    detail.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun LiveScreen(
    target: TargetRanges,
    isRunning: Boolean,
    isRecording: Boolean,
    isAnalyzing: Boolean,
    telemetry: LiveTelemetry,
    pitchHistory: List<Double?>,
    fullnessTrail: List<Pair<Double, Double>>,
    onToggleLive: () -> Unit,
    onToggleRecord: () -> Unit,
) {
    val c = LedgerColors
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Hero Card (Featherline signature: 1 large 46sp metric + clean tonal pills)
        item {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = c.plate,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "音高 · ${target.f0MinHz.toInt()}–${target.f0MaxHz.toInt()} Hz",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                        )
                        Text(
                            if (telemetry.clipping) "过载" else "${formatOneDecimal(telemetry.rmsDb)} dB",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (telemetry.clipping) c.error else c.inkTertiary,
                        )
                    }

                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            telemetry.f0Hz?.let { formatOneDecimal(it) } ?: "—",
                            style = MaterialTheme.typography.displayLarge,
                            color = if (telemetry.inPitchTarget) c.inkBlue else c.ink,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Hz",
                            style = MaterialTheme.typography.bodyLarge,
                            color = c.inkTertiary,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatPill(
                            telemetry.vtlCm?.let { "VTL ${formatTwoDecimals(it)} cm" } ?: "VTL —",
                            highlighted = telemetry.sizeScore != null,
                        )
                        StatPill(
                            telemetry.weightScore?.let { "重量 ${it.roundToInt()}" } ?: "重量 —",
                        )
                        telemetry.quadrantZh?.let {
                            StatPill(it.substringBefore(" "))
                        }
                    }
                }
            }
        }

        // Primary + Tonal pill buttons
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onToggleLive,
                    enabled = !isAnalyzing,
                    shape = CircleShape,
                    modifier = Modifier.weight(1f).height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isRunning && !isRecording) c.plateSubtle else c.inkBlue,
                        contentColor = if (isRunning && !isRecording) c.ink else c.onInkBlue,
                    ),
                ) {
                    Text(if (isRunning && !isRecording) "停止" else "开始监测")
                }

                Button(
                    onClick = onToggleRecord,
                    enabled = !isAnalyzing,
                    shape = CircleShape,
                    modifier = Modifier.weight(1f).height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isRecording) c.rose else c.plateSubtle,
                        contentColor = if (isRecording) c.onInkBlue else c.ink,
                    ),
                ) {
                    Text(if (isAnalyzing) "分析中" else if (isRecording) "完成并分析" else "录制分析")
                }
            }
        }

        item {
            SectionHeader("音高趋势")
            Spacer(Modifier.height(8.dp))
            LivePitchCanvas(historyHz = pitchHistory, target = target)
        }

        item {
            SectionHeader("饱满度")
            Spacer(Modifier.height(8.dp))
            FullnessMatrixCanvas(
                sizeScore = telemetry.sizeScore,
                weightScore = telemetry.weightScore,
                target = target,
                trail = fullnessTrail,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun GuidedScreen(
    activeStepIdx: Int,
    isStepRecording: Boolean,
    recordedSteps: Map<String, Pair<FloatArray, Int>>,
    isAnalyzing: Boolean,
    onSelectStep: (Int) -> Unit,
    onToggleStepRecord: () -> Unit,
    onAnalyzeCombined: () -> Unit,
    onImportWav: () -> Unit,
    onImportReference: () -> Unit,
    onDemo: (String, String) -> Unit,
) {
    val c = LedgerColors
    val step = MANDARIN_90S_STEPS[activeStepIdx]
    val recorded = recordedSteps[step.id]

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Connected step selector (2dp gaps, Featherline ConnectedButtonGroup grammar)
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                MANDARIN_90S_STEPS.forEachIndexed { idx, s ->
                    val selected = idx == activeStepIdx
                    val done = recordedSteps.containsKey(s.id)
                    val shape = when {
                        selected -> CircleShape
                        idx == 0 -> RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp, topEnd = 4.dp, bottomEnd = 4.dp)
                        idx == MANDARIN_90S_STEPS.lastIndex -> RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = 20.dp, bottomEnd = 20.dp)
                        else -> RoundedCornerShape(4.dp)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(shape)
                            .background(if (selected) c.inkBlue else c.plate)
                            .clickable { onSelectStep(idx) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (done && !selected) "✓ ${s.order}" else "${s.order}",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) c.onInkBlue else if (done) c.inkBlue else c.inkSecondary,
                        )
                    }
                }
            }
        }

        // Clean prompt plate (only title + text to read)
        item {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = c.plate,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(step.title, style = MaterialTheme.typography.titleMedium, color = c.ink)
                        Text(
                            recorded?.let { "${formatOneDecimal(it.first.size.toDouble() / it.second)}s" } ?: "${step.durationSec}s",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (recorded != null) c.inkBlue else c.inkSecondary,
                        )
                    }
                    Text(
                        step.prompt,
                        style = MaterialTheme.typography.bodyLarge,
                        color = c.ink,
                        lineHeight = 24.sp,
                    )
                }
            }
        }

        // Actions
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onToggleStepRecord,
                    enabled = !isAnalyzing,
                    shape = CircleShape,
                    modifier = Modifier.weight(1f).height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isStepRecording) c.rose else c.inkBlue,
                        contentColor = c.onInkBlue,
                    ),
                ) {
                    Text(if (isStepRecording) "停止" else if (recorded != null) "重录" else "录制")
                }
                Button(
                    onClick = onAnalyzeCombined,
                    enabled = !isAnalyzing && (recordedSteps.isNotEmpty() || isStepRecording),
                    shape = CircleShape,
                    modifier = Modifier.weight(1f).height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = c.plateSubtle,
                        contentColor = c.ink,
                    ),
                ) {
                    Text(if (isAnalyzing) "分析中" else "生成报告 (${recordedSteps.size}/5)")
                }
            }
        }

        // Segmented list: WAV import & Reference
        item {
            SectionHeader("音频文件")
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SegmentedRow(0, 2, "导入 WAV 分析", "选择", onClick = onImportWav)
                SegmentedRow(1, 2, "导入参考声标尺", "设置", valueColor = c.rose, onClick = onImportReference)
            }
        }

        // Segmented list: Quick Demo samples
        item {
            SectionHeader("样本速测")
            Spacer(Modifier.height(8.dp))
            val demos = listOf(
                "fem_balanced" to "女声平衡",
                "masc_balanced" to "男声平衡",
                "overfull_buzzy" to "过满嗡嗡",
                "underfull_hollow" to "空洞偏虚",
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                demos.forEachIndexed { idx, (kind, title) ->
                    SegmentedRow(idx, demos.size, title, "运行", valueColor = c.inkSecondary) {
                        if (!isAnalyzing) onDemo(kind, title)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

private fun formatClock(sec: Double): String {
    val total = sec.coerceAtLeast(0.0).roundToInt()
    val m = total / 60
    val s = total % 60
    return "$m:${if (s < 10) "0$s" else "$s"}"
}

@Composable
private fun ModelsSheetDialog(
    status: app.voinalyzer.cmp.ml.OnnxStatus,
    importingSlot: OnnxModelSlot?,
    onImport: (OnnxModelSlot) -> Unit,
    onDelete: (OnnxModelSlot) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LedgerColors
    AlertDialog(
        onDismissRequest = { if (importingSlot == null) onDismiss() },
        containerColor = c.plate,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text("本地模型", style = MaterialTheme.typography.titleLarge, color = c.ink)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val entries = listOf(
                    Triple(
                        OnnxModelSlot.SILERO_VAD,
                        status.sileroVadReady,
                        status.sileroVadSizeMb?.let { "${formatOneDecimal(it)} MB" },
                    ),
                    Triple(
                        OnnxModelSlot.WAV2VEC2_GENDER,
                        status.genderModelReady,
                        status.genderModelSizeMb?.let { "${formatOneDecimal(it)} MB" },
                    ),
                )
                entries.forEachIndexed { idx, (slot, ready, sizeLabel) ->
                    val busy = importingSlot == slot
                    val shape = segmentedRowShape(idx, entries.size)
                    Surface(
                        shape = shape,
                        color = c.plateSubtle,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(slot.labelZh, style = MaterialTheme.typography.bodyLarge, color = c.ink)
                                Text(
                                    if (busy) "校验中" else if (ready) "已启用 · ${sizeLabel ?: ""}" else "未安装",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (ready) c.inkBlue else c.inkSecondary,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onImport(slot) },
                                    enabled = importingSlot == null,
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = c.inkBlue,
                                        contentColor = c.onInkBlue,
                                    ),
                                ) {
                                    Text(if (ready) "替换 .onnx" else "导入 .onnx", style = MaterialTheme.typography.labelMedium)
                                }
                                if (ready) {
                                    Button(
                                        onClick = { onDelete(slot) },
                                        enabled = importingSlot == null,
                                        shape = CircleShape,
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = c.errorSoft,
                                            contentColor = c.error,
                                        ),
                                    ) {
                                        Text("删除", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = importingSlot == null) {
                Text("完成", color = c.inkBlue)
            }
        },
    )
}

@Composable
private fun ReportScreen(
    report: VoiceReport?,
    isAnalyzing: Boolean,
    playingPath: String?,
    isAudioPlaying: Boolean,
    playPosSec: Double,
    playDurSec: Double,
    onTogglePlay: (String) -> Unit,
    onSeek: (String, Double) -> Unit,
    onReanalyze: (VoiceReport) -> Unit,
    onGoGuided: () -> Unit,
) {
    val c = LedgerColors
    if (report == null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("暂无报告", style = MaterialTheme.typography.titleLarge, color = c.ink)
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onGoGuided,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = c.inkBlue, contentColor = c.onInkBlue),
            ) {
                Text("开始体检")
            }
        }
        return
    }

    val coreScore = listOfNotNull(
        report.diagnostics.pillarScores["pitch"],
        report.diagnostics.pillarScores["resonance"],
        report.diagnostics.pillarScores["weight"],
    ).let { if (it.isNotEmpty()) it.average().roundToInt() else 0 }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Hero Summary Card
        item {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = c.plate,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${report.label} · ${report.target.profile.shortZh}", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${formatOneDecimal(report.quality.speechDurationSec)}s", style = MaterialTheme.typography.bodySmall, color = c.inkTertiary)
                            if (!report.savedWavPath.isNullOrBlank()) {
                                Surface(
                                    shape = CircleShape,
                                    color = c.plateSubtle,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .clickable(enabled = !isAnalyzing) { onReanalyze(report) },
                                ) {
                                    Text(
                                        if (isAnalyzing) "分析中" else "重新分析",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isAnalyzing) c.inkTertiary else c.inkBlue,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("$coreScore", style = MaterialTheme.typography.displayLarge, color = c.inkBlue)
                        Spacer(Modifier.width(6.dp))
                        Text("/ 100", style = MaterialTheme.typography.bodyLarge, color = c.inkTertiary, modifier = Modifier.padding(bottom = 8.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatPill(report.fullness.labelZh.substringBefore(" "), highlighted = report.fullness.quadrant.startsWith("balanced"))
                        report.advanced.overallFeminineTendency?.let {
                            val tag = if (report.advanced.perceptualBackend == "wav2vec2_age_gender_onnx") {
                                "听感 ${it.roundToInt()}% · wav2vec2"
                            } else {
                                "听感 ${it.roundToInt()}%"
                            }
                            StatPill(tag, highlighted = report.advanced.perceptualBackend == "wav2vec2_age_gender_onnx")
                        }
                    }

                    // Quiet Ledger Audio Playback Bar
                    val wavPath = report.savedWavPath
                    if (!wavPath.isNullOrBlank()) {
                        val isThisActive = playingPath == wavPath
                        val isThisPlaying = isThisActive && isAudioPlaying
                        val totalDur = if (isThisActive && playDurSec > 0.0) playDurSec else report.quality.durationSec
                        val curPos = if (isThisActive) playPosSec.coerceIn(0.0, totalDur.coerceAtLeast(0.1)) else 0.0
                        Surface(
                            shape = CircleShape,
                            color = c.plateSubtle,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 6.dp, end = 14.dp, top = 5.dp, bottom = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = c.inkBlue,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .clickable { onTogglePlay(wavPath) },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            if (isThisPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                            contentDescription = if (isThisPlaying) "暂停" else "播放",
                                            tint = c.onInkBlue,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                Slider(
                                    value = curPos.toFloat(),
                                    onValueChange = { newSec ->
                                        if (!isThisActive) onTogglePlay(wavPath)
                                        onSeek(wavPath, newSec.toDouble())
                                    },
                                    valueRange = 0f..totalDur.coerceAtLeast(0.1).toFloat(),
                                    modifier = Modifier.weight(1f).height(28.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = c.inkBlue,
                                        activeTrackColor = c.inkBlue,
                                        inactiveTrackColor = c.hairline,
                                    ),
                                )
                                Text(
                                    "${formatClock(curPos)} / ${formatClock(totalDur)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Core 4 Metrics — Segmented List (tap to expand interpretation)
        item {
            SectionHeader("核心指标", "点按展开解读")
            Spacer(Modifier.height(8.dp))
            val rows = listOf(
                Triple("音高 F0", report.pitch.f0MedianHz?.let { "${formatOneDecimal(it)} Hz" } ?: "—", report.diagnostics.metricNotes["pitch"]),
                Triple("声道 VTL", report.resonance.vtlCm?.let { "${formatTwoDecimals(it)} cm" } ?: "—", report.diagnostics.metricNotes["resonance"]),
                Triple("声音重量", report.weight.weightScore?.let { "${it.roundToInt()} / 100" } ?: "—", report.diagnostics.metricNotes["weight"]),
                Triple("饱满度", report.fullness.labelZh.substringBefore(" "), report.fullness.explanationZh),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                rows.forEachIndexed { idx, (k, v, note) ->
                    SegmentedRow(idx, rows.size, k, v, detail = note)
                }
            }
        }

        // Charts
        item {
            SectionHeader("六维分布")
            Spacer(Modifier.height(8.dp))
            RadarPillarCanvas(scores = report.diagnostics.pillarScores)
        }

        item {
            SectionHeader("饱满度象限")
            Spacer(Modifier.height(8.dp))
            FullnessMatrixCanvas(
                sizeScore = report.fullness.sizeScore,
                weightScore = report.fullness.weightScore,
                target = report.target,
            )
        }

        item {
            SectionHeader("时间趋势")
            Spacer(Modifier.height(8.dp))
            TimelineDriftCanvas(timeline = report.stability.timeline, target = report.target)
        }

        // Detailed Acoustics — Compact Segmented Ledger
        item {
            SectionHeader("细项数据")
            Spacer(Modifier.height(8.dp))
            val details = listOf(
                Triple("共振峰 F1–F4", "${report.resonance.f1Hz?.roundToInt() ?: "—"} / ${report.resonance.f2Hz?.roundToInt() ?: "—"} / ${report.resonance.f3Hz?.roundToInt() ?: "—"} / ${report.resonance.f4Hz?.roundToInt() ?: "—"}", null),
                Triple("H1*–H2* / HNR", "${report.weight.h1H2Db?.let { "${formatOneDecimal(it)} dB" } ?: "—"} · ${report.weight.hnrDb?.let { "${formatOneDecimal(it)} dB" } ?: "—"}", null),
                Triple("清擦音 COG", report.style.fricativeCogHz?.let { "${it.roundToInt()} Hz" } ?: "—", report.diagnostics.metricNotes["fricative"]),
                Triple("Jitter / Shimmer", "${report.stability.jitterPct?.let { "${formatTwoDecimals(it)}%" } ?: "—"} · ${report.stability.shimmerPct?.let { "${formatTwoDecimals(it)}%" } ?: "—"}", report.stability.healthNotes.firstOrNull()),
                Triple("IAIF OQ / NAQ", "${report.advanced.glottalOq?.let { formatTwoDecimals(it) } ?: "—"} · ${report.advanced.glottalNaq?.let { formatTwoDecimals(it) } ?: "—"}", null),
                Triple("梨状窝 / 尖锐度", "${report.advanced.piriformZeroHz?.let { "${it.roundToInt()} Hz" } ?: "—"} · ${report.advanced.sharpnessAcum?.let { formatTwoDecimals(it) } ?: "—"}", null),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                details.forEachIndexed { idx, (k, v, note) ->
                    SegmentedRow(idx, details.size, k, v, valueColor = c.inkSecondary, detail = note)
                }
            }
        }

        // Training Plan — Quiet Segmented Rows (tap to expand steps)
        if (report.diagnostics.trainingPlan.isNotEmpty()) {
            item {
                SectionHeader("训练建议", "点按展开步骤")
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    report.diagnostics.trainingPlan.forEachIndexed { idx, ex ->
                        val body = buildString {
                            append(ex.goalZh)
                            ex.steps.forEachIndexed { i, st -> append("\n${i + 1}. $st") }
                            append("\n${ex.dosage}")
                        }
                        SegmentedRow(
                            index = idx,
                            count = report.diagnostics.trainingPlan.size,
                            title = ex.title,
                            value = ex.priority,
                            valueColor = if (idx == 0) c.rose else c.inkBlue,
                            detail = body,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun HistoryScreen(
    items: List<SavedHistoryItem>,
    fullReports: Map<String, VoiceReport>,
    compareAId: String?,
    compareBId: String?,
    target: TargetRanges,
    isAnalyzing: Boolean,
    playingPath: String?,
    isAudioPlaying: Boolean,
    onTogglePlay: (String) -> Unit,
    onReanalyze: (SavedHistoryItem) -> Unit,
    onViewReport: (String) -> Unit,
    onSelectA: (String) -> Unit,
    onSelectB: (String) -> Unit,
) {
    val c = LedgerColors
    if (items.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("暂无记录", style = MaterialTheme.typography.titleLarge, color = c.inkSecondary)
        }
        return
    }

    val itemA = items.firstOrNull { it.id == compareAId }
    val itemB = items.firstOrNull { it.id == compareBId }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (itemA != null && itemB != null && itemA.id != itemB.id) {
            item {
                SectionHeader("对比", "${itemA.label} → ${itemB.label}")
                Spacer(Modifier.height(8.dp))
                RadarPillarCanvas(scores = itemB.pillarScores, compareScores = itemA.pillarScores)
                Spacer(Modifier.height(10.dp))
                FullnessMatrixCanvas(
                    sizeScore = itemB.sizeScore,
                    weightScore = itemB.weightScore,
                    target = target,
                    compareFrom = if (itemA.sizeScore != null && itemA.weightScore != null) itemA.sizeScore to itemA.weightScore else null,
                )
            }
        }

        item {
            SectionHeader("记录", "${items.size} 条")
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items.forEachIndexed { idx, rep ->
                    val isA = rep.id == compareAId
                    val isB = rep.id == compareBId
                    val shape = segmentedRowShape(idx, items.size)
                    Surface(
                        shape = shape,
                        color = c.plate,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .clickable { onViewReport(rep.id) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(rep.label, style = MaterialTheme.typography.bodyLarge, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${rep.f0MedianHz?.let { "${formatOneDecimal(it)} Hz" } ?: "—"} · ${rep.vtlCm?.let { "${formatTwoDecimals(it)} cm" } ?: "—"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary,
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val wavPath = rep.savedWavPath
                                if (!wavPath.isNullOrBlank()) {
                                    val playingThis = playingPath == wavPath && isAudioPlaying
                                    Surface(
                                        shape = CircleShape,
                                        color = if (playingThis) c.inkBlue else c.plateSubtle,
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .clickable { onTogglePlay(wavPath) },
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                if (playingThis) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                                contentDescription = null,
                                                tint = if (playingThis) c.onInkBlue else c.inkSecondary,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                    Surface(
                                        shape = CircleShape,
                                        color = c.plateSubtle,
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .clickable(enabled = !isAnalyzing) { onReanalyze(rep) },
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Outlined.Refresh,
                                                contentDescription = "重新分析",
                                                tint = if (isAnalyzing) c.inkTertiary else c.inkSecondary,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                                Surface(
                                    shape = CircleShape,
                                    color = if (isA) c.rose else c.plateSubtle,
                                    modifier = Modifier.clip(CircleShape).clickable { onSelectA(rep.id) },
                                ) {
                                    Text(
                                        "A",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isA) c.onInkBlue else c.inkSecondary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                                Surface(
                                    shape = CircleShape,
                                    color = if (isB) c.inkBlue else c.plateSubtle,
                                    modifier = Modifier.clip(CircleShape).clickable { onSelectB(rep.id) },
                                ) {
                                    Text(
                                        "B",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isB) c.onInkBlue else c.inkSecondary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
