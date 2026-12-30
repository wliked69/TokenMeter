package dev.tokenmeter.app

import dev.tokenmeter.app.core.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class ProtocolTest {
    private val form = Form(address = "https://example.invalid/prefix/v1", model = "demo-123", secret = "example-key")
    private val a = "data: {\"choices\":[{\"delta\":{\"content\":\"甲乙\"}}]}\r\n\r\n"
    private val b = "data: {\"choices\":[{\"delta\":{\"content\":\"丙丁戊\"}}]}\n\n"
    private val end = "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":51}}\n\ndata: [DONE]\n\n"
    private fun events(api: Api, vararg frames: String): Report {
        val m = Meter(Meta(form.copy(api = api).validate(),1,1,1))
        val d = StreamDecoder(api, m)
        for ((i, frame) in frames.withIndex()) d.feed(frame, (i + 1) * 100.0)
        d.finish(frames.size * 100.0)
        return m.snapshot(Phase.SUCCESS, endAt = frames.size * 100.0)
    }

    @Test fun baseUrlAndFullPath() {
        for (s in listOf("https://example.invalid/prefix/v1", "https://example.invalid/prefix/v1/chat/completions/")) {
            val f = form.copy(address = s)
            assertEquals("/prefix/v1/chat/completions", f.validate().url.encodedPath)
            assertEquals("/prefix/v1/models", f.validate(true).url.encodedPath)
        }
        assertEquals("/v1/chat/completions", form.copy(address = "https://example.invalid").validate().url.encodedPath)
        val gem = Form(api = Api.Gemini, model = "models/test").validate()
        assertTrue(gem.url.toString().endsWith("/v1beta/models/test:streamGenerateContent?alt=sse"))
        assertEquals("/v1beta/models", Form(api = Api.Gemini, address = gem.url.toString()).validate(true).url.encodedPath)
    }

    @Test fun safeInput() {
        for (s in listOf("https://a.example/v1?key=123", "https://user:key@a.example/v1", "https://a.example/v1/messages",
            "file:///sdcard/f", "https://abc .example", "https://abc.example/#z")) {
            assertThrows(IllegalArgumentException::class.java) { form.copy(address = s).validate() }
        }
        for (invalid in listOf(form.copy(secret = "bad\nKey"), form.copy(model = ""), form.copy(count = "0"),
            form.copy(parallel = "3"), form.copy(prompt = ""), form.copy(limit = "3"), form.copy(timeout = "0"))) {
            assertThrows(IllegalArgumentException::class.java) { invalid.validate() }
        }
        assertNotNull(form.copy(count = "11").validate().warning)
        assertNotNull(form.copy(address = "http://192.168.1.1").validate().warning)
        assertNull(form.copy(address = "http://127.0.0.1:9000").validate().warning)
    }

    @Test fun requestFields() {
        fun body(f: Form): String = Buffer().apply { f.validate().request().body!!.writeTo(this) }.readUtf8()
        assertTrue(body(form).contains("\"max_tokens\":512"))
        assertTrue(body(form).contains("include_usage"))
        assertFalse(body(form.copy(requestUsage = false)).contains("stream_options"))
        assertTrue(body(form.copy(cap = Cap.MODERN)).contains("max_completion_tokens"))
        assertTrue(body(form.copy(api = Api.Responses)).contains("\"store\":false"))
        assertTrue(body(form.copy(api = Api.Gemini)).contains("\"maxOutputTokens\":512"))
        assertFalse(body(form).contains(form.secret))
        assertEquals("Bearer example-key",form.validate().request().header("Authorization"))
        assertEquals("example-key",form.copy(api=Api.Gemini).validate().request().header("x-goog-api-key"))
        assertEquals("example-key",form.copy(api=Api.Claude).validate().request().header("x-api-key"))
    }

    @Test fun windowsReferenceMetrics() {
        val r = events(Api.Chat,": ping\n\n","data: {\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":\"\"}}]}\n\n",a,b,end)
        assertEquals(300.0, r.first)
        assertEquals(400.0, r.last)
        assertEquals(500.0, r.elapsed, .0001)
        assertNull(r.speed)
        assertTrue(r.showOverall)
        assertEquals(102.0, r.overall)
        assertEquals(7,r.input)
        assertEquals(51,r.output)
        assertFalse(r.estimated)
        assertEquals("甲乙丙丁戊",r.preview)
        assertEquals(5,r.chars)
        assertEquals(2,r.points.size)
    }

    @Test fun splitReasoningFromText() {
        val r = events(Api.Chat,"data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"think\"}}]}\n\n",a,b,
            "data: {\"choices\":[],\"usage\":{\"completion_tokens\":40,\"completion_tokens_details\":{\"reasoning_tokens\":29}}}\n\ndata: [DONE]\n\n")
        assertEquals(100.0, r.firstAny)
        assertEquals(200.0, r.first)
        assertEquals(11,r.answer)
        assertEquals(40,r.output)
        assertNull(r.speed)
        assertFalse(r.estimated)
        val unknown = events(Api.Chat,"data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"think\"}}]}\n\n",a,b,end)
        assertTrue(unknown.estimated)
        assertFalse(unknown.countEstimated)
        assertEquals(5,unknown.answer)
    }

    @Test fun estimatesAndInsufficientEvidence() {
        val r = events(Api.Chat,a,b,"data: [DONE]\n\n")
        assertTrue(r.estimated && r.countEstimated)
        assertNull(r.speed)
        assertEquals(5,r.output)
        val merged = events(Api.Chat,a+b,end)
        assertNull(merged.speed)
        assertNotNull(merged.overall)
        val json = events(Api.Chat,"{\n\"choices\":[{\"message\":{\"content\":\"all\"}}],\"usage\":{\"completion_tokens\":7}}")
        assertTrue(json.nonStream)
        assertNull(json.first)
        assertNull(json.speed)
        assertEquals(70.0,json.overall)
    }

    @Test fun responsesOnce() {
        val r = events(Api.Responses, "event: response.created\ndata: {}\n\n",
            "event: response.output_text.delta\ndata: {\"delta\":\"hello\"}\n\n",
            "data: {\"type\":\"response.output_text.delta\",\"delta\":\" world\"}\n\n",
            "data: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":5,\"output_tokens\":12,\"output_tokens_details\":{\"reasoning_tokens\":10}},\"output\":[{\"type\":\"message\",\"content\":[{\"text\":\"hello world\"}]}]}}\n\n")
        assertEquals("hello world",r.preview)
        assertEquals(2,r.answer)
        assertNull(r.speed)
        assertEquals(5,r.input)
        assertEquals(200.0,r.first)
    }

    @Test fun cumulativeClaude() {
        val r = events(Api.Claude,"event: message_start\ndata: {\"message\":{\"usage\":{\"input_tokens\":5,\"cache_read_input_tokens\":10,\"output_tokens\":1}}}\n\n",
            "event: content_block_delta\ndata: {\"delta\":{\"text\":\"甲\"}}\n\n",
            "event: content_block_delta\ndata: {\"delta\":{\"text\":\"乙\"}}\n\n",
            "event: message_delta\ndata: {\"usage\":{\"output_tokens\":8}}\n\nevent: message_stop\ndata: {}\n\n")
        assertEquals(15,r.input)
        assertEquals(8,r.output)
        assertNull(r.speed)
        assertEquals(200.0,r.first)
    }

    @Test fun geminiCandidates() {
        val r = events(Api.Gemini,"data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"甲\"}]}}]}\n\n",
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"乙\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":4,\"candidatesTokenCount\":6,\"thoughtsTokenCount\":7}}\n\n")
        assertEquals(4,r.input)
        assertEquals(13,r.output)
        assertEquals(6,r.answer)
        assertNull(r.speed)
    }

    @Test fun emptyAndBrokenStreams() {
        listOf(a+b,a+"data: {\"error\":{\"message\":\"bad\"}}\n\n","data: [DONE]\n\n","data: {broken}\n\n","<html>bad</html>").forEach {
            assertThrows(RequestFailure::class.java) { events(Api.Chat,it) }
        }
    }

    @Test fun unicodePreviewAndBoundedTrace() {
        val m = Meter(Meta(form.validate(),1,1,1))
        repeat(3500) { m.accept("🍀草", it.toDouble()) }
        val r = m.snapshot(Phase.SUCCESS, endAt = 3600.0)
        assertEquals(7000, r.chars)
        assertEquals(7000, r.output)
        assertTrue(r.preview.contains("仅预览"))
        assertTrue(r.points.size <= 1024)
        assertEquals(350,r.sample.batches)
        assertEquals(20,r.sample.firstChars)
        assertEquals(2000.0,r.speed!!,.001)
        assertEquals(0.0, r.points.first().ms, .01)
        assertEquals(7000, r.points.last().chars)
    }

    @Test fun aggregateAndSafeExport() {
        val r = events(Api.Chat,a,a,a,a,end)
        val invalid = r.copy(meta = r.meta.copy(model = " =SUM(A1,B1)"), error = "bad example-key", phase = Phase.FAILED)
        val merged = events(Api.Chat,a+b,end)
        val s = Summary.from(3,3,listOf(r,invalid,merged),2000.0)
        assertEquals(2,s.success)
        assertEquals(1,s.valid)
        assertEquals(127.5,s.mean)
        assertTrue(s.estimated)
        assertEquals(100.0,s.p95)
        assertEquals(51.0,s.throughput)
        val out = ByteArrayOutputStream()
        Csv.write(out, listOf(r, invalid))
        val csv = out.toString("UTF-8")
        assertTrue(csv.startsWith("\uFEFF编号"))
        assertTrue(csv.contains("\"' =SUM(A1,B1)\""))
        assertFalse(csv.contains(form.secret) || csv.contains(form.prompt) || csv.contains(r.preview))
        assertFalse(friendly(RequestFailure("bad example-key"), form.secret).contains(form.secret))
    }
}
