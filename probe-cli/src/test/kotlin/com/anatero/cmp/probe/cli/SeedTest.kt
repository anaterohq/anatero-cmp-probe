package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.cli.SeedServer.SeedCookie
import com.anatero.cmp.probe.cli.SeedServer.Seeded
import com.anatero.cmp.probe.model.ProbeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SeedTest {
    @Test
    fun `reads storage, cookies and the address, ignoring other fields`() {
        val seeded = Seeded.parse(
            """
            {"storage": {}, "cookies": [{"name": "anatero_refresh", "value": "abc", "path": "/auth", "httpOnly": true, "sameSite": "Lax"}],
             "open": "#/hob", "projectId": "p1"}
            """.trimIndent(),
        )
        assertEquals(emptyMap(), seeded.storage)
        assertEquals("#/hob", seeded.open)
        assertEquals(listOf(SeedCookie("anatero_refresh", "abc", path = "/auth", httpOnly = true, sameSite = "Lax")), seeded.cookies)
    }

    @Test
    fun `a cookie with only a name and value takes the defaults`() {
        val cookie = Seeded.parse("""{"cookies": [{"name": "a", "value": "b"}]}""").cookies.single()
        assertEquals(SeedCookie("a", "b", path = "/", httpOnly = false, secure = false, sameSite = "Lax", expires = null), cookie)
    }

    @Test
    fun `keeps secure, any sameSite spelling and expires in epoch seconds`() {
        val cookie = Seeded.parse("""{"cookies": [{"name": "a", "value": "b", "secure": true, "sameSite": "none", "expires": 1767225600}]}""").cookies.single()
        assertEquals(true, cookie.secure)
        assertEquals("None", cookie.sameSite)
        assertEquals(1767225600.0, cookie.expires)
    }

    @Test
    fun `missing cookies and storage are none`() {
        val seeded = Seeded.parse("""{"storage": {"token": "t"}}""")
        assertEquals(mapOf("token" to "t"), seeded.storage)
        assertTrue(seeded.cookies.isEmpty())
        assertEquals(null, seeded.open)
    }

    @Test
    fun `an unknown sameSite or a nameless cookie fails`() {
        assertFailsWith<ProbeException> { Seeded.parse("""{"cookies": [{"name": "a", "value": "b", "sameSite": "Sometimes"}]}""") }
        assertFailsWith<ProbeException> { Seeded.parse("""{"cookies": [{"value": "b"}]}""") }
    }
}
