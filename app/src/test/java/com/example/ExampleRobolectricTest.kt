package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.AgentBrain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("A.S.U", appName)
    }

    @Test
    fun customEndpoint_extractsMessageAcrossNullMultipartSseAndResponsesFormats() {
        // JSON null content should NOT become literal "null"; fallback to reasoning_content
        val reasoningOnly = """
            {"choices":[{"message":{"role":"assistant","content":null,"reasoning_content":"OK siap"}}]}
        """.trimIndent()
        assertEquals("OK siap", AgentBrain.extractAssistantMessageFromRaw(reasoningOnly))

        // Multipart JSONArray content
        val multipart = """
            {"choices":[{"message":{"role":"assistant","content":[{"type":"text","text":"Halo"},{"type":"output_text","text":"Bos"}]}}]}
        """.trimIndent()
        assertEquals("Halo\nBos", AgentBrain.extractAssistantMessageFromRaw(multipart))

        // SSE stream fallback when proxy ignores stream=false
        val sse = """
            data: {"choices":[{"delta":{"content":"Siap "}}]}
            data: {"choices":[{"delta":{"content":"Bos!"}}]}
            data: [DONE]
        """.trimIndent()
        assertEquals("Siap Bos!", AgentBrain.extractAssistantMessageFromRaw(sse))

        // OpenAI /responses format
        val responsesApi = """
            {"output":[{"type":"message","content":[{"type":"output_text","text":"Terhubung ke responses API"}]}]}
        """.trimIndent()
        assertEquals("Terhubung ke responses API", AgentBrain.extractAssistantMessageFromRaw(responsesApi))

        // HTTP 200 JSON containing explicit error object must throw descriptive message
        val okWithError = """{"error":{"message":"Insufficient credits","code":402}}"""
        val err = runCatching { AgentBrain.extractAssistantMessageFromRaw(okWithError) }.exceptionOrNull()
        assertTrue(err is IllegalStateException)
        assertTrue(err?.message?.contains("Insufficient credits") == true)
    }
}
