package com.flectos.data.backup

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class GroupPendingRosterCodecTest {
    @Test fun `web candidate object survives canonical to Room and back`() {
        val web = JsonParser.parseString("""{"groupId":"g","unconfirmed":true,"pendingRoster":{"senderPubkey":"admin","createdAt":102,"members":[{"pubkey":"me","role":"member"}],"removed":true}}""").asJsonObject
        val room = groupRowToRoom(web)
        assertTrue(room.get("pendingRoster").asJsonPrimitive.isString)
        assertEquals(web, groupRowToCanonical(room))
    }
    @Test fun `candidate absent in old backups stays absent`() {
        val old = JsonParser.parseString("""{"groupId":"g","unconfirmed":false}""").asJsonObject
        assertEquals(old, groupRowToCanonical(groupRowToRoom(old)))
    }
}
