package app.voinalyzer.cmp.model

enum class TargetProfile(val labelZh: String, val shortZh: String) {
    MTF("女性化目标区 (MTF)", "女性化"),
    ANDROGYNOUS("中性化目标区 (Androgynous)", "中性化"),
    FTM("男性化目标区 (FTM)", "男性化"),
    CUSTOM("自定义参考声 (Custom)", "参考声"),
}

data class TargetRanges(
    val profile: TargetProfile,
    val labelZh: String,
    val f0MinHz: Double,
    val f0MaxHz: Double,
    val vtlMinCm: Double,
    val vtlMaxCm: Double,
    val sizeMin: Double,
    val sizeMax: Double,
    val weightMin: Double,
    val weightMax: Double,
    val fricativeMinHz: Double,
    val fricativeMaxHz: Double,
)

val DEFAULT_TARGETS: Map<TargetProfile, TargetRanges> = mapOf(
    TargetProfile.MTF to TargetRanges(
        profile = TargetProfile.MTF,
        labelZh = "女性化目标区 (MTF)",
        f0MinHz = 175.0,
        f0MaxHz = 245.0,
        vtlMinCm = 13.5,
        vtlMaxCm = 15.3,
        sizeMin = 62.0,
        sizeMax = 92.0,
        weightMin = 18.0,
        weightMax = 48.0,
        fricativeMinHz = 5800.0,
        fricativeMaxHz = 9000.0,
    ),
    TargetProfile.ANDROGYNOUS to TargetRanges(
        profile = TargetProfile.ANDROGYNOUS,
        labelZh = "中性化目标区 (Androgynous)",
        f0MinHz = 145.0,
        f0MaxHz = 185.0,
        vtlMinCm = 15.0,
        vtlMaxCm = 16.5,
        sizeMin = 42.0,
        sizeMax = 65.0,
        weightMin = 38.0,
        weightMax = 62.0,
        fricativeMinHz = 4800.0,
        fricativeMaxHz = 6800.0,
    ),
    TargetProfile.FTM to TargetRanges(
        profile = TargetProfile.FTM,
        labelZh = "男性化目标区 (FTM)",
        f0MinHz = 90.0,
        f0MaxHz = 145.0,
        vtlMinCm = 16.2,
        vtlMaxCm = 18.5,
        sizeMin = 10.0,
        sizeMax = 42.0,
        weightMin = 55.0,
        weightMax = 85.0,
        fricativeMinHz = 3500.0,
        fricativeMaxHz = 5800.0,
    ),
    TargetProfile.CUSTOM to TargetRanges(
        profile = TargetProfile.CUSTOM,
        labelZh = "自定义参考声（请导入/录制参考样本）",
        f0MinHz = 165.0,
        f0MaxHz = 225.0,
        vtlMinCm = 14.0,
        vtlMaxCm = 15.8,
        sizeMin = 52.0,
        sizeMax = 82.0,
        weightMin = 24.0,
        weightMax = 52.0,
        fricativeMinHz = 5200.0,
        fricativeMaxHz = 8200.0,
    ),
)

data class QualityReport(
    val sampleRateHz: Int,
    val durationSec: Double,
    val speechDurationSec: Double,
    val effectiveBandwidthHz: Double,
    val snrDb: Double,
    val clippingRatio: Double,
    val status: String, // "good" | "warn" | "poor"
    val vadBackend: String, // "silero_vad_onnx" | "dsp_adaptive_vad"
    val warnings: List<String>,
)

data class PitchMetrics(
    val f0MedianHz: Double?,
    val f0P10Hz: Double?,
    val f0P90Hz: Double?,
    val rangeSemitones: Double?,
    val targetZoneRatio: Double?,
    val voicedRatio: Double,
)

data class ResonanceMetrics(
    val f1Hz: Double?,
    val f2Hz: Double?,
    val f3Hz: Double?,
    val f4Hz: Double?,
    val b1Hz: Double?,
    val b2Hz: Double?,
    val b3Hz: Double?,
    val b4Hz: Double?,
    val dispersionHz: Double?,
    val vtlCm: Double?,
    val sizeScore: Double?,
)

data class WeightMetrics(
    val alphaRatioDb: Double?,
    val spectralTiltDbPerOct: Double?,
    val h1H2Db: Double?,
    val cppsDb: Double?,
    val hnrDb: Double?,
    val weightScore: Double?,
    val breathinessScore: Double?,
)

data class FullnessBalance(
    val quadrant: String,
    val labelZh: String,
    val sizeScore: Double?,
    val weightScore: Double?,
    val balanceGap: Double?,
    val explanationZh: String,
)

data class StyleProsodyMetrics(
    val fricativeCogHz: Double?,
    val vsaHz2: Double?,
    val onsetAttackMs: Double?,
    val hardOnsetRatio: Double?,
    val macroIntonationSdSt: Double?,
    val vocalFryRatio: Double?,
    val nasalityA1P0Db: Double?,
)

data class TimelinePoint(
    val timeSec: Double,
    val f0Hz: Double?,
    val vtlCm: Double?,
    val weightScore: Double?,
    val feminineTendency: Double?,
)

data class PassaggioEvent(
    val timeSec: Double,
    val fromHz: Double,
    val toHz: Double,
    val jumpSemitones: Double,
)

