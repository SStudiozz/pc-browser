package com.duckduckgo.app.browser.performance

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Provenance of a metric. Unsupported metrics are excluded rather than treated as zero. */
enum class MetricSource {
    DIRECTLY_MEASURED,
    BROWSER_REPORTED,
    NATIVE_ANDROID_REPORTED,
    ESTIMATED,
    UNSUPPORTED,
}

data class MetricEvidence<T>(
    val value: T?,
    val source: MetricSource,
    val confidence: Double,
    val note: String? = null,
) {
    val available: Boolean
        get() = value != null && source != MetricSource.UNSUPPORTED

    init {
        require(confidence in 0.0..1.0) { "confidence must be between 0 and 1" }
        if (source == MetricSource.UNSUPPORTED) {
            require(value == null) { "unsupported metrics must not contain a value" }
        }
    }
}

data class PerformanceRecording(
    val recordingId: String,
    val startedAtEpochMs: Long,
    val durationMs: Long,
    val deviceFingerprint: String,
    val browserSettingsFingerprint: String,
    val gameSettingsFingerprint: String,
    val scenarioId: String?,
    val targetFps: Double,
    val fpsAverage: MetricEvidence<Double>,
    val frameTimeAverageMs: MetricEvidence<Double>,
    val frameTimeP95Ms: MetricEvidence<Double>,
    val frameTimeVarianceMs2: MetricEvidence<Double>,
    val droppedFrames: MetricEvidence<Long>,
    val totalFrames: MetricEvidence<Long>,
    val cpuUsagePercent: MetricEvidence<Double>,
    val cpuExecutionDelayMs: MetricEvidence<Double>,
    val memoryAverageBytes: MetricEvidence<Long>,
    val memoryPeakBytes: MetricEvidence<Long>,
    val memoryGrowthBytes: MetricEvidence<Long>,
    val gpuFrameTimeMs: MetricEvidence<Double>,
    val gpuUtilizationPercent: MetricEvidence<Double>,
    val drawCallsAverage: MetricEvidence<Double>,
    val networkRelevant: Boolean,
    val networkLatencyMs: MetricEvidence<Double>,
    val networkRequestFailureRate: MetricEvidence<Double>,
) {
    init {
        require(durationMs > 0) { "recording duration must be positive" }
        require(targetFps > 0) { "target FPS must be positive" }
    }
}

data class MetricScore(
    val id: String,
    val label: String,
    val score: Int?,
    val weight: Double,
    val source: MetricSource,
    val confidence: Double,
    val value: Double?,
    val unit: String,
    val note: String? = null,
) {
    val available: Boolean
        get() = score != null && source != MetricSource.UNSUPPORTED
}

enum class PerformanceGrade {
    EXCELLENT,
    GOOD,
    FAIR,
    POOR,
}

data class OverallPerformanceResult(
    val recordingId: String,
    val overallScore: Int?,
    val grade: PerformanceGrade?,
    val metricScores: List<MetricScore>,
    val confidencePercent: Int,
    val availableMetricCount: Int,
    val unsupportedMetricCount: Int,
    val limitations: List<String>,
) {
    val isComparable: Boolean
        get() = overallScore != null && availableMetricCount > 0

    fun toJson(): String = JSONObject().apply {
        put("recordingId", recordingId)
        putNullable("overallScore", overallScore)
        putNullable("grade", grade?.name)
        put("confidencePercent", confidencePercent)
        put("availableMetricCount", availableMetricCount)
        put("unsupportedMetricCount", unsupportedMetricCount)
        put("metrics", JSONArray().also { array -> metricScores.forEach { array.put(it.toJson()) } })
        put("limitations", JSONArray().also { array -> limitations.forEach(array::put) })
    }.toString()
}

data class MetricComparison(
    val metricId: String,
    val label: String,
    val beforeScore: Int?,
    val afterScore: Int?,
    val percentChange: Double?,
    val direction: String,
    val improved: Boolean?,
    val note: String? = null,
)

