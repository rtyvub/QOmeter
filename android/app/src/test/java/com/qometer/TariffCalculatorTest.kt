package com.qometer

import com.qometer.domain.TariffCalculator
import com.qometer.domain.TariffConfig
import com.qometer.domain.TariffPresetId
import org.junit.Assert.assertEquals
import org.junit.Test

class TariffCalculatorTest {

    @Test
    fun uppclUrbanDefault_computesProgressiveSlabsWith5PercentDuty() {
        val cfg = TariffConfig.forPreset(TariffPresetId.UPPCL_LMV1_URBAN)
        // 200 kWh = 150 * 5.50 + 50 * 6.00 = 825 + 300 = 1125; + 5% duty = 1181.25
        val cost = TariffCalculator.energyCostInr(200.0, cfg)
        assertEquals(1181.25, cost, 1e-6)
    }

    @Test
    fun uppclUrbanWithBaselineOffset_usesHigherMarginalSlab() {
        val cfg = TariffConfig.forPreset(TariffPresetId.UPPCL_LMV1_URBAN)
            .copy(householdBaselineKwh = 320.0)
        // All 10 kWh sits in 301+ @ 6.50 * 1.05 duty = 68.25
        val cost = TariffCalculator.energyCostInr(10.0, cfg)
        assertEquals(68.25, cost, 1e-6)
        assertEquals(6.50 * 1.05, TariffCalculator.currentMarginalRateInr(0.0, cfg), 1e-6)
    }

    @Test
    fun uppclRuralPreset_matchesConfiguredSlabs() {
        val cfg = TariffConfig.forPreset(TariffPresetId.UPPCL_RURAL)
        // 120 kWh = 100 * 3.35 + 20 * 3.85 = 335 + 77 = 412; * 1.05 = 432.60
        assertEquals(432.60, TariffCalculator.energyCostInr(120.0, cfg), 1e-6)
    }

    @Test
    fun flatRatePreset_hasZeroDutyByDefault() {
        val cfg = TariffConfig.forPreset(TariffPresetId.FLAT_RATE)
        assertEquals(60.0, TariffCalculator.energyCostInr(10.0, cfg), 1e-6)
    }

    @Test
    fun slabBreakdown_splitsAcrossUppclSlabsWithBaselineOffset() {
        val cfg = TariffConfig.forPreset(TariffPresetId.UPPCL_LMV1_URBAN)
            .copy(householdBaselineKwh = 100.0)
        // 100 kWh plug usage from 100..200 kWh => 50 kWh in 0-150 @ 5.50, 50 kWh in 151-300 @ 6.00
        val rows = TariffCalculator.slabBreakdown(100.0, cfg)
        assertEquals(2, rows.size)
        assertEquals(50.0, rows[0].kwhInSlab, 1e-6)
        assertEquals(275.0, rows[0].amountInr, 1e-6)
        assertEquals(50.0, rows[1].kwhInSlab, 1e-6)
        assertEquals(300.0, rows[1].amountInr, 1e-6)
    }

    @Test
    fun sanctionedLoadDefaultIs2Kw_computesMonthlyFixedCharge() {
        val cfg = TariffConfig.forPreset(TariffPresetId.UPPCL_LMV1_URBAN)
            .copy(includeFixedCharge = true)
        assertEquals(2.0, cfg.contractedKw, 1e-6)
        // 110 * 2.0 * 1.05 = 231.0
        assertEquals(231.0, TariffCalculator.monthlyFixedChargeInr(cfg), 1e-6)
    }
}
