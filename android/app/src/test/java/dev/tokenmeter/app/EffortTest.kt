package dev.tokenmeter.app

import dev.tokenmeter.app.core.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class EffortTest {
    private val hydrogen = Form(address = Api.Gemini.base + "/openai", model = "models/gemini-4-hydrogen", limit = "5120")
    private fun Spec.body() = parseObj(Buffer().also { request().body!!.writeTo(it) }.readUtf8())

    @Test fun automaticGoogleChat() {
        val spec = hydrogen.validate()
        assertEquals("/v1beta/openai/chat/completions", spec.url.encodedPath)
        assertEquals("/v1beta/openai/models", hydrogen.validate(list = true).url.encodedPath)
        assertEquals(spec.url, hydrogen.copy(address = Api.Gemini.base).validate().url)
        val body = spec.body()
        assertEquals("gemini-4-hydrogen", body.str("model"))
        assertEquals("low", body.str("reasoning_effort"))
        assertEquals(5120, body.num("max_tokens"))
        val relay = hydrogen.copy(address = "https://example.invalid/v1", requestUsage = false).validate().body()
        assertEquals(hydrogen.model, relay.str("model"))
        assertFalse(relay.containsKey("stream_options"))
        assertEquals("low", relay.str("reasoning_effort"))
    }

    @Test fun nativeGemini() {
        val spec = hydrogen.switchTo(Api.Gemini).validate()
        assertEquals(Api.Gemini.base + "/models/gemini-4-hydrogen:streamGenerateContent?alt=sse", spec.url.toString())
        val config = spec.body().obj("generationConfig")
        assertEquals(5120, config.num("maxOutputTokens"))
        assertEquals("LOW", config.obj("thinkingConfig").str("thinkingLevel"))
        val flash = Form(Api.Gemini, model = "gemini-2.5-flash").validate().body().obj("generationConfig").obj("thinkingConfig")
        assertEquals(0, flash.num("thinkingBudget"))
        assertNull(flash?.get("thinkingLevel"))
    }

    @Test fun protocolAndModelSpecific() {
        assertEquals("minimal", Api.Chat.lowest("gpt-5-2025-08-07"))
        assertEquals("low", Api.Chat.lowest("o3-mini"))
        val body = Form(Api.Responses, model = "gpt-5.4").validate().body()
        assertEquals("none", body.obj("reasoning").str("effort"))
        assertFalse(body.containsKey("reasoning_effort"))
        assertFalse(Form(model = "unknown").validate().body().containsKey("reasoning_effort"))
        assertFalse(Form(Api.Claude, model = "gpt-5").validate().body().containsKey("reasoning_effort"))
        assertFalse(Form(Api.Gemini, model = "unknown").validate().body().obj("generationConfig")!!.containsKey("thinkingConfig"))
    }

    private fun replay(frame: String): Report {
        val meter = Meter(Meta(hydrogen.validate(), 1, 1, 1))
        val decoder = StreamDecoder(Api.Chat, meter)
        return try {
            decoder.feed("data: $frame\n\ndata: [DONE]\n\n", 24900.0)
            decoder.finish(24900.0)
            meter.snapshot(Phase.SUCCESS, endAt = 24900.0)
        } catch (e: RequestFailure) {
            meter.snapshot(Phase.FAILED, e.message, 24900.0)
        }
    }

    @Test fun distinguishMissingAndZeroOutput() {
        val frame = """{"choices":[{"delta":{},"finish_reason":"length"}],"usage":{"prompt_tokens":69,"completion_tokens":0}}"""
        val empty = replay(frame)
        assertEquals("low", empty.meta.effort)
        assertEquals(69, empty.input)
        assertEquals("0", empty.outputText)
        assertEquals("LENGTH", empty.reason)
        assertTrue(empty.error!!.contains("上限"))
        assertNull(empty.first)
        assertNull(empty.answer)
        assertNull(empty.speed)
        assertNull(empty.overall)
        val stop = replay(frame.replace("length", "stop"))
        assertTrue(stop.error!!.contains("Gemini 原生") && !stop.error.contains("上限"))
        assertTrue(replay(frame.replace("length", "content_filter")).error!!.contains("拦截"))
        assertEquals("OTHER", replay(frame.replace("length", "private-string")).reason)
        val missing = replay("""{"choices":[]}""")
        assertEquals("—", missing.outputText)
        assertTrue(missing.error!!.contains("未提供"))
    }

    @Test fun diverseChatParts() {
        val parts = replay("""{"choices":[{"delta":{"content":[{"type":"thinking","text":"hidden"},{"type":"text","text":{"value":"ok"}}]}}]}""")
        assertEquals("ok", parts.preview)
        val native = replay("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"hidden"},{"text":"ok"}]},"finishReason":"STOP"}],"usageMetadata":{"candidatesTokenCount":1,"thoughtsTokenCount":2}}""")
        assertEquals("ok", native.preview)
        assertEquals(3, native.output)
        assertEquals(1, native.answer)
        assertTrue(replay("""{"choices":[{"delta":{"reasoning_content":"hidden"}}]}""").error!!.contains("只检测到推理"))
        assertTrue(replay("""{"choices":[{"delta":{"tool_calls":[{}]}}]}""").error!!.contains("工具调用"))
    }
}
