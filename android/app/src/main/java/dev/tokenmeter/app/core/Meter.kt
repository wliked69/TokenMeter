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
    val api: Api, val host: String, val model: String, val demo: Boolean
) {
    constructor(spec: Spec, id: Int, batch: Int, index: Int) : this(id, batch, index, spec.parallel,
        spec.limit, spec.api, spec.host, spec.model, spec.demo)
}

enum class Phase { LIVE, SUCCESS, FAILED, CANCELED }

data class Report(
    val meta: Meta, val started: Long, val phase: Phase, val elapsed: Double,
    val firstAny: Double?, val first: Double?, val last: Double?,
    val speed: Double?, val overall: Double?, val input: Int?, val output: Int?,
    val reasoning: Int?, val answer: Int?, val chars: Int, val estimated: Boolean,
    val countEstimated: Boolean, val nonStream: Boolean, val sawReasoning: Boolean,
    val preview: String, val points: List<Mark>, val reason: String, val error: String?
) {
    val ok get() = phase == Phase.SUCCESS
    val live get() = phase == Phase.LIVE
    val rate get() = speed.format(1, estimated)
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
        speed == null -> "样本少"
        estimated -> "估算"
        else -> "完成"
    }
    val note get() = when {
        phase == Phase.CANCELED -> "本次已停止，不计入统计。"
        error != null -> error
        meta.demo -> "离线模拟数据，不代表真实 API 性能。"
        live && chars == 0 -> if (sawReasoning) "已收到推理内容，等待正文…" else "正在等待首段正文…"
        live -> "实时速度为估算，接收结束后优先使用接口用量。"
        nonStream -> "接口一次性返回全文，只计算端到端速度。"
        speed == null -> "正文分批不足或到达间隔太短，无法测量生成速度。"
        estimated -> "正文用量不完整，带 ≈ 的数值为估算。"
        else -> ""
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
    private var deliveries = 0
    private var firstAny: Double? = null
    private var first: Double? = null
    private var last: Double? = null
    var nonStream = false
    var input: Int? = null
    var output: Int? = null
    var thinking: Int? = null
    var sawReasoning = false
    var reason = ""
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
            if (ms != last) deliveries++
            last = ms
        }
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (cp < 128) ascii++ else other++
            i += Character.charCount(cp)
            if (ascii + other <= 6000) text.appendCodePoint(cp)
        }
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
        val totalEst = phase != Phase.SUCCESS || (output ?: 0) <= 0
        val total = if (totalEst) est else output
        val direct = (output ?: 0) - (thinking ?: 0)
        val answerEst = totalEst || (sawReasoning && thinking == null) || direct <= 0
        val visible = if (answerEst) est else direct
        val valid = phase == Phase.SUCCESS || phase == Phase.LIVE
        val span = (last ?: 0.0) - (first ?: 0.0)
        val speed = if (valid && deliveries >= 2 && span >= 1 && visible != null && visible > 1)
            (visible - 1) * 1000.0 / span else null
        val overall = if (valid && total != null && elapsed > 0) total * 1000.0 / elapsed else null
        return Report(meta, startEpoch, phase, elapsed, firstAny, first, last, speed, overall,
            input, total, thinking, visible, chars, answerEst, totalEst, nonStream, sawReasoning,
            text.toString() + if (chars > 6000) "\n…（仅预览前 6000 个字符）" else "",
            trace.toList(), reason, error)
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
                rates.any { it.estimated }, ok.any { it.countEstimated })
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
            writer.write("\uFEFF编号,开始时间,批次,批内序号,并发,接口,主机,模型,输出上限,状态,模拟,首段含推理_ms,首字_ms,末字_ms,总耗时_ms,生成_tok_s,端到端_tok_s,输入_token,输出_token,推理_token,正文_token,正文字符,正文估算,输出估算,非流式\r\n")
            for (r in rows.sortedBy { it.meta.id }) {
                val m = r.meta
                val fields = listOf(m.id, date.format(Instant.ofEpochMilli(r.started).atZone(zone)), m.batch,
                    m.index, m.parallel, m.api.name, m.host, m.model, m.limit, r.status, m.demo, r.firstAny,
                    r.first, r.last, r.elapsed, r.speed, r.overall, r.input, r.output, r.reasoning, r.answer,
                    r.chars, r.estimated, r.countEstimated, r.nonStream)
                writer.write(fields.joinToString(",", transform = ::encode))
                writer.write("\r\n")
            }
        }
    }
}