data class StabilityHealthMetrics(
    val f0DriftStPerMin: Double?,
    val vtlDriftCmPerMin: Double?,
    val pitchBreakCount: Int,
    val jitterPct: Double?,
    val shimmerPct: Double?,
    val roughnessScore: Double?,
    val strainRisk: String, // low | moderate | high
    val breathinessRisk: String,
    val maxVoicedSec: Double,
    val healthNotes: List<String>,
    val timeline: List<TimelinePoint>,
    val passaggioEvents: List<PassaggioEvent>,
)

data class AdvancedMetrics(
    val glottalOq: Double?,
    val glottalNaq: Double?,
    val piriformZeroHz: Double?,
    val sharpnessAcum: Double?,
    val modulation4HzScore: Double?,
    val votProxyMs: Double?,
    val breathCount: Int,
    val breathCentroidHz: Double?,
    val avgBreathGroupSec: Double?,
    val uptalkRatio: Double?,
    val clauseDropSt: Double?,
    val f2F1Ratio: Double?,
    val f3F2Ratio: Double?,
    val overallFeminineTendency: Double?,
    val perceptualBackend: String, // "wav2vec2_age_gender_onnx" | "dsp_acoustic_composite"
    val outlierNotes: List<String>,
)

data class TrainingExercise(
    val priority: String,
    val title: String,
    val targetIssue: String,
    val goalZh: String,
    val steps: List<String>,
    val selfCheck: String,
    val dosage: String,
)

data class DiagnosticFeedback(
    val pillarScores: Map<String, Double>,
    val summaryZh: String,
    val strengths: List<String>,
    val priorities: List<String>,
    val metricNotes: Map<String, String>,
    val trainingPlan: List<TrainingExercise>,
)

data class VoiceReport(
    val id: String,
    val label: String,
    val timestampMs: Long,
    val target: TargetRanges,
    val quality: QualityReport,
    val pitch: PitchMetrics,
    val resonance: ResonanceMetrics,
    val weight: WeightMetrics,
    val fullness: FullnessBalance,
    val style: StyleProsodyMetrics,
    val stability: StabilityHealthMetrics,
    val advanced: AdvancedMetrics,
    val diagnostics: DiagnosticFeedback,
    val savedWavPath: String? = null,
)

/** Compact persisted record for local history survival across restarts. */
data class SavedHistoryItem(
    val id: String,
    val label: String,
    val timestampMs: Long,
    val profile: TargetProfile,
    val f0MedianHz: Double?,
    val vtlCm: Double?,
    val sizeScore: Double?,
    val weightScore: Double?,
    val fullnessLabelZh: String,
    val feminineTendency: Double?,
    val pillarScores: Map<String, Double>,
    val savedWavPath: String? = null,
)

data class LiveTelemetry(
    val voiced: Boolean,
    val rmsDb: Double,
    val clipping: Boolean,
    val f0Hz: Double? = null,
    val inPitchTarget: Boolean = false,
    val vtlCm: Double? = null,
    val sizeScore: Double? = null,
    val weightScore: Double? = null,
    val quadrantZh: String? = null,
)

data class ProtocolStep(
    val order: Int,
    val id: String,
    val title: String,
    val durationSec: Int,
    val instruction: String,
    val prompt: String,
)

val MANDARIN_90S_STEPS: List<ProtocolStep> = listOf(
    ProtocolStep(
        order = 1,
        id = "vowels",
        title = "稳态单元音（啊 / 衣 / 乌）",
        durationSec = 15,
        instruction = "用当前最舒适自然的训练音色，平稳发“啊（a）”、“衣（i）”、“乌（u）”各 3–5 秒，中间正常换气。",
        prompt = "啊————（3–5秒）  ·  衣————（3–5秒）  ·  乌————（3–5秒）",
    ),
    ProtocolStep(
        order = 2,
        id = "glide",
        title = "自然滑音（低 → 高 → 低）",
        durationSec = 10,
        instruction = "用“呜（u）”从舒适低音平稳滑向高音再滑回低音，重复 1–2 次，遇到换声点顺其自然勿硬撑。",
        prompt = "呜~~~~（低 → 高 → 低，平滑过渡）",
    ),
    ProtocolStep(
        order = 3,
        id = "reading",
        title = "标准中文短文朗读",
        durationSec = 25,
        instruction = "用平时与朋友聊天的自然语速朗读下面短文，不要刻意播音腔。",
        prompt = "清晨四点，细雨洒在青石板路上，空气里飘着淡淡的松木香。思思轻轻推开木门，试着听听巷子口有没有脚步声？其实街上静悄悄的，只有屋檐下的水滴啪嗒啪嗒地落进水洼。她深吸一口气，笑着对自己说：今天一定是个很舒服的好天气吧！",
    ),
    ProtocolStep(
        order = 4,
        id = "loudness",
        title = "音量阶梯抗压测试",
        durationSec = 10,
        instruction = "按“轻声 → 正常 → 稍大声”依次说下面这句，感受喉咙是否发紧。",
        prompt = "等一下，我马上就过来！（轻声 → 正常 → 偏大声）",
    ),
    ProtocolStep(
        order = 5,
        id = "spontaneous",
        title = "30 秒即兴口语",
        durationSec = 30,
        instruction = "像发语音一样自由聊 30 秒，用于评估真实耐力与时间轴漂移。",
        prompt = "话题参考：今天吃了什么？ / 最近最喜欢的一件小事是什么？",
    ),
)
