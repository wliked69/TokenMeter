package dev.tokenmeter.app.core

import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil

fun Double?.format(digits: Int = 1, estimate: Boolean = false): String = this?.let {
    (if (estimate) "≈" else "") + String.format(Locale.US, "%.${digits}f", it)
} ?: "—"

data class Mark(val ms: Double, val chars: Int)

data class Meta(
    val id: Int, val batch: Int, val index: Int, val parallel: Int, val limit: Int,
    val api: Api, val host: String, val model: String, val demo: Boolean, val effort: String = ""
) {
    constructor(spec: Spec, id: Int, batch: Int, index: Int) : this(id, batch, index, spec.parallel,
        spec.limit, spec.api, spec.host, spec.model, spec.demo, spec.effort)
}

enum class Phase { LIVE, SUCCESS, FAILED, CANCELED }

data class Report(
    val meta: Meta, val started: Long, val phase: Phase, val elapsed: Double,
    val firstAny: Double?, val first: Double?, val last: Double?,
    val overall: Double?, val input: Int?, val output: Int?,
    val reasoning: Int?, val answer: Int?, val chars: Int, val estimated: Boolean,
    val countEstimated: Boolean, val nonStream: Boolean, val sawReasoning: Boolean,
    val preview: String, val points: List<Mark>, val reason: String, val error: String?,
    val sample: RateSample
) {
    val ok get() = phase == Phase.SUCCESS
    val speed get() = sample.rate
    val live get() = phase == Phase.LIVE
    val rate get() = speed.format(1, sample.estimated)
    val showOverall get() = ok && speed == null && overall != null
    val fullRate get() = overall.format(1, countEstimated)
    val delay get() = first.format(0)
    val seconds get() = (elapsed / 1000).format(2)
    val outputText get() = output?.let { (if (countEstimated) "≈" else "") + it } ?: "—"
    val status get() = when {
        phase == Phase.CANCELED -> "已停止"
        phase == Phase.FAILED -> "失败"
        live -> if (chars == 0) "等待首字" else "接收中"
        meta.demo -> "演示"
        nonStream -> "非流式"
        speed == null -> sample.basis
        sample.estimated -> "估算"
        else -> "完成"
    }
    val note get() = (if (ok && reason in limitCodes) "已达上限，正文可能截断。" else "") + when {
        phase == Phase.CANCELED -> "本次已停止，不计入统计。"
        error != null -> error
        meta.demo -> "离线模拟数据，不代表真实 API 性能。"
        live && chars == 0 -> if (sawReasoning) "已收到推理内容，等待正文…" else "正在等待首段正文…"
        live && speed == null -> "正在收集正文到达时间，${sample.detail}。"
        live -> "接收中，实时速度为估算值。"
        nonStream -> "接口一次性返回全文，只计算端到端速度。"
        speed == null -> when (sample.basis) {
            "集中返回" -> "正文集中返回"
            "时间短" -> "接收间隔过短"
            else -> "正文样本不足"
        } + "（${sample.detail}），仅显示端到端速度。"
        sample.estimated -> "${sample.detail}。生成速度按首批后的正文占比估算。"
        else -> "${sample.detail}。生成速度已扣除首批的 ${sample.firstTokens} 个 token。"
    }
}

data class RateSample(
    val batches: Int, val firstChars: Int, val maxChars: Int, val firstEnd: Double?,
    val firstTokens: Int?, val basis: String, val rate: Double? = null, val estimated: Boolean = false
) {
    val detail get() = "共 $batches 批，首批 $firstChars 字符"
}

private val limitCodes = setOf("LENGTH", "MAX_TOKENS", "MAX_OUTPUT_TOKENS")
private val blockCodes = setOf("SAFETY", "RECITATION", "CONTENT_FILTER", "PROHIBITED_CONTENT",
    "BLOCKLIST", "SPII", "IMAGE_SAFETY", "REFUSAL", "BLOCKED")
private val toolCodes = setOf("TOOL_CALLS", "FUNCTION_CALL", "TOOL_USE", "MALFORMED_FUNCTION_CALL")
private val finishCodes = limitCodes + blockCodes + toolCodes +
    setOf("", "STOP", "END_TURN", "STOP_SEQUENCE", "COMPLETED", "LANGUAGE", "OTHER")

/** Fixed windows start at the first text in each batch. Graph decimation never changes this data.
 * Keep these rules in sync with src/Meter.cs. */
private class TextBatches {
    private companion object {
        const val WINDOW_MS = 10.0
        const val MIN_SPAN_MS = 100.0
        const val MIN_BATCHES = 4
    }
    private var count = 0
    private var anchor = 0.0
    private var beforeChars = 0
    private var beforeWeight = 0
    private var firstChars = 0
    private var firstWeight = 0
    private var firstEnd: Double? = null
    private var firstTokens: Int? = null
    private var firstMayIncludeThinking = false
    private var maxChars = 0
    private var maxWeight = 0

