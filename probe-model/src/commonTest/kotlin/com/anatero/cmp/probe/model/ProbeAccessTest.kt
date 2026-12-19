package com.anatero.cmp.probe.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ProbeAccessTest {
    private fun refusal(host: String? = "127.0.0.1:4251", origin: String? = null, token: String? = "s3cret", expected: String? = "s3cret") =
        probeRefusal(4251, host, origin, token, expected)

    @Test
    fun theCliIsAnswered() {
        assertNull(refusal())
        assertNull(refusal(host = "localhost:4251"))
        assertNull(refusal(host = "LOCALHOST:4251"))
    }

    @Test
    fun anotherHostIsRefused() {
        assertNotNull(refusal(host = "attacker.example:4251"))
        assertNotNull(refusal(host = "127.0.0.1.nip.io:4251"))
        assertNotNull(refusal(host = "127.0.0.1"))
        assertNotNull(refusal(host = "127.0.0.1:80"))
        assertNotNull(refusal(host = "0.0.0.0:4251"))
        assertNotNull(refusal(host = null))
    }

    @Test
    fun anyOriginIsRefused() {
        assertNotNull(refusal(origin = "https://attacker.example"))
        assertNotNull(refusal(origin = "http://127.0.0.1:4251"))
        assertNotNull(refusal(origin = "null"))
    }

    @Test
    fun aWrongOrMissingTokenIsRefused() {
        assertNotNull(refusal(token = null))
        assertNotNull(refusal(token = ""))
        assertNotNull(refusal(token = "s3cre"))
        assertNotNull(refusal(token = "s3cret!"))
        assertNotNull(refusal(token = "S3CRET"))
    }

    @Test
    fun aServerWithNoTokenAnswersNothing() {
        assertNotNull(refusal(token = null, expected = null))
        assertNotNull(refusal(token = "", expected = ""))
    }

    @Test
    fun theTokenFileIsPerPortUnderHome() {
        assertEquals("/home/ada/.anatero/probe/4251.token", probeTokenFile("/home/ada", 4251))
        assertEquals("/home/ada/.anatero/probe/4250.token", probeTokenFile("/home/ada/", 4250))
    }
}
