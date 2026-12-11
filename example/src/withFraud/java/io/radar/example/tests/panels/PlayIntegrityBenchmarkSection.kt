package io.radar.example.tests.panels

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import io.radar.example.components.ActionButton
import io.radar.example.components.ActionButtonStyle
import io.radar.example.components.FieldEditor
import io.radar.example.store.LocalLogStore
import io.radar.sdk.fraud.internal.PlayIntegrityBenchmark
import io.radar.sdk.fraud.internal.RadarInternalApi

private const val PREFS = "io.radar.example.integrityBenchmark"
private const val KEY_PROJECT_NUMBER = "googlePlayProjectNumber"

/**
 * Runs [PlayIntegrityBenchmark] and writes the per-phase table to the console. The full JSON
 * (every sample) goes in the result's detail, and every sample is also in
 * `adb logcat -s RadarIntegrityBench`.
 */
@OptIn(RadarInternalApi::class)
@Composable
fun PlayIntegrityBenchmarkSection() {
    val log = LocalLogStore.current
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    var projectNumber by rememberSaveable { mutableStateOf(prefs.getString(KEY_PROJECT_NUMBER, "") ?: "") }
    var iterations by rememberSaveable { mutableStateOf("5") }
    var requests by rememberSaveable { mutableStateOf("3") }
    var running by remember { mutableStateOf(false) }

    FieldEditor(
        label = "Google Play cloud project number",
        value = projectNumber,
        onValueChange = {
            projectNumber = it.trim()
            prefs.edit { putString(KEY_PROJECT_NUMBER, projectNumber) }
        },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = iterations,
            onValueChange = { iterations = it.filter(Char::isDigit) },
            label = { Text("Iterations") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = requests,
            onValueChange = { requests = it.filter(Char::isDigit) },
            label = { Text("Requests / iteration") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f),
        )
    }
    ActionButton(
        if (running) "benchmark Play Integrity (running…)" else "benchmark Play Integrity",
        style = ActionButtonStyle.PRIMARY,
    ) {
        if (running) return@ActionButton
        if (PlayIntegrityBenchmark.isRunning) {
            log.writeError("benchmark Play Integrity", "A benchmark is already running")
            return@ActionButton
        }
        val project = projectNumber.toLongOrNull()
        val config = try {
            requireNotNull(project) { "Enter the numeric Google Play cloud project number" }
            PlayIntegrityBenchmark.Config(
                googlePlayProjectNumber = project,
                iterations = iterations.toIntOrNull() ?: 0,
                requestsPerIteration = requests.toIntOrNull() ?: 0,
            )
        } catch (e: IllegalArgumentException) {
            log.writeError("benchmark Play Integrity", e.message)
            return@ActionButton
        }

        running = true
        PlayIntegrityBenchmark.run(
            context,
            config,
            onSample = { sample ->
                val line = "integrity #${sample.iteration} ${sample.phase}: ${"%.1f".format(sample.durationMs)} ms"
                if (sample.succeeded) log.writeResult(line) else log.writeError(line, sample.error)
            },
        ) { result ->
            running = false
            val failed = result.samples.any { !it.succeeded }
            val summary = result.summary()
            val detail = summary + "\n\n" + result.toJson().toString(2)
            if (failed) {
                log.writeError("benchmark Play Integrity: finished with errors", detail)
            } else {
                log.writeResult("benchmark Play Integrity: done", detail)
            }
        }
    }
}
