package com.anadcurukovic.berylux.api.stats

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** The app's `LuxRulesTest`, case for case, then the floor at 0 in order. */
class LuxRulesTest {
    @Test
    fun `each difficulty gives its own Lux`() {
        assertEquals(10, LuxRules.forCase("EASY", isDaily = false))
        assertEquals(25, LuxRules.forCase("MEDIUM", isDaily = false))
        assertEquals(50, LuxRules.forCase("HARD", isDaily = false))
    }

    @Test
    fun `the daily case gives one and a half times as much, halves rounded up`() {
        assertEquals(15, LuxRules.forCase("EASY", isDaily = true))
        assertEquals(38, LuxRules.forCase("MEDIUM", isDaily = true)) // 37.5
        assertEquals(75, LuxRules.forCase("HARD", isDaily = true))
    }

    @Test
    fun `own challenges give no Lux`() {
        assertEquals(0, LuxRules.forCase(null, isDaily = false))
        assertEquals(0, LuxRules.forCase(null, isDaily = true))
    }

    @Test
    fun `a drop at 0 Lux costs nothing, as on the phone`() {
        // The phone: 0, then 0 after the drop, then 10. Summed and floored once it would be 5.
        assertEquals(10, LuxRules.balance(listOf(-5, 10)))
        assertEquals(0, LuxRules.balance(listOf(-5, -5)))
        assertEquals(0, LuxRules.balance(emptyList()))
    }

    @Test
    fun `Lux is floored after each step, not once at the end`() {
        // The phone: 10, 5, 0, 0, 25.
        assertEquals(25, LuxRules.balance(listOf(10, -5, -5, -5, 25)))
        // It never goes below 0. Nothing is floored: 50 - 5 + 15 - 5 = 55.
        assertEquals(55, LuxRules.balance(listOf(50, -5, 15, -5)))
    }
}
