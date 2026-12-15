package com.anadcurukovic.berylux.api.stats

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The app's `RankRulesTest` for the rank itself. The progress bar is the phone's alone. */
class RankRulesTest {
    @Test
    fun `every rank starts exactly at its threshold`() {
        val expected = listOf(
            0 to GemRank.GOSHENITE,
            499 to GemRank.GOSHENITE,
            500 to GemRank.HELIODOR,
            1_999 to GemRank.HELIODOR,
            2_000 to GemRank.MORGANITE,
            4_999 to GemRank.MORGANITE,
            5_000 to GemRank.AQUAMARINE,
            10_999 to GemRank.AQUAMARINE,
            11_000 to GemRank.EMERALD,
            21_999 to GemRank.EMERALD,
            22_000 to GemRank.RED_BERYL,
            1_000_000 to GemRank.RED_BERYL,
        )
        expected.forEach { (lux, rank) -> assertEquals(rank, RankRules.rankFor(lux), "$lux Lux") }
    }

    @Test
    fun `negative Lux is refused`() {
        assertFailsWith<IllegalArgumentException> { RankRules.rankFor(-1) }
    }
}
