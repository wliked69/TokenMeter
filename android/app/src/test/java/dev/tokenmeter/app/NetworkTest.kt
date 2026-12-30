package dev.tokenmeter.app

import dev.tokenmeter.app.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class NetworkTest {
    private val text = "data: {\"choices\":[{\"delta\":{\"content\":\"甲乙\"}}]}\n\n"
    private val tail = "data: {\"choices\":[{\"delta\":{\"content\":\"丙丁\"}}]}\n\ndata: {\"choices\":[],\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":51}}\n\ndata: [DONE]\n\n"
    private fun local(server: MockWebServer, api: Api = Api.Chat) = Form(
        api = api, address = server.url("/v1").toString(), model = "local-only", secret = "fake-local-token")
    private fun response(body: String) = MockResponse().addHeader("Content-Type","text/event-stream").setBody(body)
    private suspend fun runOne(form: Form): Report {
        val spec = form.validate()
        return Client().run(spec, Meter(Meta(spec, 1, 1, 1)))
    }
    private fun withServer(block: suspend CoroutineScope.(MockWebServer) -> Unit) {
        MockWebServer().use { server ->
            server.start()
            runBlocking { withTimeout(17000) { block(server) } }
        }
    }

    @Test fun lowEffortOnceEvenOnEmptyReply() = withServer { server ->
        server.enqueue(response("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}],\"usage\":{\"prompt_tokens\":69,\"completion_tokens\":0}}\n\ndata: [DONE]\n\n"))
        val r = runOne(local(server).copy(model = "gemini-4-hydrogen", limit = "5120"))
        assertEquals(1, server.requestCount)
        val body = parseObj(server.takeRequest().body.readUtf8())
        assertEquals("low", body.str("reasoning_effort"))
        assertEquals(5120, body.num("max_tokens"))
        assertEquals("0", r.outputText)
        assertTrue(r.error!!.contains("LENGTH"))
        assertFalse(r.ok)
    }

    @Test fun timingAndBody() = withServer { server ->
        val bytes = Buffer().writeUtf8(text).size
        server.enqueue(response(text.repeat(10)+tail).throttleBody(bytes, 46, TimeUnit.MILLISECONDS)
            .setBodyDelay(130, TimeUnit.MILLISECONDS))
        val r = runOne(local(server))
        assertTrue(r.error ?: "request", r.ok)
        assertTrue(r.first!! >= 110.0)
        assertTrue(r.speed!! in 72.0..115.0)
        assertTrue(r.sample.estimated)
        assertEquals("甲乙".repeat(10)+"丙丁",r.preview)
        assertEquals(51,r.output)
        val req = server.takeRequest()
        assertEquals("/v1/chat/completions",req.path)
        assertEquals("Bearer fake-local-token",req.getHeader("Authorization"))
        val json = req.body.readUtf8()
        assertTrue(json.contains("\"include_usage\":true") && json.contains(DEFAULT_PROMPT))
    }

    @Test fun clumpedHttpKeepsOnlyOverall() = withServer { server ->
        val first = "data: {\"choices\":[{\"delta\":{\"content\":\""+"甲".repeat(750)+"\"}}]}\n\n"
        val rest = "data: {\"choices\":[{\"delta\":{\"content\":\""+"乙".repeat(961)+"\"}}]}\n\n"
        val usage = "data: {\"choices\":[],\"usage\":{\"completion_tokens\":1261}}\n\ndata: [DONE]\n\n"
        server.enqueue(response(first+rest+usage).throttleBody(Buffer().writeUtf8(first).size, 135, TimeUnit.MILLISECONDS))
        val r = runOne(local(server))
        assertTrue(r.ok && r.showOverall && r.sample.batches <= 2)
        assertEquals(1711,r.chars)
        assertEquals(1261,r.output)
        assertNull(r.speed)
        assertNotNull(r.overall)
    }

    @Test fun nativeProtocols() = withServer { server ->
        server.enqueue(response("event: response.output_text.delta\ndata: {\"delta\":\"ok\"}\n\ndata: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"output_tokens\":5}}}\n\n"))
        assertEquals(5,runOne(local(server,Api.Responses)).output)
        val resp = server.takeRequest()
        assertEquals("/v1/responses",resp.path)
        assertTrue(resp.body.readUtf8().contains("\"store\":false"))
        server.enqueue(response("event: content_block_delta\ndata: {\"delta\":{\"text\":\"ok\"}}\n\nevent: message_stop\ndata: {}\n\n"))
        assertTrue(runOne(local(server,Api.Claude)).ok)
        val claude = server.takeRequest()
        assertEquals("fake-local-token",claude.getHeader("x-api-key"))
        assertEquals("2023-06-01",claude.getHeader("anthropic-version"))
        server.enqueue(response("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"ok\"}]},\"finishReason\":\"STOP\"}]}\n\n"))
        assertTrue(runOne(local(server,Api.Gemini)).ok)
        val gem = server.takeRequest()
        assertEquals("fake-local-token",gem.getHeader("x-goog-api-key"))
        assertEquals("/v1/models/local-only:streamGenerateContent?alt=sse",gem.path)
    }

    @Test fun modelListAndFilter() = withServer { server ->
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"z"},{"id":"alpha"},{"id":"alpha"}]}"""))
        val client = Client()
        assertEquals(listOf("alpha","z"),client.models(local(server).copy(model = "").validate(list = true)))
        assertEquals("/v1/models",server.takeRequest().path)
        server.enqueue(MockResponse().setBody("""{"models":[{"name":"models/g","supportedGenerationMethods":["generateContent"]},{"name":"models/embed","supportedGenerationMethods":["embedContent"]}]}"""))
        assertEquals(listOf("g"),client.models(local(server,Api.Gemini).validate(list = true)))
    }

    @Test fun failSafely() = withServer { server ->
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"invalid fake-local-token"}}"""))
        val r = runOne(local(server))
        assertTrue(!r.ok && "401" in r.error!! && "fake-local-token" !in r.error!!)
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location",server.url("/unused").toString()))
        val redirect = runOne(local(server))
        assertTrue(!redirect.ok && "302" in redirect.error!!)
        assertEquals(2,server.requestCount)
        server.enqueue(response(text))
        assertFalse(runOne(local(server)).ok)
    }

    @Test fun formBoundaries() = withServer { server ->
        val s = Session(this)
        s.edit(local(server))
        s.edit(s.states.value.form.copy(address = server.url("/other").toString()))
        assertEquals("fake-local-token",s.states.value.form.secret)
        s.edit(s.states.value.form.copy(address = "https://example.invalid"))
        assertEquals("",s.states.value.form.secret)
        s.edit(local(server).copy(count = "20"))
        s.begin()
        assertNotNull(s.states.value.warning)
        s.answer(false)
        assertEquals(0,server.requestCount)
    }

    @Test fun batchCountsAndPeakConcurrency() = withServer { server ->
        val simultaneous = AtomicInteger(0)
        val peak = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cur = simultaneous.incrementAndGet()
                peak.updateAndGet { old -> maxOf(old, cur) }
                Thread.sleep(145)
                simultaneous.decrementAndGet()
                return response(text+tail)
            }
        }
        val s = Session(this)
        s.edit(local(server).copy(count = "5", parallel = "2"))
        s.begin()
        val state = s.states.first { !it.busy && it.history.size == 5 }
        assertEquals(5,server.requestCount)
        assertEquals(2,peak.get())
        assertEquals(5,state.summary?.success)
        assertTrue(state.summary?.throughput!! > 0)
        assertEquals(5,state.history.map { it.meta.id }.distinct().size)
        s.pin(1)
        assertEquals(1,s.states.value.current?.meta?.id)
        s.clear()
        assertTrue(s.states.value.history.isEmpty())
    }

    @Test fun cancelWhileStreamingAndStopQueue() = withServer { server ->
        repeat(2) { server.enqueue(response(text+tail).throttleBody(Buffer().writeUtf8(text).size, 1500, TimeUnit.MILLISECONDS)) }
        val s = Session(this)
        s.edit(local(server).copy(count = "8", parallel = "2"))
        s.begin()
        s.states.first { it.live?.chars == 2 && server.requestCount == 2 }
        s.stop()
        val stopped = withTimeout(1000) { s.states.first { !it.busy } }
        assertEquals(2,server.requestCount)
        assertEquals(2,stopped.history.size)
        assertTrue(stopped.history.all { it.phase == Phase.CANCELED && it.speed == null })
        assertEquals(0,stopped.summary?.success)
    }

    @Test fun deadlineIncludesBody() = withServer { server ->
        val body = text + (": ping\n\n".repeat(50)) + tail
        server.enqueue(response(body).throttleBody(12, 270, TimeUnit.MILLISECONDS))
        val started = System.nanoTime()
        val r = runOne(local(server).copy(timeout = "5"))
        val elapsed = (System.nanoTime() - started) / 1e9
        assertFalse(r.ok)
        assertTrue(r.error, r.error!!.contains("超时"))
        assertTrue(elapsed in 4.0..8.0)
    }

    @Test fun demoUsesNoNetwork() = withServer { server ->
        val s = Session(this)
        s.edit(local(server))
        s.begin(demo = true)
        val done = s.states.first { it.history.isNotEmpty() && !it.busy }
        val r = done.history.single()
        assertTrue(r.ok && r.meta.demo && r.output == 128 && r.speed!! > 0)
        assertEquals(0,server.requestCount)
    }
}
