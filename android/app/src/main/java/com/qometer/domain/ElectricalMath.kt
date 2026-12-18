package com.qometer.domain

object ElectricalMath {
    /**
     * Computes power factor `W / (V * A)` clamped to `0.0..1.0` when apparent power > 0.5 VA.
     */
    fun computePowerFactor(
        watts: Double,
        voltageVolts: Double?,
        currentAmps: Double,
    ): Double? {
        val v = voltageVolts ?: return null
        val apparentVa = v * currentAmps
        if (apparentVa <= 0.5) return null
        return (watts / apparentVa).coerceIn(0.0, 1.0)
    }
}