data class BenchmarkComparison(
    val beforeRecordingId: String,
    val afterRecordingId: String,
    val beforeOverallScore: Int?,
    val afterOverallScore: Int?,
    val overallPercentChange: Double?,
    val overallDirection: String,
    val comparable: Boolean,
    val sameDevice: Boolean,
    val sameBrowserSettings: Boolean,
    val sameGameSettings: Boolean,
    val sameScenario: Boolean,
    val metricComparisons: List<MetricComparison>,
    val limitations: List<String>,
) {
    fun toJson(): String = JSONObject().apply {
        put("beforeRecordingId", beforeRecordingId)
        put("afterRecordingId", afterRecordingId)
        putNullable("beforeOverallScore", beforeOverallScore)
        putNullable("afterOverallScore", afterOverallScore)
        putNullable("overallPercentChange", overallPercentChange)
        put("overallDirection", overallDirection)
        put("comparable", comparable)
        put("fairness", JSONObject().apply {
            put("sameDevice", sameDevice)
            put("sameBrowserSettings", sameBrowserSettings)
            put("sameGameSettings", sameGameSettings)
            put("sameScenario", sameScenario)
        })
        put("metrics", JSONArray().also { array -> metricComparisons.forEach { array.put(it.toJson()) } })
        put("limitations", JSONArray().also { array -> limitations.forEach(array::put) })
    }.toString()

    private fun MetricComparison.toJson(): JSONObject = JSONObject().apply {
        put("id", metricId)
        put("label", label)
        putNullable("beforeScore", beforeScore)
        putNullable("afterScore", afterScore)
        putNullable("percentChange", percentChange)
        put("direction", direction)
        putNullable("improved", improved)
        putNullable("note", note)
    }
}

/**
 * Fair, provenance-aware scoring for one performance recording.
 *
 * This class never turns an unavailable metric into a failing score. The overall result is a
 * weighted average of available metrics, and the confidence value reports coverage and evidence
 * quality separately from the score itself.
 */
object OverallPerformanceScorer {
    private const val MIN_DURATION_MS = 1_000L
    private const val FRAME_TIME_BUDGET_MULTIPLIER = 1.5
    private const val SCORE_MIN = 0.0
    private const val SCORE_MAX = 100.0

    fun score(recording: PerformanceRecording): OverallPerformanceResult {
        val metrics = buildMetricScores(recording)
        val available = metrics.filter { it.available }
        val weightedTotal = available.sumOf { (it.score ?: 0) * it.weight }
        val totalWeight = available.sumOf { it.weight }
        val score = if (totalWeight > 0.0) weightedTotal / totalWeight else null
        val confidence = if (available.isEmpty()) 0 else {
            val coverage = available.sumOf { it.weight } / metrics.sumOf { it.weight }
            val evidence = available.sumOf { it.confidence * it.weight } / totalWeight
            ((coverage * 0.55 + evidence * 0.45) * 100).roundToIntClamped()
        }
        val limitations = buildList {
            if (recording.durationMs < MIN_DURATION_MS) add("Recording is shorter than one second; the result is unreliable.")
            if (recording.scenarioId == null) add("No gameplay scenario identifier was provided.")
            if (!recording.gpuUtilizationPercent.available) add("Physical GPU utilization was not available from the device/browser.")
            if (!recording.networkRelevant) add("Network metrics were excluded because network performance was not relevant.")
            metrics.filter { it.source == MetricSource.UNSUPPORTED }.forEach {
                add("${it.label} is unsupported and was excluded from the overall score.")
            }
        }
        return OverallPerformanceResult(
            recordingId = recording.recordingId,
            overallScore = score?.roundToIntClamped(),
            grade = score?.let(::gradeFor),
            metricScores = metrics,
            confidencePercent = confidence,
            availableMetricCount = available.size,
            unsupportedMetricCount = metrics.count { !it.available },
            limitations = limitations.distinct(),
        )
    }

