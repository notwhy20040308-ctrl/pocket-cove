package com.lumi.agentpocket.benchmarks

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val baseline = BaselineProfileRule()

    @Test
    fun offlineDemoJourneys() = baseline.collect(POCKET_PACKAGE, maxIterations = 5, stableIterations = 2) {
        pressHome()
        startActivityAndWait()
        val ui = BenchmarkUi(device)
        ui.awaitHome()
        ui.enterOfflineDemo()
        ui.openSessionAndReturn()
        ui.switchSkin()
    }
}
