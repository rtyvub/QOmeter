package com.qometer.domain

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

@Serializable
enum class TariffPresetId {
    UPPCL_LMV1_URBAN,
    UPPCL_RURAL,
    FLAT_RATE,
    CUSTOM,
}

@Serializable
enum class SlabCalculationMode {
    /** Standard telescopic / progressive marginal slabs. */
    PROGRESSIVE,
    /** Crossing a threshold re-rates all units to that slab's rate. */
    CLIFF_ALL_UNITS,
}

@Serializable
data class TariffSlab(
    val upToKwh: Double?, // null = unlimited upper slab
    val ratePerKwhInr: Double,
)

@Serializable
data class TariffConfig(
    val presetId: TariffPresetId = TariffPresetId.UPPCL_LMV1_URBAN,
    val displayName: String = "UPPCL LMV-1 Urban (FY 2026–27)",
    val mode: SlabCalculationMode = SlabCalculationMode.PROGRESSIVE,
    val slabs: List<TariffSlab> = defaultUppclUrbanSlabs(),
    val flatRateInr: Double = 6.00,
    val electricityDutyPercent: Double = 5.0,
    val fixedChargePerKwInr: Double = 110.0,
    val contractedKw: Double = 2.0,
    val includeFixedCharge: Boolean = false,
    val billingCycleResetDay: Int = 1,
    val householdBaselineKwh: Double = 0.0,
) {
    companion object {
        fun defaultUppclUrbanSlabs(): List<TariffSlab> = listOf(
            TariffSlab(upToKwh = 150.0, ratePerKwhInr = 5.50),
            TariffSlab(upToKwh = 300.0, ratePerKwhInr = 6.00),
            TariffSlab(upToKwh = null, ratePerKwhInr = 6.50),
        )

        fun defaultUppclRuralSlabs(): List<TariffSlab> = listOf(
            TariffSlab(upToKwh = 100.0, ratePerKwhInr = 3.35),
            TariffSlab(upToKwh = 150.0, ratePerKwhInr = 3.85),
            TariffSlab(upToKwh = 300.0, ratePerKwhInr = 5.00),
            TariffSlab(upToKwh = null, ratePerKwhInr = 5.50),
        )

        fun forPreset(preset: TariffPresetId): TariffConfig = when (preset) {
            TariffPresetId.UPPCL_LMV1_URBAN -> TariffConfig(
                presetId = TariffPresetId.UPPCL_LMV1_URBAN,
                displayName = "UPPCL LMV-1 Urban (FY 2026–27)",
                mode = SlabCalculationMode.PROGRESSIVE,
                slabs = defaultUppclUrbanSlabs(),
                electricityDutyPercent = 5.0,
                fixedChargePerKwInr = 110.0,
            )

            TariffPresetId.UPPCL_RURAL -> TariffConfig(
                presetId = TariffPresetId.UPPCL_RURAL,
                displayName = "UPPCL Rural Domestic",
                mode = SlabCalculationMode.PROGRESSIVE,
                slabs = defaultUppclRuralSlabs(),
                electricityDutyPercent = 5.0,
                fixedChargePerKwInr = 90.0,
            )

            TariffPresetId.FLAT_RATE -> TariffConfig(
                presetId = TariffPresetId.FLAT_RATE,
                displayName = "Flat Rate",
                mode = SlabCalculationMode.PROGRESSIVE,
                slabs = listOf(TariffSlab(upToKwh = null, ratePerKwhInr = 6.00)),
                flatRateInr = 6.00,
                electricityDutyPercent = 0.0,
                fixedChargePerKwInr = 0.0,
            )

            TariffPresetId.CUSTOM -> TariffConfig(
                presetId = TariffPresetId.CUSTOM,
                displayName = "Custom Slabs",
            )
        }
    }
}

@Serializable
data class SlabBreakdownRow(
    val label: String,
    val kwhInSlab: Double,
    val ratePerKwhInr: Double,
    val amountInr: Double,
)

object TariffCalculator {

    /**
     * Breaks down [plugKwh] into slab-by-slab ₹ amounts (pre-duty base + duty line item),
     * taking [TariffConfig.householdBaselineKwh] into account.
     */
    fun slabBreakdown(plugKwh: Double, config: TariffConfig): List<SlabBreakdownRow> {
        if (plugKwh <= 0.0) return emptyList()
        if (config.presetId == TariffPresetId.FLAT_RATE) {
            val rate = max(0.0, config.flatRateInr)
            return listOf(
                SlabBreakdownRow(
                    label = "Flat Rate",
                    kwhInSlab = plugKwh,
                    ratePerKwhInr = rate,
                    amountInr = plugKwh * rate,
                )
            )
        }

        val baseline = max(0.0, config.householdBaselineKwh)
        val totalEnd = baseline + plugKwh
        if (config.mode == SlabCalculationMode.CLIFF_ALL_UNITS) {
            val rate = slabRateAt(totalEnd, config.slabs)
            return listOf(
                SlabBreakdownRow(
                    label = "Cliff Tier Rate",
                    kwhInSlab = plugKwh,
                    ratePerKwhInr = rate,
                    amountInr = plugKwh * rate,
                )
            )
        }

        val rows = mutableListOf<SlabBreakdownRow>()
        var prevCap = 0.0
        for (slab in config.slabs) {
            val cap = slab.upToKwh
            val rate = max(0.0, slab.ratePerKwhInr)
            if (cap == null) {
                val start = max(prevCap, baseline)
                val used = (totalEnd - start).coerceAtLeast(0.0)
                if (used > 0.0) {
                    rows += SlabBreakdownRow(
                        label = "${prevCap.toInt()}+ kWh",
                        kwhInSlab = used,
                        ratePerKwhInr = rate,
                        amountInr = used * rate,
                    )
                }
                break
            }
            if (cap <= prevCap) continue
            val segStart = max(prevCap, baseline)
            val segEnd = min(cap, totalEnd)
            val used = (segEnd - segStart).coerceAtLeast(0.0)
            if (used > 0.0) {
                val lowerLabel = if (prevCap == 0.0) 0 else prevCap.toInt() + 1
                rows += SlabBreakdownRow(
                    label = "$lowerLabel–${cap.toInt()} kWh",
                    kwhInSlab = used,
                    ratePerKwhInr = rate,
                    amountInr = used * rate,
                )
            }
            prevCap = cap
            if (totalEnd <= cap) break
        }
        return rows
    }