    fun add(ms: Double, chars: Int, weight: Int, oldChars: Int, oldWeight: Int) {
        if (count == 0 || ms - anchor >= WINDOW_MS) {
            count++
            anchor = ms
            beforeChars = oldChars
            beforeWeight = oldWeight
        }
        if (count == 1) {
            firstChars = chars
            firstEnd = ms
            firstWeight = weight
            firstTokens = null // More text invalidates the previous frame's count.
        }
        maxChars = maxOf(maxChars, chars - beforeChars)
        maxWeight = maxOf(maxWeight, weight - beforeWeight)
    }

    fun confirm(tokens: Int?, mayIncludeThinking: Boolean) {
        if (count == 1 && tokens != null && tokens > 0) {
            firstTokens = tokens
            firstMayIncludeThinking = mayIncludeThinking
        }
    }

    fun measure(valid: Boolean, nonStream: Boolean, answer: Int?, estimate: Boolean, thinking: Int?,
                last: Double?, chars: Int, weight: Int): RateSample {
        val span = (last ?: 0.0) - (firstEnd ?: 0.0)
        val exact = firstTokens?.takeIf {
            !estimate && answer != null && it < answer && !(firstMayIncludeThinking && (thinking ?: 0) > 0)
        }
        val concentrated = maxWeight * 3L >= weight ||
            (exact != null && answer != null && exact * 3L >= answer)
        val skip = when {
            !valid -> "未完成"
            nonStream -> "非流式"
            (count >= MIN_BATCHES || chars >= 64) && concentrated -> "集中返回"
            count < MIN_BATCHES || answer == null || answer <= 1 -> "样本少"
            span < MIN_SPAN_MS -> "时间短"
            else -> null
        }
        if (skip != null) return RateSample(count, firstChars, maxChars, firstEnd, exact, skip)
        val visible = requireNotNull(answer)
        val remaining = when {
            exact != null -> (visible - exact).toDouble()
            estimate -> (weight - firstWeight) / 4.0
            else -> visible.toDouble() * (weight - firstWeight) / weight
        }
        return RateSample(count, firstChars, maxChars, firstEnd, exact,
            if (exact == null) "正文占比" else "用量差", remaining * 1000.0 / span, exact == null)
    }
}

/** All timestamps use a monotonic clock. UI sampling and packet decoding never supply wall time. */
class Meter(val meta: Meta, private val nanos: () -> Long = System::nanoTime) {
    private var startNanos = nanos()
    private var startEpoch = System.currentTimeMillis()
    @Synchronized fun start() {
        startEpoch = System.currentTimeMillis()
        startNanos = nanos()
    }
    @Synchronized fun now() = (nanos() - startNanos) / 1e6
    private val trace = ArrayList<Mark>()
    private val text = StringBuilder()
    private var ascii = 0
    private var other = 0
    private val batches = TextBatches()
    val charCount get() = ascii + other
    internal fun confirmCount(tokens: Int?, mayIncludeThinking: Boolean = false) = batches.confirm(tokens, mayIncludeThinking)
    private var firstAny: Double? = null
    private var first: Double? = null
    private var last: Double? = null
    var nonStream = false
    var input: Int? = null
    var output: Int? = null
    var thinking: Int? = null
    var sawReasoning = false
    var toolsSeen = false
    var reason = ""
    val finishCode get() = reason.trim().uppercase().takeIf { it in finishCodes } ?: "OTHER"
    fun emptyMessage(): String {
        val code = finishCode
        val advice = when {
            code in limitCodes -> "已达到输出上限。推理也可能占用额度，可缩短提示词或手动调高上限。"
            code in blockCodes -> "接口已拦截本次内容，请检查提示词和服务端限制。"
            code in toolCodes || toolsSeen -> "接口返回了工具调用，请使用支持纯文本回复的模型。"
            sawReasoning || (thinking ?: 0) > 0 -> "只检测到推理，没有可测速的正文。请核对输出上限和模型设置。"
            meta.api == Api.Chat && meta.host == "generativelanguage.googleapis.com" ->
                "兼容接口没有给出可读取的正文。可切换到 Gemini 原生接口，查看更详细的返回信息。"
            else -> "没有检测到可测速的文本。请核对模型和接口类型。"
        }
        return "未收到正文 · 结束原因 ${code.ifBlank { "未提供" }}\n$advice" +
            (output?.let { "\n接口报告输出 $it token。" } ?: "") +
            (thinking?.let { "  推理 $it token。" } ?: "")
    }
    val hasText get() = ascii + other > 0

