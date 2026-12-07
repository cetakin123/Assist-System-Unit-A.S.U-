package com.example

import com.example.core.AgentToolCall
import com.example.core.ScreenProbe
import com.example.core.StepCondition
import com.example.core.StepConditions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Syarat tunggu per aksi (konsep do_steps dari Mika). Waktu disimulasikan, tes berjalan instan. */
class StepConditionsTest {

    private class FakeScreen : ScreenProbe {
        var now = 0L
        val texts = mutableSetOf<String>()
        var pkg = "com.android.launcher"
        val events = mutableListOf<Pair<Long, () -> Unit>>()
        private fun tick() {
            events.filter { it.first <= now }.forEach { it.second() }
            events.removeAll { it.first <= now }
        }
        override fun containsText(query: String): Boolean {
            tick(); return texts.any { it.lowercase().contains(query.lowercase()) }
        }
        override fun activePackage(): String { tick(); return pkg }
        override suspend fun awaitStable(maxWaitMs: Long) { now += 300 }
        override suspend fun pause(ms: Long) { now += ms }
    }

    @Test
    fun parse_and_strip() {
        assertNull(StepConditions.parse(mapOf("query" to "#3")))
        val c = StepConditions.parse(mapOf("expect" to "Chat|Chats", "timeout_s" to "3"))!!
        assertEquals(listOf("Chat", "Chats"), c.expect)
        assertEquals(3000L, c.timeoutMs)
        assertEquals(20_000L, StepConditions.parse(mapOf("expect" to "x", "timeout_s" to "99"))!!.timeoutMs)
        val stripped = StepConditions.strip(AgentToolCall("tap_node", mapOf("query" to "A", "expect" to "B")))
        assertEquals(mapOf("query" to "A"), stripped.arguments)
    }

    @Test
    fun waits_until_text_and_app_appear() = runBlocking {
        val s = FakeScreen()
        s.events += 1200L to { s.texts += "Chats"; s.pkg = "com.whatsapp" }
        val out = StepConditions.await(StepCondition(expect = listOf("Chat"), expectApp = "whatsapp"), s) { s.now }
        assertTrue(out.met)
        assertTrue(out.waitedMs in 1200..1500)
    }

    @Test
    fun times_out_when_text_never_appears() = runBlocking {
        val s = FakeScreen()
        val out = StepConditions.await(StepCondition(expect = listOf("Kirim"), timeoutMs = 3000), s) { s.now }
        assertFalse(out.met)
        assertTrue(out.waitedMs in 3000..3300)
    }

    @Test
    fun expect_gone_waits_for_loading_to_disappear() = runBlocking {
        val s = FakeScreen()
        s.texts += "Memuat..."
        s.events += 2000L to { s.texts.remove("Memuat...") }
        assertTrue(StepConditions.await(StepCondition(expectGone = listOf("Memuat")), s) { s.now }.met)
    }
}
