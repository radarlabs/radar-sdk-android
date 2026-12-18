package io.radar.example.tests.panels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayIntegrityBenchmarkTest {

    @Test
    fun sixthPreparationWaitsUntilTheFirstLeavesTheWindow() {
        val limit = PlayIntegrityBenchmark.PreparationLimit()
        repeat(5) { assertEquals(0L, limit.delayMs(it * 1000L)) }
        assertEquals(55_000L, limit.delayMs(5_000L))
        assertEquals(0L, limit.delayMs(60_000L))
        assertEquals(1_000L, limit.delayMs(60_000L))
    }

    @Test
    fun percentileUsesNearestRank() {
        val values = (1..10).map { it.toDouble() }
        assertEquals(1.0, PlayIntegrityBenchmark.percentile(values, 0.0), 0.0)
        assertEquals(5.0, PlayIntegrityBenchmark.percentile(values, 0.5), 0.0)
        assertEquals(9.0, PlayIntegrityBenchmark.percentile(values, 0.9), 0.0)
        assertEquals(10.0, PlayIntegrityBenchmark.percentile(values, 1.0), 0.0)
        assertEquals(7.0, PlayIntegrityBenchmark.percentile(listOf(7.0), 0.9), 0.0)
        assertTrue(PlayIntegrityBenchmark.percentile(emptyList(), 0.5).isNaN())
    }

    @Test
    fun statsExcludeFailedSamplesButCountThem() {
        val result = PlayIntegrityBenchmark.Result(
            PlayIntegrityBenchmark.Config(googlePlayProjectNumber = 1L, iterations = 2, requestsPerIteration = 1),
            listOf(
                PlayIntegrityBenchmark.Sample(1, PlayIntegrityBenchmark.PHASE_PREPARE, 400.0),
                PlayIntegrityBenchmark.Sample(2, PlayIntegrityBenchmark.PHASE_PREPARE, 5000.0, "timeout"),
                PlayIntegrityBenchmark.Sample(1, PlayIntegrityBenchmark.PHASE_FIRST_REQUEST, 120.0),
            ),
            totalDurationMs = 5600.0,
        )

        val prepare = result.stats.single { it.phase == PlayIntegrityBenchmark.PHASE_PREPARE }
        assertEquals(1, prepare.count)
        assertEquals(1, prepare.failures)
        assertEquals(400.0, prepare.maxMs, 0.0)
        assertEquals(listOf("prepare", "firstRequest"), result.stats.map { it.phase })
        assertEquals(listOf("timeout"), result.errors)
    }

    @Test
    fun configRejectsRunsOverTheRequestCap() {
        PlayIntegrityBenchmark.Config(1L, iterations = 10, requestsPerIteration = 10)
        assertThrows(IllegalArgumentException::class.java) {
            PlayIntegrityBenchmark.Config(1L, iterations = 101, requestsPerIteration = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PlayIntegrityBenchmark.Config(1L, iterations = Int.MAX_VALUE, requestsPerIteration = Int.MAX_VALUE)
        }
    }
}
