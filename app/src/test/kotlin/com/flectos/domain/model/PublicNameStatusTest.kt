package com.flectos.domain.model

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class PublicNameStatusTest {
    @Test fun publicWireValuesIncludePendingTakenAndHandleUnknownValues() {
        val gson = Gson()
        fun decode(status: String) = gson.fromJson(
            """{"name":"alice","status":"$status"}""", StatusResult::class.java
        )
        assertEquals(PublicNameStatus.FREE, decode("free").status)
        assertEquals(PublicNameStatus.ACTIVE, decode("active").status)
        assertEquals(PublicNameStatus.TAKEN, decode("taken").status)
        assertNull(decode("future").status)
        assertNull(gson.fromJson("""{"name":"alice"}""", StatusResult::class.java).status)
        val privateName = gson.fromJson(
            """{"name":"alice","status":"pending","tier":"1y"}""", MyName::class.java
        )
        assertEquals(EntryStatus.PENDING, privateName.status)
        assertEquals(Tier.ONE_YEAR, privateName.tier)
    }
}
