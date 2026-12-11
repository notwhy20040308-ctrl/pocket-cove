package com.lumi.agentpocket

import org.junit.Assert.assertTrue
import org.junit.Test

class ModalGlassVeilTest {
    @Test
    fun unblurredDayVeilLimitsSharpBackdropAtEveryStop() {
        val (top, middle, bottom) = unblurredModalVeilAlpha(night = false)

        assertTrue(listOf(top, middle, bottom).all { it in 0.985f..0.995f })
    }

    @Test
    fun unblurredNightVeilLimitsSharpBackdropAtEveryStop() {
        val (top, middle, bottom) = unblurredModalVeilAlpha(night = true)

        assertTrue(listOf(top, middle, bottom).all { it >= 0.97f })
    }
}
