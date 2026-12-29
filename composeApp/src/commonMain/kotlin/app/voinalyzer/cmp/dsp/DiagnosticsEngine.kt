package app.voinalyzer.cmp.dsp

import app.voinalyzer.cmp.model.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

object DiagnosticsEngine {

    private fun rangeScore(v: Double?, lo: Double, hi: Double, falloff: Double): Double {
        if (v == null) return 0.0
        if (v in lo..hi) return 100.0
        val dist = if (v < lo) lo - v else v - hi
        return round(max(0.0, 100.0 - (dist / falloff) * 100.0) * 10.0) / 10.0
    }

    fun evaluate(
        target: TargetRanges,
        pitch: PitchMetrics,
        res: ResonanceMetrics,
        weight: WeightMetrics,
        fullness: FullnessBalance,
        style: StyleProsodyMetrics,
        stab: StabilityHealthMetrics,
        adv: AdvancedMetrics,
    ): DiagnosticFeedback {
        val sPitch = rangeScore(pitch.f0MedianHz, target.f0MinHz, target.f0MaxHz, 70.0)
        val sRes = rangeScore(res.sizeScore, target.sizeMin, target.sizeMax, 40.0)
        val sWeight = rangeScore(weight.weightScore, target.weightMin, target.weightMax, 45.0)
        val sStyle = if (style.fricativeCogHz != null) {
            rangeScore(style.fricativeCogHz, target.fricativeMinHz, target.fricativeMaxHz, 2800.0)
        } else 75.0
        val sStab = max(
            0.0,
            100.0 - min(35.0, stab.pitchBreakCount * 10.0) -
                min(30.0, max(0.0, abs(stab.f0DriftStPerMin ?: 0.0) - 1.5) * 6.0)
        )
        val sHealth = max(
            0.0,
            100.0 - (when (stab.strainRisk) { "high" -> 45.0; "moderate" -> 20.0; else -> 0.0 }) -
                (when (stab.breathinessRisk) { "high" -> 35.0; "moderate" -> 15.0; else -> 0.0 })
        )

        val pillars = mapOf(
            "pitch" to sPitch,
            "resonance" to sRes,
            "weight" to sWeight,
            "style" to sStyle,
            "stability" to round(sStab * 10.0) / 10.0,
            "health" to sHealth,
        )

        val strengths = mutableListOf<String>()
        val priorities = mutableListOf<String>()
        val plan = mutableListOf<TrainingExercise>()

        if (pitch.f0MedianHz != null) {
            if (pitch.f0MedianHz in target.f0MinHz..target.f0MaxHz) {
                strengths.add("习惯音高（${pitch.f0MedianHz} Hz）已稳定落入「${target.labelZh}」。")
            } else {
                val dir = if (pitch.f0MedianHz < target.f0MinHz) "偏低" else "偏高"
                priorities.add("习惯音高$dir（${pitch.f0MedianHz} Hz，参考 ${target.f0MinHz.toInt()}–${target.f0MaxHz.toInt()} Hz）。")
            }
        }

        if (res.vtlCm != null && res.sizeScore != null) {
            if (res.vtlCm in target.vtlMinCm..target.vtlMaxCm || res.sizeScore in (target.sizeMin - 1.5)..(target.sizeMax + 1.5)) {
                strengths.add("声道共鸣尺寸（VTL ${res.vtlCm} cm，明亮度 ${res.sizeScore}/100）已贴合目标区间。")
            } else {
                val dir = if (res.sizeScore < target.sizeMin) "偏宽大/偏暗" else "偏小/偏亮"
                priorities.add("共鸣空间$dir（VTL ${res.vtlCm} cm，明亮度 ${res.sizeScore}/100）。")
            }
        }

        if (fullness.quadrant.startsWith("balanced")) {
            strengths.add("尺寸与声音重量匹配良好：${fullness.labelZh}。")
        } else if (fullness.quadrant != "unknown") {
            priorities.add("饱满度失衡：${fullness.labelZh}（偏差 ${fullness.balanceGap ?: 0.0}）。")
        }

        if (stab.strainRisk == "low" && stab.breathinessRisk == "low") {
            strengths.add("嗓音健康基底良好：未见明显喉部挤压或过度漏气风险。")
        } else if (stab.strainRisk != "low") {
            priorities.add(0, "嗓音安全提示：检测到喉部紧绷/挤压代偿风险（${stab.strainRisk.uppercase()}）。")
        }

        // Build tailored step-by-step training exercises
        if (stab.strainRisk != "low" || fullness.quadrant == "overfull_buzzy") {
            plan.add(
                TrainingExercise(
                    priority = "安全热身",
                    title = "SOVT 半闭声道放松热身（吸管 / 轻闭唇哼鸣）",
                    targetIssue = "卸除喉部代偿紧绷，平衡过满发声压力",
                    goalZh = "先用稳定背压放松声带与颈前肌群，再进入精准音色雕琢。",
                    steps = listOf(
                        "准备细吸管（或轻抿双唇发“呜/m”），肩颈与下颌完全放松。",
                        "用极省力音量匀速发“呜——”持续 4–5 秒，再做 5 次柔和上下叹气滑音。",
                        "拿开吸管立刻轻声说“嗯——你好”，体会喉咙不卡不推的轻松感。",
                    ),
                    selfCheck = "嘴唇/鼻梁微麻、喉咙无紧绷感；若脖子发硬立刻把音量再降 30%。",
                    dosage = "每次练声前 2–3 分钟。",
                )
            )
        }

        if (weight.weightScore != null && (weight.weightScore > target.weightMax + 2.0 || fullness.quadrant == "overfull_buzzy")) {
            plan.add(
                TrainingExercise(
                    priority = "P1 核心优先",
                    title = "声带减重训练：极轻音量梯度（区分轻薄与漏气）",
                    targetIssue = "声音重量 ${weight.weightScore}/100（目标 ${target.weightMin.toInt()}–${target.weightMax.toInt()}）",
                    goalZh = "在保持声音清晰不漏气的前提下减小声带接触厚度，消除过满嗡嗡感。",
                    steps = listOf(
                        "用 20% 极轻音量发稳态哼鸣“m——”，找到刚好清晰成音且无明显呼呼漏气的临界点。",
                        "由“m——衣——啊”平滑过渡到元音，转换瞬间严禁加胸腔推力。",
                        "音量从 20% 慢爬到 50% 日常聊天音量，手贴锁骨下方确认胸口震动不突然变强。",
                    ),
                    selfCheck = "H1-H2 升至约 4–8 dB 且 HNR 仍保持 > 12 dB。",
                    dosage = "每天 2 组 × 4 分钟。",
                )
            )
        }

        if (res.sizeScore != null && res.sizeScore < target.sizeMin - 2.0) {
            plan.add(
                TrainingExercise(
                    priority = "P1 核心优先",
                    title = "共鸣明亮度提升：气喘变调法 + 前元音共鸣链",
                    targetIssue = "估算声道 VTL ${res.vtlCm} cm，共鸣空间仍偏宽暗",
                    goalZh = "不靠硬绷颈部，自然缩小咽口腔空间，把共振峰整体上移。",
                    steps = listOf(
                        "张嘴无声哈气，从“大狗喘气”（低沉空洞）平滑过渡到“小狗喘气”（尖细清亮）。",
                        "锁住小空间轻带声音发“h-衣（i）”，再慢速滑入“衣 → 诶 → 啊”，把前部明亮感带进开口音。",
                        "轻声朗读高频词串：“清晨细雨 / 青石板路 / 轻轻听听”。",
                    ),
                    selfCheck = "手指轻触下颌底保持柔软不硬绷，VTL 逐步向 14.0–15.0 cm 靠拢。",
                    dosage = "每天 2 组 × 3 分钟。",
                )
            )
        }

        if (stab.f0DriftStPerMin != null && abs(stab.f0DriftStPerMin) >= 2.2) {
            plan.add(
                TrainingExercise(
                    priority = "P2 关键巩固",
                    title = "长段耐力防回落：“换气即重置”三段法",
                    targetIssue = "连续说话出现音高漂移（${stab.f0DriftStPerMin} 半音/分）",
                    goalZh = "打破后半段喉位下沉与音高下滑惯性，固化日常对话耐力。",
                    steps = listOf(
                        "每读完 1 个逗号/句号停顿 1 秒，轻抬笑肌吸气重置轻薄状态再开下一句。",
                        "进阶到每 2 句重置一次，最后挑战 30 秒脱稿即兴口语。",
                    ),
                    selfCheck = "30 秒自由口语中音高漂移收窄至 ±1.5 半音/分以内。",
                    dosage = "每天 1 次 × 5 分钟。",
                )
            )
        }

        if (plan.isEmpty()) {
            plan.add(
                TrainingExercise(
                    priority = "P2 关键巩固",
                    title = "日常多场景巩固：音量阶梯与 60 秒即兴对话",
                    targetIssue = "核心声学三元组已高度贴合目标区间",
                    goalZh = "将稳定音色泛化到日常聊天、电话语音与较大声场景。",
                    steps = listOf(
                        "按轻声 → 正常 → 稍大声重复短句，确保加大音量时不挤压不变沉。",
                        "进行 60 秒脱稿口语并每周复测一次，用历史 A/B 对比追踪曲线。",
                    ),
                    selfCheck = "全程自然省力、无喉部疲劳与时间轴回落。",
                    dosage = "每周巩固 2–3 次。",
                )
            )
        }

        val coreAvg = listOf(sPitch, sRes, sWeight).average()
        val summary = when {
            stab.strainRisk == "high" -> "【安全优先】检测到较明显的声带紧绷风险，请先按热身处方放松声带再继续练习（核心匹配参考 ${coreAvg.toInt()}/100）。"
            coreAvg >= 82.0 && fullness.quadrant.startsWith("balanced") -> "整体声学画像与「${target.labelZh}」高度匹配（核心参考 ${coreAvg.toInt()}/100），尺寸与重量自然平衡。"
            coreAvg >= 60.0 -> "核心方向已逐步接近「${target.labelZh}」（核心参考 ${coreAvg.toInt()}/100），当前状态为「${fullness.labelZh}」，优先攻克 P1 训练项即可明显提升自然度。"
            else -> "当前声音距「${target.labelZh}」仍有调节空间（核心参考 ${coreAvg.toInt()}/100），建议从共鸣尺寸与声带重量平衡入手循序建立新基线。"
        }

        val notes = mapOf(
            "pitch" to "中位数 ${pitch.f0MedianHz ?: "—"} Hz（P10–P90: ${pitch.f0P10Hz ?: "—"}–${pitch.f0P90Hz ?: "—"} Hz），目标区占比 ${pitch.targetZoneRatio?.let { "${round(it * 1000) / 10}%" } ?: "—"}。",
            "resonance" to "估算声道 VTL ${res.vtlCm ?: "—"} cm，明亮度 ${res.sizeScore ?: "—"}/100（F1=${res.f1Hz ?: "—"} / F2=${res.f2Hz ?: "—"} / F3=${res.f3Hz ?: "—"} / F4=${res.f4Hz ?: "—"} Hz）。",
            "weight" to "重量 ${weight.weightScore ?: "—"}/100 · 气声 ${weight.breathinessScore ?: "—"}/100（H1-H2=${weight.h1H2Db ?: "—"} dB, Alpha=${weight.alphaRatioDb ?: "—"} dB, CPPS=${weight.cppsDb ?: "—"} dB, HNR=${weight.hnrDb ?: "—"} dB）。",
            "advanced" to "声门逆滤波 OQ=${adv.glottalOq ?: "—"} / NAQ=${adv.glottalNaq ?: "—"} · Bark 尖锐度=${adv.sharpnessAcum ?: "—"} acum · 综合听觉倾向=${adv.overallFeminineTendency ?: "—"}/100。",
        )

        if (strengths.isEmpty()) strengths.add("已完成全维度声学建档，后续可纵向对比每次训练变化。")

        return DiagnosticFeedback(
            pillarScores = pillars,
            summaryZh = summary,
            strengths = strengths,
            priorities = priorities,
            metricNotes = notes,
            trainingPlan = plan,
        )
    }
}
