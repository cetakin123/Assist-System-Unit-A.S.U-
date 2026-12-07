package com.example

import com.example.core.AgentToolCall
import com.example.core.ExecutionSafetyMode
import com.example.core.ScreenAwarenessTracker
import com.example.core.ScreenPerceptionHelper
import com.example.core.SensitiveActionGuard
import com.example.core.TurnTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Memastikan ketukan dengan nomor elemen ("#n" / index) tetap diperiksa oleh SensitiveActionGuard,
 * dan format snapshot bernomor tetap dikenali parser lama.
 */
class ElementRefGuardTest {

    private val snapshot = """
        Package aktif: com.shop.app | Layar: 1080x2400 px
        - [1] [TextView] text="Keranjang" pos=(540,120)
        - [2] [Button] text="Bayar Sekarang" id=btn_pay pos=(540,2200) [click]
        - [3] [Button] text="Tambah ke wishlist" id=format_toolbar pos=(540,1800) [click]
    """.trimIndent()

    @Test
    fun tapByHashRef_onPaymentButton_requiresConfirmation() {
        val call = AgentToolCall("tap_node", mapOf("query" to "#2"))
        val res = SensitiveActionGuard.inspectToolCall(call, snapshot, ExecutionSafetyMode.ASK_MODE, TurnTrigger.USER_TEXT)
        assertTrue(res.requiresConfirmation)
        assertEquals("FINANCIAL", res.category)
    }

    @Test
    fun tapByIndexArg_onPaymentButton_requiresConfirmation() {
        val call = AgentToolCall("tap_node", mapOf("index" to "2"))
        val res = SensitiveActionGuard.inspectToolCall(call, snapshot, ExecutionSafetyMode.ASK_MODE, TurnTrigger.USER_TEXT)
        assertTrue(res.requiresConfirmation)
    }

    @Test
    fun tapByRef_onSafeButton_doesNotTriggerFromViewId() {
        // id=format_toolbar tidak boleh memicu kata kunci destruktif "format".
        val call = AgentToolCall("tap_node", mapOf("query" to "#3"))
        val res = SensitiveActionGuard.inspectToolCall(call, snapshot, ExecutionSafetyMode.ASK_MODE, TurnTrigger.USER_TEXT)
        assertFalse(res.requiresConfirmation)
    }

    @Test
    fun numberedSnapshot_stillParsedByExistingHelpers() {
        assertEquals(3, ScreenPerceptionHelper.countInteractiveLines(snapshot))
        assertEquals("com.shop.app", ScreenAwarenessTracker.extractActivePackage(snapshot))
    }
}
