package io.radar.example.tests.panels

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.StandardIntegrityManager
import com.google.android.play.core.integrity.StandardIntegrityManager.PrepareIntegrityTokenRequest
import com.google.android.play.core.integrity.StandardIntegrityManager.StandardIntegrityTokenRequest
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Measures how long each phase of a Play Integrity standard request takes on this device.
 *
 * Each iteration builds a fresh [StandardIntegrityManager], warms up a token provider with
 * `prepareIntegrityToken` (the cold path the SDK takes on first use and every 12 hours), then
 * requests [Config.requestsPerIteration] tokens from that provider (the warm path every other
 * verified request takes). Phases run one at a time so they don't contend with each other.
 *
 * Phases:
 * - `createManager`: `IntegrityManagerFactory.createStandard`
 * - `prepare`: `prepareIntegrityToken` until the provider is ready
 * - `firstRequest`: first token request on a freshly prepared provider
 * - `warmRequest`: each later token request on the same provider
 *
 * Every sample is also logged under the `RadarIntegrityBench` tag, so
 * `adb logcat -s RadarIntegrityBench` captures a run without the app's UI.
 *
 * Each token request counts against the cloud project's Play Integrity daily quota. A run is
 * capped at [MAX_TOTAL_REQUESTS] token requests.
 */
internal object PlayIntegrityBenchmark {

    private const val TAG = "RadarIntegrityBench"

    data class Config(
        val googlePlayProjectNumber: Long,
        val iterations: Int = 5,
        val requestsPerIteration: Int = 3,
        /** Pause between iterations, so back-to-back runs don't only measure a hot Play Store. */
        val delayBetweenIterationsMs: Long = 0L,
    ) {
        init {
            require(iterations > 0) { "iterations must be > 0" }
            require(requestsPerIteration > 0) { "requestsPerIteration must be > 0" }
            require(delayBetweenIterationsMs >= 0) { "delayBetweenIterationsMs must be >= 0" }
            require(iterations.toLong() * requestsPerIteration <= MAX_TOTAL_REQUESTS) {
                "iterations x requestsPerIteration must be <= $MAX_TOTAL_REQUESTS"
            }
        }
    }

    data class Sample(
        val iteration: Int,
        val phase: String,
        val durationMs: Double,
        val error: String? = null,
    ) {
        val succeeded: Boolean get() = error == null

        fun toJson(): JSONObject = JSONObject().apply {
            put("iteration", iteration)
            put("phase", phase)
            put("durationMs", durationMs)
            if (error != null) put("error", error)
        }
    }

