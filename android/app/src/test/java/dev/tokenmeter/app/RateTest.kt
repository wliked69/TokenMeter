package dev.tokenmeter.app

import dev.tokenmeter.app.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

/** The same event times and reference answers are tested in tests/CoreChecks.cs. */
class RateTest {
    private fun meter(api: Api = Api.Chat) = Meter(Meta(1, 1, 1, 1, 51200, api, "example.invalid", "demo", false))
    private fun chunk(text: String, count: Int? = null): String {
        val usage = count?.let { ",\"usage\":{\"completion_tokens\":$it}" }.orEmpty()
        return "data: {\"choices\":[{\"delta\":{\"content\":\"$text\"}}]$usage}\n\n"
    }
    private fun end(count: Int) = "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":69,\"completion_tokens\":$count}}\n\ndata: [DONE]\n\n"
    private fun replay(vararg packets: Pair<Double, String>, finish: Double = 500.0, total: Int = 51): Report {
        val m = meter()
        val decoder = StreamDecoder(Api.Chat, m)
        for ((time, data) in packets) decoder.feed(data, time)
        decoder.feed(end(total), finish)
        decoder.finish(finish)
        return m.snapshot(Phase.SUCCESS, endAt = finish)
    }
    private fun burst() = replay(
        35154.0 to chunk("甲".repeat(400))+chunk("乙".repeat(350)),
        36847.32 to chunk("丙".repeat(961)), finish = 37060.0, total = 1261
    )
    private fun steady() = replay(100.0 to chunk("甲乙"), 200.0 to chunk("甲乙"),
        300.0 to chunk("甲乙"), 400.0 to chunk("甲乙"))

    @Test fun twoLargeDeliveriesRetainEndToEndOnly() {
        val r = burst()
        assertTrue(r.ok && r.showOverall)
        assertEquals(35154.0, r.first)
        assertEquals(36847.32, r.last)
        assertEquals(69, r.input)
        assertEquals(1261, r.output)
        assertEquals(1711, r.chars)
        assertEquals(2, r.sample.batches)
        assertEquals(750, r.sample.firstChars)
        assertEquals(961, r.sample.maxChars)
        assertEquals("34.0", r.fullRate)
        assertEquals("集中返回", r.status)
        assertTrue(r.note.contains("750"))
        assertNull(r.speed)
    }

    @Test fun subtractActualFirstCount() {
        val r = replay(100.0 to chunk("甲乙",10), 200.0 to chunk("丙丁",19),
            300.0 to chunk("戊己",33), 400.0 to chunk("庚辛",40))
        assertEquals(10, r.sample.firstTokens)
        assertEquals(41 / .3, r.speed!!, .00001)
        assertEquals("用量差", r.sample.basis)
        assertFalse(r.sample.estimated)
        assertEquals(102.0, r.overall)
    }

    @Test fun estimatedRateDoesNotMakeUsageEstimated() {
        val r = steady()
        assertTrue(r.sample.estimated && !r.estimated && !r.countEstimated)
        assertEquals("≈127.5", r.rate)
        assertEquals("51",r.outputText)
        val mixed = replay(100.0 to chunk("test"), 200.0 to chunk("草"),
            300.0 to chunk("🍀"), 400.0 to chunk("文"))
        assertEquals(r.speed, mixed.speed)
        assertEquals(7, mixed.chars)
        assertEquals(4, mixed.sample.maxChars)
    }

    @Test fun readBoundariesCannotLeakStaleTokenCount() {
        val r = replay(100.0 to chunk("甲",3), 106.0 to chunk("乙"), 206.0 to chunk("甲乙"),
            306.0 to chunk("甲乙"), 406.0 to chunk("甲乙"), finish = 580.0)
        assertEquals(100.0,r.first)
        assertEquals(106.0,r.sample.firstEnd)
        assertEquals(4,r.sample.batches)
        assertNull(r.sample.firstTokens)
        assertEquals("≈127.5",r.rate)
    }

    @Test fun finalDetailsDisclosePreviouslyHiddenReasoning() {
        val m=meter()
        val d=StreamDecoder(Api.Chat,m)
        d.feed(chunk("甲乙",6),100.0)
        repeat(3) { d.feed(chunk("甲乙"),200.0+it*100) }
        d.feed("data: {\"usage\":{\"completion_tokens\":60,\"completion_tokens_details\":{\"reasoning_tokens\":9}}}\n\ndata: [DONE]\n\n",500.0)
        d.finish(500.0)
        val r=m.snapshot(Phase.SUCCESS,endAt=500.0)
        assertNull(r.sample.firstTokens)
        assertEquals(51,r.answer)
        assertTrue(!r.estimated && r.sample.estimated)
        assertEquals(127.5,r.speed)
    }