    /**
     * Computes incremental energy charge (including electricity duty) for [plugKwh]
     * when the household already sits at [TariffConfig.householdBaselineKwh].
     */
    fun energyCostInr(plugKwh: Double, config: TariffConfig): Double {
        if (plugKwh <= 0.0) return 0.0
        val dutyFactor = 1.0 + max(0.0, config.electricityDutyPercent) / 100.0

        val baseCost = if (config.presetId == TariffPresetId.FLAT_RATE) {
            plugKwh * max(0.0, config.flatRateInr)
        } else {
            val totalKwh = max(0.0, config.householdBaselineKwh) + plugKwh
            when (config.mode) {
                SlabCalculationMode.PROGRESSIVE ->
                    progressiveCost(totalKwh, config.slabs) -
                        progressiveCost(max(0.0, config.householdBaselineKwh), config.slabs)

                SlabCalculationMode.CLIFF_ALL_UNITS -> {
                    val rate = slabRateAt(totalKwh, config.slabs)
                    plugKwh * rate
                }
            }
        }
        return baseCost * dutyFactor
    }

    /**
     * Authoritative marginal cost (including electricity duty) for [periodKwh]
     * occurring after [priorCyclePlugKwh] in the same billing cycle.
     */
    fun periodEnergyCostInr(
        priorCyclePlugKwh: Double,
        periodKwh: Double,
        config: TariffConfig,
    ): Double {
        if (periodKwh <= 0.0) return 0.0
        val prior = max(0.0, priorCyclePlugKwh)
        return (energyCostInr(prior + periodKwh, config) - energyCostInr(prior, config))
            .coerceAtLeast(0.0)
    }

    /** Current marginal ₹/kWh (including duty) at the user's current cycle usage. */
    fun currentMarginalRateInr(cyclePlugKwh: Double, config: TariffConfig): Double {
        val dutyFactor = 1.0 + max(0.0, config.electricityDutyPercent) / 100.0
        val rawRate = if (config.presetId == TariffPresetId.FLAT_RATE) {
            max(0.0, config.flatRateInr)
        } else {
            val atKwh = max(0.0, config.householdBaselineKwh) + max(0.0, cyclePlugKwh)
            slabRateAt(atKwh, config.slabs)
        }
        return rawRate * dutyFactor
    }

    /** Instantaneous burn rate in ₹/hour for [watts] at current marginal slab. */
    fun liveInrPerHour(watts: Double, cyclePlugKwh: Double, config: TariffConfig): Double {
        if (watts <= 0.0) return 0.0
        val kw = watts / 1000.0
        return kw * currentMarginalRateInr(cyclePlugKwh, config)
    }

    fun monthlyFixedChargeInr(config: TariffConfig): Double {
        if (!config.includeFixedCharge) return 0.0
        val dutyFactor = 1.0 + max(0.0, config.electricityDutyPercent) / 100.0
        return max(0.0, config.fixedChargePerKwInr) * max(0.0, config.contractedKw) * dutyFactor
    }

    private fun progressiveCost(kwh: Double, slabs: List<TariffSlab>): Double {
        if (kwh <= 0.0 || slabs.isEmpty()) return 0.0
        var prevCap = 0.0
        var total = 0.0
        for (slab in slabs) {
            val cap = slab.upToKwh
            if (cap == null) {
                if (kwh > prevCap) {
                    total += (kwh - prevCap) * max(0.0, slab.ratePerKwhInr)
                }
                break
            }
            if (cap <= prevCap) continue
            val inSlab = min(kwh, cap) - prevCap
            if (inSlab > 0.0) {
                total += inSlab * max(0.0, slab.ratePerKwhInr)
            }
            prevCap = cap
            if (kwh <= cap) break
        }
        return total
    }

    private fun slabRateAt(kwh: Double, slabs: List<TariffSlab>): Double {
        if (slabs.isEmpty()) return 0.0
        for (slab in slabs) {
            val cap = slab.upToKwh ?: return max(0.0, slab.ratePerKwhInr)
            if (kwh <= cap) return max(0.0, slab.ratePerKwhInr)
        }
        return max(0.0, slabs.last().ratePerKwhInr)
    }
}
