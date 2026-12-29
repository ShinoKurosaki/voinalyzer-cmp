package app.voinalyzer.cmp.io

import app.voinalyzer.cmp.model.*

/**
 * Zero-dependency local persistence repository for saved assessment history
 * and custom reference-voice target profiles.
 */
object HistoryRepository {
    private const val HISTORY_FILE = "history_v1.tsv"
    private const val CUSTOM_TARGET_FILE = "custom_target_v1.tsv"

    private fun clean(s: String): String = s.replace("\t", " ").replace("\n", " ").replace("\r", "")
    private fun dStr(v: Double?): String = v?.toString() ?: ""
    private fun parseD(s: String): Double? = s.toDoubleOrNull()

    fun toHistoryItem(r: VoiceReport): SavedHistoryItem = SavedHistoryItem(
        id = r.id,
        label = r.label,
        timestampMs = r.timestampMs,
        profile = r.target.profile,
        f0MedianHz = r.pitch.f0MedianHz,
        vtlCm = r.resonance.vtlCm,
        sizeScore = r.fullness.sizeScore,
        weightScore = r.fullness.weightScore,
        fullnessLabelZh = r.fullness.labelZh,
        feminineTendency = r.advanced.overallFeminineTendency,
        pillarScores = r.diagnostics.pillarScores,
        savedWavPath = r.savedWavPath,
    )

    fun loadHistory(): List<SavedHistoryItem> {
        val raw = PlatformStorage.readText(HISTORY_FILE) ?: return emptyList()
        return raw.lineSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                val parts = line.split("\t")
                if (parts.size < 16) return@mapNotNull null
                val prof = runCatching { TargetProfile.valueOf(parts[3]) }.getOrDefault(TargetProfile.MTF)
                val pillars = mapOf(
                    "pitch" to (parseD(parts[10]) ?: 50.0),
                    "resonance" to (parseD(parts[11]) ?: 50.0),
                    "weight" to (parseD(parts[12]) ?: 50.0),
                    "style" to (parseD(parts[13]) ?: 50.0),
                    "stability" to (parseD(parts[14]) ?: 50.0),
                    "health" to (parseD(parts[15]) ?: 50.0),
                )
                SavedHistoryItem(
                    id = parts[0],
                    label = parts[1],
                    timestampMs = parts[2].toLongOrNull() ?: 0L,
                    profile = prof,
                    f0MedianHz = parseD(parts[4]),
                    vtlCm = parseD(parts[5]),
                    sizeScore = parseD(parts[6]),
                    weightScore = parseD(parts[7]),
                    fullnessLabelZh = parts[8],
                    feminineTendency = parseD(parts[9]),
                    pillarScores = pillars,
                    savedWavPath = parts.getOrNull(16)?.takeIf { it.isNotBlank() },
                )
            }
            .toList()
    }

    fun saveHistory(items: List<SavedHistoryItem>) {
        val text = items.take(80).joinToString("\n") { item ->
            listOf(
                clean(item.id),
                clean(item.label),
                item.timestampMs.toString(),
                item.profile.name,
                dStr(item.f0MedianHz),
                dStr(item.vtlCm),
                dStr(item.sizeScore),
                dStr(item.weightScore),
                clean(item.fullnessLabelZh),
                dStr(item.feminineTendency),
                dStr(item.pillarScores["pitch"]),
                dStr(item.pillarScores["resonance"]),
                dStr(item.pillarScores["weight"]),
                dStr(item.pillarScores["style"]),
                dStr(item.pillarScores["stability"]),
                dStr(item.pillarScores["health"]),
                clean(item.savedWavPath ?: ""),
            ).joinToString("\t")
        }
        PlatformStorage.writeText(HISTORY_FILE, text)
    }

    fun loadCustomTarget(): TargetRanges? {
        val raw = PlatformStorage.readText(CUSTOM_TARGET_FILE)?.trim() ?: return null
        val p = raw.split("\t")
        if (p.size < 11) return null
        return runCatching {
            TargetRanges(
                profile = TargetProfile.CUSTOM,
                labelZh = p[0],
                f0MinHz = p[1].toDouble(),
                f0MaxHz = p[2].toDouble(),
                vtlMinCm = p[3].toDouble(),
                vtlMaxCm = p[4].toDouble(),
                sizeMin = p[5].toDouble(),
                sizeMax = p[6].toDouble(),
                weightMin = p[7].toDouble(),
                weightMax = p[8].toDouble(),
                fricativeMinHz = p[9].toDouble(),
                fricativeMaxHz = p[10].toDouble(),
            )
        }.getOrNull()
    }

    fun saveCustomTarget(t: TargetRanges) {
        val line = listOf(
            clean(t.labelZh),
            t.f0MinHz.toString(),
            t.f0MaxHz.toString(),
            t.vtlMinCm.toString(),
            t.vtlMaxCm.toString(),
            t.sizeMin.toString(),
            t.sizeMax.toString(),
            t.weightMin.toString(),
            t.weightMax.toString(),
            t.fricativeMinHz.toString(),
            t.fricativeMaxHz.toString(),
        ).joinToString("\t")
        PlatformStorage.writeText(CUSTOM_TARGET_FILE, line)
    }
}
