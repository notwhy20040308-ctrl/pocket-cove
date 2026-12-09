package com.lumi.agentpocket.benchmarks

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupBenchmarks {
    @get:Rule
    val benchmark = MacrobenchmarkRule()

    @Test
    fun coldWithoutCompilation() = measureCold(CompilationMode.None())

    @Test
    fun coldWithPartialCompilation() = measureCold(CompilationMode.Partial())

    private fun measureCold(compilation: CompilationMode) = benchmark.measureRepeated(
        packageName = POCKET_PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = compilation,
        startupMode = StartupMode.COLD,
        iterations = 5,
        setupBlock = { pressHome() },
    ) {
        startActivityAndWait()
        BenchmarkUi(device).awaitHome()
    }
}
