package dev.tokenmeter.app.core

import kotlinx.serialization.json.*
import okio.Buffer
import okio.BufferedSource
import java.io.IOException

class RequestFailure(message: String) : IOException(message)

internal fun parseObj(data: String): JsonObject = try {
    Json.parseToJsonElement(data) as? JsonObject ?: throw RequestFailure("返回内容不是有效的 JSON 对象，请核对接口地址。")
} catch (_: IllegalArgumentException) {
    throw RequestFailure("返回的 JSON 不完整或格式错误，请检查接口协议。")
} catch (_: StackOverflowError) {
    throw RequestFailure("响应嵌套过深。")
}

internal fun JsonObject?.obj(k: String) = this?.get(k) as? JsonObject
internal fun JsonObject?.str(k: String) = (this?.get(k) as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject?.num(k: String) = str(k).toIntOrNull()?.takeIf { it in 0..999999999 }
internal fun JsonObject?.items(k: String) = (this?.get(k) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
internal fun JsonObject.detail(): String = sequenceOf(obj("error").str("message"), obj("response").obj("error").str("message"),
    str("error"), str("message")).firstOrNull { it.isNotBlank() }.orEmpty()

internal fun JsonObject.checkError() {
    if ((get("error") != null && get("error") != JsonNull) || obj("response").obj("error") != null ||
        str("type") in setOf("error", "response.failed", "response.cancelled")) {
        val extra = detail().ifBlank { "请检查模型、权限和账户余额。" }
        throw RequestFailure("接口报错 · $extra")
    }
}

/** Decode complete SSE messages. Events read together share a timestamp, regardless of parsing cost. */
class StreamDecoder(private val api: Api, private val meter: Meter) {
    private var closed = false
    private var complete = false
    private var plain = false
    private var event = ""
    private val payload = StringBuilder()
    private val pending = Buffer()
    private var bytes = 0L

    private fun usage(u: JsonObject?) {
        meter.input = u.num("input_tokens") ?: u.num("prompt_tokens") ?: meter.input
        meter.output = u.num("output_tokens") ?: u.num("completion_tokens") ?: meter.output
        meter.thinking = u.obj("completion_tokens_details").num("reasoning_tokens")
            ?: u.obj("output_tokens_details").num("reasoning_tokens") ?: u.num("reasoning_tokens") ?: meter.thinking
    }

    private fun content(part: JsonObject?, ms: Double) {
        meter.accept(part.str("thinking"), ms, true)
        val text = part.str("text").ifEmpty { part.obj("text").str("value") }
        meter.accept(text, ms, part.str("thought") == "true" || part.str("type") in setOf("thinking", "reasoning"))
        meter.accept(part.str("refusal"), ms)
    }

    private fun chat(o: JsonObject, ms: Double) {
        val u = o.obj("usage")
        usage(u)
        val before = meter.charCount
        val choice = o.items("choices").firstOrNull()
        if (choice == null) {
            if (o.containsKey("candidates") || o.containsKey("usageMetadata") || o.containsKey("promptFeedback"))
                gemini(o, ms)
            return
        }
        val full = choice.obj("message")
        if (full != null) {
            meter.nonStream = true
            complete = true
        }
        val d = full ?: choice.obj("delta")
        if (d.items("tool_calls").isNotEmpty() || d.obj("function_call") != null) meter.toolsSeen = true
        meter.accept(d.str("reasoning_content") + d.str("reasoning") + d.str("thinking"), ms, true)
        meter.accept(d.str("content"), ms)
        d.items("content").forEach { content(it, ms) }
        if (d?.get("content") == null || d["content"] == JsonNull) meter.accept(d.str("text"), ms)
        meter.accept(d.str("refusal"), ms)
        meter.accept(choice.str("text"), ms)
        if (!meter.nonStream && meter.charCount > before && u != null) {
            val total = u.num("output_tokens") ?: u.num("completion_tokens")
            val thinking = u.obj("completion_tokens_details").num("reasoning_tokens")
                ?: u.obj("output_tokens_details").num("reasoning_tokens") ?: u.num("reasoning_tokens")
            if (thinking != null || !meter.sawReasoning) meter.confirmCount(total?.minus(thinking ?: 0), thinking == null)
        }
        val end = choice.str("finish_reason")
        if (end.isNotEmpty()) {
            meter.reason = end
            complete = true
        }
    }

    private fun responses(o: JsonObject, type: String, ms: Double) {
        when (type) {
            "response.output_text.delta", "response.refusal.delta" -> meter.accept(o.str("delta"), ms)
            "response.reasoning_summary_text.delta", "response.reasoning_text.delta" -> meter.accept(o.str("delta"), ms, true)
        }
        if (type == "response.completed" || type == "response.incomplete" || o["output"] != null) {
            val full = o.obj("response") ?: o
            full.checkError()
            if (full.str("status") in setOf("failed", "cancelled")) throw RequestFailure("响应未正常完成。")
            usage(full.obj("usage"))
            meter.reason = full.obj("incomplete_details").str("reason").ifBlank { full.str("status") }
            if (!meter.hasText) {
                meter.nonStream = true
                full.items("output").filter { it.str("type") == "message" }.forEach { msg ->
                    msg.items("content").forEach { content(it, ms) }
                }
                if (!meter.hasText) meter.accept(full.str("output_text"), ms)
            }
            complete = true
            closed = true
        }
    }

    private fun claude(o: JsonObject, type: String, ms: Double) {
        val u = (if (type == "message_start") o.obj("message") else o).obj("usage")
        if (type == "message_start" || type == "message") {
            u.num("input_tokens")?.let {
                meter.input = (it.toLong() + (u.num("cache_read_input_tokens") ?: 0) + (u.num("cache_creation_input_tokens") ?: 0))
                    .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
        }
        when (type) {
            "message" -> {
                meter.nonStream = true
                o.items("content").forEach { content(it, ms) }
                meter.output = u.num("output_tokens")
                meter.reason = o.str("stop_reason")
                complete = true
                closed = true
            }
            "content_block_start" -> content(o.obj("content_block"), ms)
            "content_block_delta" -> content(o.obj("delta"), ms)
            "message_delta" -> {
                meter.output = u.num("output_tokens") ?: meter.output
                meter.reason = o.obj("delta").str("stop_reason")
            }
            "message_stop" -> {
                complete = true
                closed = true
            }
        }
    }

    private fun gemini(o: JsonObject, ms: Double) {
        val before = meter.charCount
        val c = o.items("candidates").firstOrNull()
        c.obj("content").items("parts").forEach {
            if (it.obj("functionCall") != null) meter.toolsSeen = true
            meter.accept(it.str("text"), ms, it.str("thought") == "true")
        }
        val u = o.obj("usageMetadata")
        if (!meter.nonStream && meter.charCount > before) meter.confirmCount(u.num("candidatesTokenCount"))
        meter.input = u.num("promptTokenCount") ?: meter.input
        meter.thinking = u.num("thoughtsTokenCount") ?: meter.thinking
        u.num("candidatesTokenCount")?.let { meter.output = it + (meter.thinking ?: 0) }
        val block = o.obj("promptFeedback").str("blockReason")
        if (block.isNotEmpty()) {
            meter.reason = block
            if (meter.finishCode == "OTHER") meter.reason = "BLOCKED"
            throw RequestFailure(meter.emptyMessage())
        }
        if (c.str("finishReason").isNotEmpty()) {
            meter.reason = c.str("finishReason")
            complete = true
        }
    }

    private fun dispatch(ms: Double) {
        val data = payload.toString().trim()
        payload.setLength(0)
        val name = event
        event = ""
        if (data.isEmpty()) return
        if (data == "[DONE]") {
            if (api == Api.Chat) complete = true
            closed = true
            return
        }
        val root = parseObj(data)
        root.checkError()
        val type = root.str("type").ifEmpty { name }
        if (type == "error") throw RequestFailure("接口中途报错。")
        synchronized(meter) {
            if (plain) meter.nonStream = true
            when (api) {
                Api.Chat -> chat(root, ms)
                Api.Responses -> responses(root, type, ms)
                Api.Claude -> claude(root, type, ms)
                Api.Gemini -> gemini(root, ms)
            }
        }
    }

    private fun line(raw: String, ms: Double) {
        val s = raw.removePrefix("\uFEFF")
        if (!plain && s.trimStart().startsWith("{")) plain = true
        when {
            plain -> payload.appendLine(s)
            s.isEmpty() -> dispatch(ms)
            s.startsWith("event:") -> event = s.substringAfter(':').trim()
            s.startsWith("data:") -> {
                if (payload.isNotEmpty()) payload.append('\n')
                payload.append(s.substringAfter(':').trimStart())
            }
            s.trimStart().startsWith("<") -> throw RequestFailure("收到网页内容，请检查 API 地址。")
        }
        if (payload.length > 4_194_304) throw RequestFailure("单条消息过大，请降低输出上限。")
    }

    private fun drain(ms: Double, from: Long) {
        var searchAt = from
        while (!closed && pending.indexOf(10, searchAt) >= 0) {
            line(pending.readUtf8Line()!!, ms)
            searchAt = 0
        }
        if (pending.size > 4_194_304 || bytes > 33_554_432) throw RequestFailure("响应过大，请降低输出上限。")
    }

    fun feed(data: String, at: Double) {
        val old = pending.size
        pending.writeUtf8(data)
        bytes += pending.size - old
        drain(at, old)
    }

    fun finish(at: Double) {
        if (!closed && pending.size > 0) line(pending.readUtf8().trimEnd('\r'), at)
        if (!closed) dispatch(at)
        if (!complete) throw RequestFailure("没有收到结束标记，连接可能中断。请核对流式协议。")
        if (!meter.hasText) throw RequestFailure(meter.emptyMessage())
    }

    fun read(source: BufferedSource): Double {
        var at = meter.now()
        while (!closed) {
            val old = pending.size
            val size = source.read(pending, 8192L)
            at = meter.now()
            if (size < 0) break
            bytes += size
            drain(at, old)
        }
        finish(at)
        return at
    }
}
