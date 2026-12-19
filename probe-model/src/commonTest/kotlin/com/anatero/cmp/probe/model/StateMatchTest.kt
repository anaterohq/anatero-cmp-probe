package com.anatero.cmp.probe.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StateMatchTest {

    private fun state(text: String) = mapOf("id" to "HomeViewModel#1", "state" to text, "fields" to stateFields(text))

    @Test
    fun readsFieldsOrFieldAndIs() {
        assertEquals(mapOf("busy" to "false", "error" to "null", "count" to "3"), expectedFields(mapOf("fields" to mapOf("busy" to false, "error" to null, "count" to 3L))))
        assertEquals(mapOf("busy" to "true"), expectedFields(mapOf("field" to "busy", "is" to true)))
        assertEquals(mapOf(WHOLE_STATE to "S(a=1)"), expectedFields(mapOf("is" to "S(a=1)")))
    }

    @Test
    fun saysWhatDoesNotMatch() {
        val s = state("S(busy=true, page=P(n=2))")
        assertEquals(emptyList(), stateMismatches(s, mapOf("busy" to "true", "page.n" to "2")))
        assertEquals(listOf("busy is true, not false"), stateMismatches(s, mapOf("busy" to "false")))
        assertTrue(stateMismatches(s, mapOf("nope" to "1")).single().startsWith("nope: no such field"))
        assertEquals(emptyList(), stateMismatches(s, mapOf(WHOLE_STATE to "S(busy=true, page=P(n=2))")))
    }

    @Test
    fun waitsUntilTheStateMatches() {
        val states = ArrayDeque(listOf("S(busy=true)", "S(busy=true)", "S(busy=false)"))
        var sleeps = 0
        val found = waitForState(mapOf("busy" to "false"), timeoutMs = 10_000, sleep = { sleeps++ }) { state(states.removeFirst()) }
        assertEquals("S(busy=false)", found["state"])
        assertEquals(2, sleeps)
    }

    @Test
    fun waitsForAViewModelThatIsNotAliveYet() {
        var calls = 0
        val found = waitForState(mapOf("busy" to "false"), timeoutMs = 10_000, sleep = {}) {
            if (calls++ == 0) throw ProbeException("No ViewModel named HomeViewModel") else state("S(busy=false)")
        }
        assertEquals("HomeViewModel#1", found["id"])
    }

    @Test
    fun failsAfterTheTimeoutWithWhatStillDiffers() {
        val e = assertFailsWith<ProbeException> {
            waitForState(mapOf("busy" to "false"), timeoutMs = 0, sleep = {}) { state("S(busy=true)") }
        }
        assertEquals("After 0 ms, HomeViewModel#1: busy is true, not false", e.message)
    }
}
