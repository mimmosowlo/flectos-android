package com.flectos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashLogTest {

    @Test
    fun `redige messaggi top-level, multiline, Caused by e Suppressed preservando lo stack`() {
        val raw = """
            java.lang.IllegalStateException: nsec1secretvalue payload json {"body":"hello"}
            second line of leaked message
            	at com.flectos.Foo.bar(Foo.kt:42)
            Caused by: com.google.gson.JsonSyntaxException: bad token "segreto"
            continuation line of cause
            	at com.flectos.Parser.parse(Parser.kt:12)
            	... 3 more
            	Suppressed: java.io.IOException: wss://relay.example/0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef
            		at com.flectos.Net.close(Net.kt:9)
        """.trimIndent()

        val redacted = CrashLog.redigi(raw)

        assertFalse(redacted.contains("nsec1secretvalue"))
        assertFalse(redacted.contains("second line of leaked message"))
        assertFalse(redacted.contains("segreto"))
        assertFalse(redacted.contains("continuation line of cause"))
        assertFalse(redacted.contains("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"))
        assertTrue(redacted.contains("java.lang.IllegalStateException: [messaggio omesso]"))
        assertTrue(redacted.contains("Caused by: com.google.gson.JsonSyntaxException: [messaggio omesso]"))
        assertTrue(redacted.contains("\tSuppressed: java.io.IOException: [messaggio omesso]"))
        assertTrue(redacted.contains("\tat com.flectos.Foo.bar(Foo.kt:42)"))
        assertTrue(redacted.contains("\tat com.flectos.Parser.parse(Parser.kt:12)"))
        assertTrue(redacted.contains("\t... 3 more"))
        assertTrue(redacted.contains("\t\tat com.flectos.Net.close(Net.kt:9)"))
    }

    @Test
    fun `preserva righe senza prefisso eccezione`() {
        val raw = "thread=main\n\tat com.flectos.App.onCreate(App.kt:10)"
        assertEquals(raw, CrashLog.redigi(raw))
    }

    @Test
    fun `scarta continuazioni con at testuale o chiave puntata e non scambia URL per classe [PRIV-10]`() {
        val raw = """
            java.lang.RuntimeException: failed
            at 12:30 secret payload
            foo.bar: leaked continuation
            	at com.flectos.Net.send(Net.kt:20)
            https://relay.example/path: detail
        """.trimIndent()

        val redacted = CrashLog.redigi(raw)

        assertFalse(redacted.contains("secret payload"))
        assertFalse(redacted.contains("foo.bar"))
        assertFalse(redacted.contains("leaked continuation"))
        assertTrue(redacted.contains("java.lang.RuntimeException: [messaggio omesso]"))
        assertTrue(redacted.contains("\tat com.flectos.Net.send(Net.kt:20)"))
        assertTrue(redacted.contains("https://relay.example/path: detail"))
        assertFalse(redacted.contains("https://relay.example/path: [messaggio omesso]"))
    }
}