    fun compare(before: PerformanceRecording, after: PerformanceRecording): BenchmarkComparison {
        val beforeResult = score(before)
        val afterResult = score(after)
        val sameDevice = before.deviceFingerprint == after.deviceFingerprint
        val sameBrowser = before.browserSettingsFingerprint == after.browserSettingsFingerprint
        val sameGame = before.gameSettingsFingerprint == after.gameSettingsFingerprint
        val sameScenario = before.scenarioId != null && before.scenarioId == after.scenarioId
        val fairnessLimitations = buildList {
            if (!sameDevice) add("Recordings use different devices.")
            if (!sameBrowser) add("Browser settings differ.")
            if (!sameGame) add("Game quality/settings differ.")
            if (!sameScenario) add("The gameplay scenario is missing or differs.")
            if (before.targetFps != after.targetFps) add("Target FPS differs; FPS scores were normalized to each recording's target.")
        }
        val comparisons = beforeResult.metricScores.map { beforeMetric ->
            val afterMetric = afterResult.metricScores.firstOrNull { it.id == beforeMetric.id }
            compareMetric(beforeMetric, afterMetric)
        }
        val overallChange = percentChange(beforeResult.overallScore, afterResult.overallScore)
        val comparable = beforeResult.isComparable && afterResult.isComparable
        return BenchmarkComparison(
            beforeRecordingId = before.recordingId,
            afterRecordingId = after.recordingId,
            beforeOverallScore = beforeResult.overallScore,
            afterOverallScore = afterResult.overallScore,
            overallPercentChange = overallChange,
            overallDirection = direction(overallChange),
            comparable = comparable,
            sameDevice = sameDevice,
            sameBrowserSettings = sameBrowser,
            sameGameSettings = sameGame,
            sameScenario = sameScenario,
            metricComparisons = comparisons,
            limitations = (fairnessLimitations + beforeResult.limitations + afterResult.limitations).distinct(),
        )
    }

    private fun buildMetricScores(r: PerformanceRecording): List<MetricScore> {
        val frameBudget = 1_000.0 / r.targetFps
        val droppedRate = if (r.droppedFrames.available && r.totalFrames.available && (r.totalFrames.value ?: 0) > 0) {
            (r.droppedFrames.value!!.toDouble() / r.totalFrames.value!!.toDouble()).coerceIn(0.0, 1.0)
        } else null
        return listOf(
            metric("fps", "Average FPS", r.fpsAverage, weight = 0.22, unit = "fps") {
                ratioScore(it, r.targetFps)
            },
            metric("frameTime", "Frame-time consistency", r.frameTimeP95Ms, weight = 0.16, unit = "ms") {
                inverseBudgetScore(it, frameBudget * FRAME_TIME_BUDGET_MULTIPLIER)
            },
            metric("spikes", "Spikes and dropped frames", droppedRate?.let { MetricEvidence(it, MetricSource.DIRECTLY_MEASURED, r.droppedFrames.confidence) }
                ?: unsupported("dropped-frame rate requires dropped and total frame counts"), weight = 0.14, unit = "rate") {
                (100.0 - it * 200.0).coerceIn(SCORE_MIN, SCORE_MAX)
            },
            metric("cpu", "CPU workload and execution delay", r.cpuUsagePercent, weight = 0.12, unit = "%") {
                (100.0 - it).coerceIn(SCORE_MIN, SCORE_MAX)
            },
            metric(
                "memory",
                "Memory consumption and growth",
                MetricEvidence(r.memoryGrowthBytes.value?.toDouble(), r.memoryGrowthBytes.source, r.memoryGrowthBytes.confidence, r.memoryGrowthBytes.note),
                weight = 0.10,
                unit = "bytes",
            ) {
                val average = r.memoryAverageBytes.value?.toDouble()
                if (average == null || average <= 0) null else (100.0 - (it / average * 100.0)).coerceIn(SCORE_MIN, SCORE_MAX)
            },
            metric("gpu", "GPU rendering performance", r.gpuFrameTimeMs, weight = 0.10, unit = "ms") {
                inverseBudgetScore(it, frameBudget * FRAME_TIME_BUDGET_MULTIPLIER)
            },
            metric("drawCalls", "Draw-call overhead", r.drawCallsAverage, weight = 0.06, unit = "calls") {
                // No universal draw-call budget exists. A raw count is displayed, but excluded
                // from scoring unless the recorder supplies a device/game-specific budget.
                null
            }.copy(note = "Measured draw calls are reported; no universal hardware-independent score is applied."),
            metric("network", "Network performance", r.networkLatencyMs, weight = 0.10, unit = "ms", enabled = r.networkRelevant) {
                inverseBudgetScore(it, 150.0)
            },
        )
    }

