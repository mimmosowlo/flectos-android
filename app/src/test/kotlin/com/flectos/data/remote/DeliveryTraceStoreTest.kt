package com.flectos.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeliveryTraceStoreTest {

    @Test
    fun `aliases evicts oldest entries past cap while resolving newest`() {
        val store = DeliveryTraceStore()
        val total = 650
        for (i in 0 until total) {
            store.alias("disp-$i", "pub-$i")
        }
        val traces = mapOf(
            "pub-0" to DeliveryTrace(seen = listOf("wss://old.example")),
            "pub-649" to DeliveryTrace(seen = listOf("wss://new.example")),
        )
        assertNull(store.traceFor("disp-0", traces))
        assertEquals(listOf("wss://new.example"), store.traceFor("disp-649", traces)?.seen)
    }
}