    @Synchronized fun accept(s: String, ms: Double, isReasoning: Boolean = false) {
        if (s.isEmpty()) return
        if (!nonStream && firstAny == null) firstAny = ms
        if (isReasoning) {
            sawReasoning = true
            return
        }
        if (!nonStream) {
            if (first == null) first = ms
            last = ms
        }
        val oldChars = ascii + other
        val oldWeight = ascii + 4 * other
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (cp < 128) ascii++ else other++
            i += Character.charCount(cp)
            if (ascii + other <= 6000) text.appendCodePoint(cp)
        }
        if (!nonStream) batches.add(ms, ascii + other, ascii + 4 * other, oldChars, oldWeight)
        val mark = Mark(ms, ascii + other)
        if (trace.lastOrNull()?.ms == ms) trace[trace.lastIndex] = mark else trace.add(mark)
        if (trace.size >= 1024) {
            val lastPoint = trace.last()
            var at = 1
            for (k in 2 until trace.lastIndex step 2) trace[at++] = trace[k]
            trace.subList(at, trace.size).clear()
            trace.add(lastPoint)
        }
    }

    @Synchronized fun snapshot(phase: Phase = Phase.LIVE, error: String? = null, endAt: Double? = null): Report {
        val elapsed = endAt ?: now()
        val chars = ascii + other
        val est = if (chars == 0) null else other + (ascii + 3) / 4
        val totalEst = phase == Phase.LIVE || output == null || (output == 0 && chars > 0)
        val total = if (totalEst) est else output
        val direct = (output ?: 0) - (thinking ?: 0)
        val answerEst = totalEst || (sawReasoning && thinking == null) || direct <= 0
        val visible = if (chars == 0) null else if (answerEst) est else direct
        val valid = phase == Phase.SUCCESS || phase == Phase.LIVE
        val sample = batches.measure(valid, nonStream, visible, answerEst, thinking, last, chars, ascii + 4 * other)
        val overall = if (valid && total != null && elapsed > 0) total * 1000.0 / elapsed else null
        return Report(meta, startEpoch, phase, elapsed, firstAny, first, last, overall,
            input, total, thinking, visible, chars, answerEst, totalEst, nonStream, sawReasoning,
            text.toString() + if (chars > 6000) "\n…（仅预览前 6000 个字符）" else "",
            trace.toList(), finishCode, error, sample)
    }
}

data class Summary(
    val batch: Int, val requested: Int, val completed: Int, val success: Int, val valid: Int,
    val mean: Double?, val p95: Double?, val throughput: Double?, val estimated: Boolean, val totalEst: Boolean
) {
    companion object {
        fun from(batch: Int, count: Int, rows: List<Report>, elapsed: Double): Summary {
            val ok = rows.filter { it.ok }
            val firsts = ok.mapNotNull { it.first }.sorted()
            val rates = ok.filter { it.speed != null }
            return Summary(batch, count, rows.size, ok.size, rates.size,
                if (rates.isEmpty()) null else rates.mapNotNull { it.speed }.average(),
                firsts.getOrNull(ceil(firsts.size * 0.95).toInt() - 1),
                if (ok.isEmpty() || elapsed <= 0) null else ok.sumOf { it.output?.toLong() ?: 0L } * 1000.0 / elapsed,
                rates.any { it.sample.estimated }, ok.any { it.countEstimated })
        }
    }
}

object Csv {
    private val date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
    private fun encode(value: Any?): String = when (value) {
        null -> ""
        is Double -> value.format(3)
        is String -> {
            val s = value.map { if (it.isISOControl()) ' ' else it }.joinToString("")
            val safe = if (s.trimStart().firstOrNull()?.let { it in "=+-@＝＋－＠" } == true) "'$s" else s
            "\"" + safe.replace("\"", "\"\"") + "\""
        }
        else -> value.toString()
    }

    fun write(stream: OutputStream, rows: List<Report>) {
        val zone = ZoneId.systemDefault()
        stream.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write("\uFEFF编号,开始时间,批次,批内序号,并发,接口,主机,模型,输出上限,状态,模拟,首段含推理_ms,首字_ms,末字_ms,总耗时_ms,生成_tok_s,端到端_tok_s,输入_token,输出_token,推理_token,正文_token,正文字符,正文估算,输出估算,非流式,正文批数,首批字符,最大批字符,首批末_ms,首批正文_token,生成速度估算,生成速度依据,结束原因,请求推理强度\r\n")
            for (r in rows.sortedBy { it.meta.id }) {
                val m = r.meta
                val fields = listOf(m.id, date.format(Instant.ofEpochMilli(r.started).atZone(zone)), m.batch,
                    m.index, m.parallel, m.api.name, m.host, m.model, m.limit, r.status, m.demo, r.firstAny,
                    r.first, r.last, r.elapsed, r.speed, r.overall, r.input, r.output, r.reasoning, r.answer,
                    r.chars, r.estimated, r.countEstimated, r.nonStream, r.sample.batches, r.sample.firstChars,
                    r.sample.maxChars, r.sample.firstEnd, r.sample.firstTokens, r.speed?.let { r.sample.estimated }, r.sample.basis,
                    r.reason, m.effort)
                writer.write(fields.joinToString(",", transform = ::encode))
                writer.write("\r\n")
            }
        }
    }
}