    private fun metric(
        id: String,
        label: String,
        evidence: MetricEvidence<Double>,
        weight: Double,
        unit: String,
        enabled: Boolean = true,
        score: (Double) -> Double?,
    ): MetricScore {
        if (!enabled || !evidence.available) {
            return MetricScore(id, label, null, weight, if (enabled) evidence.source else MetricSource.UNSUPPORTED, evidence.confidence, evidence.value, unit, evidence.note)
        }
        return MetricScore(id, label, score(evidence.value!!)?.roundToIntClamped(), weight, evidence.source, evidence.confidence, evidence.value, unit, evidence.note)
    }

    private fun unsupported(note: String) = MetricEvidence<Double>(null, MetricSource.UNSUPPORTED, 0.0, note)

    private fun compareMetric(before: MetricScore, after: MetricScore?): MetricComparison {
        if (after == null || before.score == null || after.score == null) {
            return MetricComparison(before.id, before.label, before.score, after?.score, null, "unsupported", null, "Metric unavailable in one recording.")
        }
        val change = percentChange(before.score, after.score)
        return MetricComparison(before.id, before.label, before.score, after.score, change, direction(change), after.score > before.score, after.note)
    }

    private fun ratioScore(value: Double, target: Double): Double = (value / target * 100.0).coerceIn(SCORE_MIN, SCORE_MAX)

    private fun inverseBudgetScore(value: Double, budget: Double): Double = (budget / max(value, 0.001) * 100.0).coerceIn(SCORE_MIN, SCORE_MAX)

    private fun percentChange(before: Number?, after: Number?): Double? {
        val b = before?.toDouble() ?: return null
        val a = after?.toDouble() ?: return null
        if (abs(b) < 0.000001) return if (abs(a) < 0.000001) 0.0 else null
        return ((a - b) / abs(b) * 100.0).roundTo(2)
    }

    private fun direction(change: Double?): String = when {
        change == null -> "unsupported"
        change > 0.5 -> "improved"
        change < -0.5 -> "worsened"
        else -> "unchanged"
    }

    private fun gradeFor(score: Double): PerformanceGrade = when {
        score >= 90.0 -> PerformanceGrade.EXCELLENT
        score >= 75.0 -> PerformanceGrade.GOOD
        score >= 50.0 -> PerformanceGrade.FAIR
        else -> PerformanceGrade.POOR
    }

    private fun Double.roundToIntClamped(): Int = min(SCORE_MAX, max(SCORE_MIN, this)).toInt()
    private fun Double.roundTo(decimals: Int): Double {
        val factor = 10.0.pow(decimals)
        return kotlin.math.round(this * factor) / factor
    }

    private fun Double.pow(exponent: Int): Double = Math.pow(this, exponent.toDouble())

}

private fun JSONObject.putNullable(key: String, value: Any?): JSONObject {
    put(key, value ?: JSONObject.NULL)
    return this
}

private fun MetricScore.toJson(): JSONObject = JSONObject().apply {
    put("id", id)
    put("label", label)
    putNullable("score", score)
    put("weight", weight)
    put("source", source.name)
    put("confidence", confidence)
    putNullable("value", value)
    put("unit", unit)
    putNullable("note", note)
}