    data class PhaseStats(
        val phase: String,
        val count: Int,
        val failures: Int,
        val minMs: Double,
        val medianMs: Double,
        val p90Ms: Double,
        val maxMs: Double,
        val meanMs: Double,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("phase", phase)
            put("count", count)
            put("failures", failures)
            putMs("minMs", minMs)
            putMs("medianMs", medianMs)
            putMs("p90Ms", p90Ms)
            putMs("maxMs", maxMs)
            putMs("meanMs", meanMs)
        }
    }

    class Result internal constructor(
        val config: Config,
        val samples: List<Sample>,
        val totalDurationMs: Double,
    ) {
        /** Stats over successful samples, per phase, in phase order. */
        val stats: List<PhaseStats> by lazy {
            PHASES.mapNotNull { phase ->
                val all = samples.filter { it.phase == phase }
                if (all.isEmpty()) return@mapNotNull null
                val ok = all.filter { it.succeeded }.map { it.durationMs }.sorted()
                PhaseStats(
                    phase = phase,
                    count = ok.size,
                    failures = all.size - ok.size,
                    minMs = ok.firstOrNull() ?: Double.NaN,
                    medianMs = percentile(ok, 0.5),
                    p90Ms = percentile(ok, 0.9),
                    maxMs = ok.lastOrNull() ?: Double.NaN,
                    meanMs = if (ok.isEmpty()) Double.NaN else ok.average(),
                )
            }
        }

        val errors: List<String> get() = samples.mapNotNull { it.error }.distinct()

        /** A fixed-width table for logs and the example app console. */
        fun summary(): String = buildString {
            append(
                "Play Integrity benchmark: ${config.iterations} iterations x " +
                    "${config.requestsPerIteration} requests, ${fmt(totalDurationMs)} ms total\n"
            )
            append(String.format(Locale.US, "%-14s %4s %4s %8s %8s %8s %8s\n", "phase", "n", "fail", "min", "p50", "p90", "max"))
            for (s in stats) {
                append(
                    String.format(
                        Locale.US, "%-14s %4d %4d %8s %8s %8s %8s\n",
                        s.phase, s.count, s.failures, fmt(s.minMs), fmt(s.medianMs), fmt(s.p90Ms), fmt(s.maxMs)
                    )
                )
            }
            if (errors.isNotEmpty()) {
                append("errors:\n")
                errors.forEach { append("  ").append(it).append('\n') }
            }
        }.trimEnd()

        fun toJson(): JSONObject = JSONObject().apply {
            put("googlePlayProjectNumber", config.googlePlayProjectNumber)
            put("iterations", config.iterations)
            put("requestsPerIteration", config.requestsPerIteration)
            put("delayBetweenIterationsMs", config.delayBetweenIterationsMs)
            put("totalDurationMs", totalDurationMs)
            put("stats", JSONArray().apply { stats.forEach { put(it.toJson()) } })
            put("samples", JSONArray().apply { samples.forEach { put(it.toJson()) } })
        }
    }

    const val PHASE_CREATE_MANAGER = "createManager"
    const val PHASE_PREPARE = "prepare"
    const val PHASE_FIRST_REQUEST = "firstRequest"
    const val PHASE_WARM_REQUEST = "warmRequest"
    private val PHASES = listOf(PHASE_CREATE_MANAGER, PHASE_PREPARE, PHASE_FIRST_REQUEST, PHASE_WARM_REQUEST)
    const val MAX_TOTAL_REQUESTS = 100

    // Play allows five warm-ups per minute, even if the user starts a new run.
    internal class PreparationLimit {
        private val starts = ArrayDeque<Long>()

        fun delayMs(now: Long): Long {
            while (starts.isNotEmpty() && now - starts.first() >= 60_000L) starts.removeFirst()
            if (starts.size >= 5) return 60_000L - (now - starts.first())
            starts.addLast(now)
            return 0L
        }
    }

    private val preparationLimit = PreparationLimit()
    private val running = AtomicBoolean(false)

    /** True while a run is in progress. A second [run] call fails while this is true. */
    val isRunning: Boolean get() = running.get()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Runs the benchmark and calls [onComplete] on the main thread with every sample. [onSample]
     * is called on the main thread as each phase finishes, for live progress.
     *
     * Only one run happens at a time; a call made while one is running fails with
     * [IllegalStateException]. If the Play Integrity library isn't on the classpath, [onComplete]
     * gets a result whose only sample is a `createManager` failure.
     */
    @JvmSynthetic
    fun run(
        context: Context,
        config: Config,
        onSample: ((Sample) -> Unit)? = null,
        onComplete: (Result) -> Unit,
    ) {
        check(running.compareAndSet(false, true)) { "A Play Integrity benchmark is already running" }
        Runner(context.applicationContext, config, onSample) { result ->
            running.set(false)
            onComplete(result)
        }.start()
    }

    private class Runner(
        val context: Context,
        val config: Config,
        val onSample: ((Sample) -> Unit)?,
        val onComplete: (Result) -> Unit,
    ) {
        private val samples = mutableListOf<Sample>()
        private val runStartNanos = SystemClock.elapsedRealtimeNanos()

        fun start() {
            Log.i(TAG, "start | project = ${config.googlePlayProjectNumber}, iterations = ${config.iterations}, requestsPerIteration = ${config.requestsPerIteration}")
            mainHandler.post { runIteration(1) }
        }

        private fun record(iteration: Int, phase: String, startNanos: Long, error: String? = null) {
            val sample = Sample(iteration, phase, elapsedMs(startNanos), error)
            samples.add(sample)
            Log.i(TAG, "iteration = $iteration, phase = $phase, durationMs = ${fmt(sample.durationMs)}" + (error?.let { ", error = $it" } ?: ""))
            onSample?.invoke(sample)
        }

        private fun runIteration(iteration: Int) {
            if (iteration > config.iterations) {
                finish()
                return
            }

            val delay = preparationLimit.delayMs(SystemClock.elapsedRealtime())
            if (delay > 0) {
                mainHandler.postDelayed({ runIteration(iteration) }, delay)
                return
            }
            val createStart = SystemClock.elapsedRealtimeNanos()
            val manager = try {
                IntegrityManagerFactory.createStandard(context)
            } catch (e: Throwable) {
                // NoClassDefFoundError when the app doesn't ship com.google.android.play:integrity.
                record(iteration, PHASE_CREATE_MANAGER, createStart, e.toString())
                finish()
                return
            }
            record(iteration, PHASE_CREATE_MANAGER, createStart)

            val prepareStart = SystemClock.elapsedRealtimeNanos()
            manager.prepareIntegrityToken(
                PrepareIntegrityTokenRequest.builder()
                    .setCloudProjectNumber(config.googlePlayProjectNumber)
                    .build()
            )
                .addOnSuccessListener { provider ->
                    record(iteration, PHASE_PREPARE, prepareStart)
                    runRequest(iteration, provider, 1)
                }
                .addOnFailureListener { e ->
                    record(iteration, PHASE_PREPARE, prepareStart, e.message ?: e.toString())
                    nextIteration(iteration)
                }
        }

        private fun runRequest(
            iteration: Int,
            provider: StandardIntegrityManager.StandardIntegrityTokenProvider,
            request: Int,
        ) {
            if (request > config.requestsPerIteration) {
                nextIteration(iteration)
                return
            }

            val phase = if (request == 1) PHASE_FIRST_REQUEST else PHASE_WARM_REQUEST
            val start = SystemClock.elapsedRealtimeNanos()
            provider.request(
                StandardIntegrityTokenRequest.builder()
                    // Unique per request so nothing upstream can serve a cached verdict.
                    .setRequestHash(UUID.randomUUID().toString())
                    .build()
            )
                .addOnSuccessListener {
                    record(iteration, phase, start)
                    runRequest(iteration, provider, request + 1)
                }
                .addOnFailureListener { e ->
                    record(iteration, phase, start, e.message ?: e.toString())
                    runRequest(iteration, provider, request + 1)
                }
        }

        private fun nextIteration(iteration: Int) {
            mainHandler.postDelayed({ runIteration(iteration + 1) }, config.delayBetweenIterationsMs)
        }

        private fun finish() {
            val result = Result(config, samples.toList(), elapsedMs(runStartNanos))
            result.summary().lines().forEach { Log.i(TAG, it) }
            onComplete(result)
        }
    }

    private fun elapsedMs(startNanos: Long): Double =
        (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000.0

    private fun fmt(ms: Double): String =
        if (ms.isNaN()) "-" else String.format(Locale.US, "%.1f", ms)

    /** org.json rejects NaN, so a phase with no successful samples writes null. */
    private fun JSONObject.putMs(name: String, ms: Double) {
        put(name, if (ms.isNaN()) JSONObject.NULL else ms)
    }

    /** Nearest-rank percentile of an ascending list. */
    internal fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return Double.NaN
        val rank = kotlin.math.ceil(p * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }
}
