package com.qometer

import com.qometer.domain.ElectricalMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ElectricalMathTest {

    @Test
    fun computePowerFactor_matchesObservedSmpsLoadAndClamps() {
        val pf = ElectricalMath.computePowerFactor(
            watts = 31.62,
            voltageVolts = 257.6,
            currentAmps = 0.193,
        )!!
        assertEquals(0.636, pf, 0.01)

        val clamped = ElectricalMath.computePowerFactor(
            watts = 110.0,
            voltageVolts = 230.0,
            currentAmps = 0.4,
        )!!
        assertEquals(1.0, clamped, 1e-6)
    }

    @Test
    fun computePowerFactor_returnsNullWhenApparentPowerTooLowOrVoltageMissing() {
        assertNull(ElectricalMath.computePowerFactor(0.0, 230.0, 0.001))
        assertNull(ElectricalMath.computePowerFactor(10.0, null, 0.1))
    }
}