    @Test fun noUsageUsesOnlyPostFirstTextForRate() {
        val m=meter()
        repeat(4){ m.accept("甲乙",100.0+it*100) }
        val r=m.snapshot(Phase.SUCCESS,endAt=500.0)
        assertTrue(r.countEstimated && r.estimated && r.sample.estimated)
        assertEquals(20.0,r.speed)
        assertEquals(16.0,r.overall)
    }

    @Test fun dominantEarlyOrLateBatchIsNotAModelRate() {
        val a = replay(100.0 to chunk("前".repeat(750)), 200.0 to chunk("中".repeat(320)),
            300.0 to chunk("中".repeat(320)), 400.0 to chunk("中".repeat(320)), 500.0 to chunk("尾"))
        val b = replay(100.0 to chunk("甲乙"), 200.0 to chunk("甲乙"), 300.0 to chunk("甲乙"),
            400.0 to chunk("甲乙"), 500.0 to chunk("尾".repeat(96)))
        for (r in listOf(a,b)) {
            assertEquals(5, r.sample.batches)
            assertEquals("集中返回",r.status)
            assertNull(r.speed)
        }
    }

    @Test fun notEnoughTime() {
        val m = meter()
        repeat(5) { m.accept("甲", 100.0 + it * 10) }
        val r = m.snapshot(Phase.SUCCESS, endAt = 150.0)
        assertEquals(5,r.sample.batches)
        assertEquals("时间短",r.status)
        assertNull(r.speed)
    }

    @Test fun longWaitAndGenuineContinuousStream() {
        val m = meter()
        repeat(51) { m.accept("字", 35154.0 + it * 10) }
        m.output = 51
        val r = m.snapshot(Phase.SUCCESS, endAt = 36000.0)
        assertEquals(100.0, r.speed)
        assertEquals(35154.0, r.first)
        assertEquals(51, r.sample.batches)
        assertTrue(r.overall!! < 2.0)
        assertNull(m.snapshot(Phase.FAILED, "interrupted").speed)
        assertNull(m.snapshot(Phase.CANCELED).overall)
    }

    @Test fun nativeGeminiCountsExcludeThinking() {
        val m = meter(Api.Gemini)
        val d = StreamDecoder(Api.Gemini, m)
        fun frame(extra: String) = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"字\"}]},\"finishReason\":\"STOP\"}]$extra}\n\n"
        d.feed(frame(",\"usageMetadata\":{\"candidatesTokenCount\":3,\"thoughtsTokenCount\":2}"), 100.0)
        d.feed(frame(""), 200.0)
        d.feed(frame(""), 300.0)
        d.feed(frame(",\"usageMetadata\":{\"candidatesTokenCount\":15,\"thoughtsTokenCount\":9}"), 400.0)
        d.finish(450.0)
        val r = m.snapshot(Phase.SUCCESS, endAt = 450.0)
        assertEquals(3,r.sample.firstTokens)
        assertEquals(15,r.answer)
        assertEquals(24,r.output)
        assertEquals(40.0,r.speed)
        assertFalse(r.sample.estimated)
    }

    @Test fun batchAndCsvNeverSubstituteOverallForGeneration() {
        val bad = burst()
        val good = steady()
        val rows = listOf(bad, good)
        val s = Summary.from(1,2,rows,40000.0)
        assertEquals(1,s.valid)
        assertEquals(2,s.success)
        assertEquals(127.5,s.mean)
        assertEquals(1312/40.0,s.throughput)
        assertTrue(s.estimated)
        assertNull(Summary.from(1,1,listOf(bad),40000.0).mean)
        val out = ByteArrayOutputStream()
        Csv.write(out,rows)
        val lines = out.toString("UTF-8").lines()
        assertEquals(34,lines.first().split(',').size)
        assertEquals("", lines[1].split(',')[15])
        assertEquals("34.026", lines[1].split(',')[16])
        assertTrue(lines[1].contains(",2,750,961,35154.000,,,\"集中返回\","))
        assertTrue(lines[2].contains("\"正文占比\""))
    }
}
