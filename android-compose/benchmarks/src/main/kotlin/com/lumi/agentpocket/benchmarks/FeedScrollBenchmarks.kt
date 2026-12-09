package com.lumi.agentpocket.benchmarks

import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeedScrollBenchmarks {
    @get:Rule
    val benchmark = MacrobenchmarkRule()

    @Test
    fun offlineDemoScroll() = benchmark.measureRepeated(
        packageName = POCKET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        iterations = 5,
        setupBlock = {
            killProcess()
            startActivityAndWait()
            BenchmarkUi(device).enterOfflineDemo()
        },
    ) {
        BenchmarkUi(device).scrollFeed()
    }
}
