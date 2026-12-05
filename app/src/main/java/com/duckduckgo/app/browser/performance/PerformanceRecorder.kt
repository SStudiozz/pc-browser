package com.duckduckgo.app.browser.performance

import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import org.json.JSONTokener
import org.json.JSONObject
import java.util.UUID
import kotlin.math.max

/**
 * Records only the supplied WebView. Browser-level metrics come from the page and native memory
 * comes from Android. Metrics that WebView/Android do not expose are left unsupported.
 */
class PerformanceRecorder(
    private val context: Context,
    private val webView: WebView,
    private val targetFps: Double = 60.0,
    private val sampleIntervalMs: Long = 500L,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var recording = false
    private var startedAtMs = 0L
    private var initialPssBytes = 0L
    private var latestResult: OverallPerformanceResult? = null
    private var completion: ((OverallPerformanceResult) -> Unit)? = null

    private val sampleRunnable = object : Runnable {
        override fun run() {
            if (!recording) return
            collectNativeMemory()
            webView.evaluateJavascript(JS_SNAPSHOT) { encoded ->
                val sample = parseSnapshot(encoded)
                if (sample != null) samples += sample
                if (recording) handler.postDelayed(this, sampleIntervalMs)
            }
        }
    }

    private data class Sample(
        val frameCount: Long,
        val averageFrameTimeMs: Double,
        val p95FrameTimeMs: Double,
        val droppedFrames: Long,
        val longTaskTotalMs: Double,
        val longTaskCount: Long,
        val resourceCount: Long,
        val resourceBytes: Long,
        val resourceDurationMs: Double,
        val drawCalls: Long,
    )

    private val samples = mutableListOf<Sample>()
    private val memorySamples = mutableListOf<Long>()

    fun isRecording(): Boolean = recording

    fun start() {
        if (recording) return
        recording = true
        startedAtMs = System.currentTimeMillis()
        samples.clear()
        memorySamples.clear()
        initialPssBytes = readPssBytes()
        webView.evaluateJavascript(JS_START) {
            handler.post(sampleRunnable)
        }
    }

    fun stop(onComplete: (OverallPerformanceResult) -> Unit) {
        if (!recording) {
            latestResult?.let(onComplete)
            return
        }
        completion = onComplete
        recording = false
        handler.removeCallbacks(sampleRunnable)
        webView.evaluateJavascript(JS_SNAPSHOT) { encoded ->
            parseSnapshot(encoded)?.let(samples::add)
            val result = buildResult()
            latestResult = result
            completion?.invoke(result)
            completion = null
        }
    }

    fun latestResult(): OverallPerformanceResult? = latestResult

    fun cancel() {
        recording = false
        handler.removeCallbacks(sampleRunnable)
        webView.evaluateJavascript(JS_STOP, null)
        samples.clear()
        memorySamples.clear()
        completion = null
    }

    private fun collectNativeMemory() {
        memorySamples += readPssBytes()
    }

    private fun readPssBytes(): Long {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        return max(0, info.totalPss).toLong() * 1024L
    }

    private fun buildResult(): OverallPerformanceResult {
        val durationMs = max(1L, System.currentTimeMillis() - startedAtMs)
        val frames = samples.sumOf { it.frameCount }
        val frameTime = samples.flatMap { sample ->
            if (sample.frameCount <= 0) emptyList() else listOf(sample.averageFrameTimeMs)
        }
        val averageFrameTime = frameTime.average().takeIf { it.isFinite() && it > 0 }
        val p95 = samples.map { it.p95FrameTimeMs }.filter { it.isFinite() && it > 0 }.maxOrNull()
        val dropped = samples.sumOf { it.droppedFrames }
        val totalResourceCount = samples.maxOfOrNull { it.resourceCount } ?: 0L
        val totalBytes = samples.maxOfOrNull { it.resourceBytes } ?: 0L
        val resourceDuration = samples.map { it.resourceDurationMs }.filter { it > 0 }.average()
        val drawCalls = samples.maxOfOrNull { it.drawCalls }?.toDouble()
        val memoryAverage = memorySamples.average().takeIf { it.isFinite() }?.toLong()
        val memoryPeak = memorySamples.maxOrNull()
        val memoryGrowth = if (memoryPeak != null) memoryPeak - initialPssBytes else null
        val totalFrames = samples.sumOf { it.frameCount }.takeIf { it > 0 }
        val fps = averageFrameTime?.let { 1_000.0 / it }
        val networkRelevant = totalResourceCount > 0
        fun evidence(source: MetricSource, confidence: Double, note: String? = null): (Double?) -> MetricEvidence<Double> =
            { value: Double? -> MetricEvidence(value, source, confidence, note) }
        val recording = PerformanceRecording(
            recordingId = UUID.randomUUID().toString(),
            startedAtEpochMs = startedAtMs,
            durationMs = durationMs,
            deviceFingerprint = android.os.Build.MODEL + ":" + android.os.Build.VERSION.SDK_INT,
            browserSettingsFingerprint = "pc-browser-desktop-webview",
            gameSettingsFingerprint = "unknown",
            scenarioId = webView.url,
            targetFps = targetFps,
            fpsAverage = evidence(MetricSource.BROWSER_REPORTED, .80)(fps),
            frameTimeAverageMs = evidence(MetricSource.BROWSER_REPORTED, .80)(averageFrameTime),
            frameTimeP95Ms = evidence(MetricSource.BROWSER_REPORTED, .75)(p95),
            frameTimeVarianceMs2 = unsupportedDouble("variance is not retained by this sampler"),
            droppedFrames = MetricEvidence(dropped, MetricSource.BROWSER_REPORTED, .75),
            totalFrames = MetricEvidence(totalFrames, MetricSource.BROWSER_REPORTED, .75),
            cpuUsagePercent = unsupportedDouble("WebView does not expose reliable per-tab CPU percentage"),
            cpuExecutionDelayMs = samples.sumOf { it.longTaskTotalMs }.let { evidence(MetricSource.BROWSER_REPORTED, .65)(it) },
            memoryAverageBytes = MetricEvidence(memoryAverage, MetricSource.NATIVE_ANDROID_REPORTED, .90),
            memoryPeakBytes = MetricEvidence(memoryPeak, MetricSource.NATIVE_ANDROID_REPORTED, .90),
            memoryGrowthBytes = MetricEvidence(memoryGrowth, MetricSource.NATIVE_ANDROID_REPORTED, .85),
            gpuFrameTimeMs = unsupportedDouble("Android WebView does not expose physical GPU frame time"),
            gpuUtilizationPercent = unsupportedDouble("Android WebView does not expose physical GPU utilization"),
            drawCallsAverage = evidence(MetricSource.BROWSER_REPORTED, .55, "WebGL draw calls are counted by a JavaScript wrapper; unsupported contexts are not included")(drawCalls),
            networkRelevant = networkRelevant,
            networkLatencyMs = evidence(MetricSource.BROWSER_REPORTED, .60, "Average Resource Timing duration, not a transport-level ping")(resourceDuration.takeIf { it.isFinite() && it > 0 }),
            networkRequestFailureRate = unsupportedDouble("WebView page JavaScript cannot observe all failed requests"),
        )
        return OverallPerformanceScorer.score(recording)
    }

    private fun unsupportedDouble(note: String) = MetricEvidence<Double>(null, MetricSource.UNSUPPORTED, 0.0, note)

    private fun parseSnapshot(encoded: String?): Sample? = runCatching {
        if (encoded == null || encoded == "null") return null
        val text = JSONTokener(encoded).nextValue().toString()
        val json = JSONObject(text)
        Sample(
            frameCount = json.optLong("frameCount"),
            averageFrameTimeMs = json.optDouble("averageFrameTimeMs", Double.NaN),
            p95FrameTimeMs = json.optDouble("p95FrameTimeMs", Double.NaN),
            droppedFrames = json.optLong("droppedFrames"),
            longTaskTotalMs = json.optDouble("longTaskTotalMs", 0.0),
            longTaskCount = json.optLong("longTaskCount"),
            resourceCount = json.optLong("resourceCount"),
            resourceBytes = json.optLong("resourceBytes"),
            resourceDurationMs = json.optDouble("resourceDurationMs", Double.NaN),
            drawCalls = json.optLong("drawCalls"),
        )
    }.getOrNull()

    companion object {
        private const val JS_START = """
            (() => {
              if (window.__pcPerf) return true;
              const p = {frames: [], longTasks: [], drawCalls: 0};
              let last = 0;
              const frame = t => { if (last) p.frames.push(t-last); last=t; requestAnimationFrame(frame); };
              requestAnimationFrame(frame);
              if (window.PerformanceObserver) {
                try { new PerformanceObserver(l => l.getEntries().forEach(e => p.longTasks.push(e.duration))).observe({type:'longtask', buffered:true}); } catch (_) {}
              }
              try {
                const wrap = (proto, name) => { const old=proto[name]; if(!old || old.__pcWrapped) return; const fn=function(){p.drawCalls++;return old.apply(this,arguments)}; fn.__pcWrapped=true; proto[name]=fn; };
                ['drawArrays','drawElements','drawRangeElements','drawArraysInstanced','drawElementsInstanced'].forEach(n => { wrap(WebGLRenderingContext.prototype,n); if(window.WebGL2RenderingContext) wrap(WebGL2RenderingContext.prototype,n); });
              } catch (_) {}
              window.__pcPerf = p;
              return true;
            })()
        """
        private const val JS_STOP = "window.__pcPerf = null"
        private const val JS_SNAPSHOT = """
            (() => {
              const p=window.__pcPerf;
              if(!p) return JSON.stringify({});
              const frames=p.frames.splice(0);
              const sorted=frames.slice().sort((a,b)=>a-b);
              const avg=frames.length?frames.reduce((a,b)=>a+b,0)/frames.length:0;
              const p95=sorted.length?sorted[Math.min(sorted.length-1,Math.floor(sorted.length*.95))]:0;
              const target=1000/60;
              const dropped=frames.filter(x=>x>target*1.5).length;
              const resources=performance.getEntriesByType('resource');
              const bytes=resources.reduce((a,e)=>a+(e.transferSize||e.encodedBodySize||0),0);
              const duration=resources.length?resources.reduce((a,e)=>a+e.duration,0)/resources.length:0;
              const tasks=p.longTasks.splice(0);
              return JSON.stringify({frameCount:frames.length,averageFrameTimeMs:avg,p95FrameTimeMs:p95,droppedFrames:dropped,longTaskTotalMs:tasks.reduce((a,b)=>a+b,0),longTaskCount:tasks.length,resourceCount:resources.length,resourceBytes:bytes,resourceDurationMs:duration,drawCalls:p.drawCalls});
            })()
        """
    }
}
