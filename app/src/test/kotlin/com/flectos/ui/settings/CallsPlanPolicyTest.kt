package com.flectos.ui.settings

import com.flectos.data.repository.EntitlementTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallsPlanPolicyTest {

    @Test
    fun `single day tier omits per day breakdown`() {
        val tier = EntitlementTier(id = "1d", priceSat = 100, durationSec = 86_400L)
        assertNull(callsPerDaySat(tier))
    }

    @Test
    fun `lifetime tier omits per day breakdown`() {
        val tier = EntitlementTier(id = "life", priceSat = 50_000, durationSec = null)
        assertNull(callsPerDaySat(tier))
    }

    @Test
    fun `multi day tiers compute rounded sat per day`() {
        val week = EntitlementTier(id = "1w", priceSat = 665, durationSec = 7L * 86_400L)
        val month = EntitlementTier(id = "1m", priceSat = 2_730, durationSec = 30L * 86_400L)
        val year = EntitlementTier(id = "1y", priceSat = 27_375, durationSec = 365L * 86_400L)

        assertEquals(95L, callsPerDaySat(week))
        assertEquals(91L, callsPerDaySat(month))
        assertEquals(75L, callsPerDaySat(year))
    }
}
