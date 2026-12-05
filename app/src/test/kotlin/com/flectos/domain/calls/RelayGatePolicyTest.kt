package com.flectos.domain.calls

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayGatePolicyTest {

    @Test fun `sempre relay senza relay ferma la chiamata`() =
        assertTrue(RelayGatePolicy.ferma(forceRelay = true, hasRelay = false, allowDirect = false))

    @Test fun `con il relay disponibile non ferma niente`() =
        assertFalse(RelayGatePolicy.ferma(forceRelay = true, hasRelay = true, allowDirect = false))

    @Test fun `chiama lo stesso procede anche senza relay`() =
        assertFalse(RelayGatePolicy.ferma(forceRelay = true, hasRelay = false, allowDirect = true))

    @Test fun `senza sempre relay non si ferma mai, nemmeno senza relay`() =
        assertFalse(RelayGatePolicy.ferma(forceRelay = false, hasRelay = false, allowDirect = false))
}
