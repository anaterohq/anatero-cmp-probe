package com.anatero.cmp.probe.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ViewModelsTest {

    private data class Content(val data: List<String>, val refreshing: Boolean = false)
    private data class HomeUiState(val projects: Content, val query: String = "")

    @Test
    fun diffsNestedFieldsByPath() {
        val old = HomeUiState(Content(listOf("a")), query = "x, y=1").toString()
        val new = HomeUiState(Content(listOf("a", "b"), refreshing = true), query = "x, y=1").toString()
        assertEquals(
            mapOf(
                "projects.data" to mapOf("from" to "[a]", "to" to "[a, b]"),
                "projects.refreshing" to mapOf("from" to "false", "to" to "true"),
            ),
            stateDiff(old, new),
        )
    }

    @Test
    fun aFieldThatBecomesAnObjectIsOneChange() {
        assertEquals(
            mapOf("error" to mapOf("from" to "null", "to" to "Unreachable(server=x)")),
            stateDiff("S(error=null, busy=false)", "S(error=Unreachable(server=x), busy=false)"),
        )
    }

    @Test
    fun diffsAValueThatIsNotADataClassWhole() {
        assertEquals(mapOf("value" to mapOf("from" to "1", "to" to "2")), stateDiff("1", "2"))
    }

    @Test
    fun namesEachInstanceAndTracesInOrder() {
        val r = ViewModelRecorder()
        val home = Any()
        val task = Any()
        r.created(home, "HomeViewModel", "HomeUiState(count=0)", 1)
        r.screen("Home", "#/", 2)
        r.loadStarted(home, 3)
        r.state(home, "HomeUiState(count=0)", "HomeUiState(count=1)", 4)
        r.created(task, "HomeViewModel", "HomeUiState(count=0)", 5)
        r.loadStopped(home, cancelled = false, failure = "IOException: offline", atMillis = 6)
        r.cleared(task, 7)

        assertEquals(listOf("HomeViewModel#1"), r.viewModels().map { it["id"] })
        val entries = r.trace()["entries"] as List<Map<String, Any?>>
        assertEquals((0L..6L).toList(), entries.map { it["seq"] })
        assertEquals(listOf("created", "screen", "loadStarted", "state", "created", "loadFailed", "cleared"), entries.map { it["kind"] })
        assertEquals(mapOf("count" to mapOf("from" to "0", "to" to "1")), entries[3]["changes"])
        assertEquals("HomeViewModel#2", entries[4]["viewModel"])
        assertEquals("failed: IOException: offline", entries[5]["detail"])
    }

    @Test
    fun traceAfterASeqAndForOneViewModel() {
        val r = ViewModelRecorder()
        val a = Any()
        val b = Any()
        r.created(a, "AViewModel", "1", 0)
        r.created(b, "BViewModel", "1", 0)
        r.state(a, "1", "2", 0)
        val all = r.trace()
        assertEquals(2L, all["next"])
        assertEquals(listOf(2L), (r.trace(since = 1)["entries"] as List<Map<String, Any?>>).map { it["seq"] })
        assertEquals(listOf(0L, 2L), (r.trace(which = "AViewModel")["entries"] as List<Map<String, Any?>>).map { it["seq"] })
    }

    @Test
    fun stateOfPicksTheNewestOrByName() {
        val r = ViewModelRecorder()
        r.created(Any(), "AViewModel", "A(x=1)", 0)
        r.created(Any(), "BViewModel", "B(y=2)", 0)
        assertEquals("BViewModel#1", r.stateOf(null)["id"])
        assertEquals(mapOf("x" to "1"), r.stateOf("AViewModel")["fields"])
        assertFailsWith<ProbeException> { r.stateOf("CViewModel") }
    }

    @Test
    fun keepsTheLastEntriesOnly() {
        val r = ViewModelRecorder(capacity = 3)
        val a = Any()
        r.created(a, "A", "0", 0)
        (1..5).forEach { r.state(a, "${it - 1}", "$it", 0) }
        assertEquals(listOf(3L, 4L, 5L), (r.trace()["entries"] as List<Map<String, Any?>>).map { it["seq"] })
    }
}
