package dev.tokenmeter.app.core

import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

const val DEFAULT_PROMPT = "请用中文写一篇约 1500 字的科普文章，介绍深海生物如何适应黑暗与高压。直接输出正文，不要列提纲。"

enum class Api(val title: String, val base: String, val path: String) {
    Chat("OpenAI 兼容 · Chat Completions", "https://api.openai.com/v1", "/chat/completions"),
    Responses("OpenAI · Responses", "https://api.openai.com/v1", "/responses"),
    Claude("Claude · Messages", "https://api.anthropic.com/v1", "/messages"),
    Gemini("Gemini · GenerateContent", "https://generativelanguage.googleapis.com/v1beta", "")
}

enum class Cap(val label: String) {
    AUTO("自动选择"), CLASSIC("max_tokens"), MODERN("max_completion_tokens")
}

private val dated = Regex("-\\d{4}-\\d{2}-\\d{2}$")
internal fun HttpUrl.isGoogleApi() = isHttps && port == 443 && host == "generativelanguage.googleapis.com"
internal fun Api.modelId(url: HttpUrl, id: String) =
    if (this == Api.Gemini || (this == Api.Chat && url.isGoogleApi())) id.removePrefix("models/") else id

// Keep the explicit allowlist in sync with Config.Lowest. Unknown routes get no extra parameters.
internal fun Api.lowest(model: String): String {
    val id = model.trim().lowercase()
    if (this == Api.Chat || this == Api.Gemini) {
        when (id.removePrefix("models/")) {
            "gemini-4-hydrogen", "gemini-4-neon", "gemini-4-carbon", "gemini-3.8-flash",
            "gemini-3.1-pro-preview", "gemini-3-pro-preview" -> return "low"
            "gemini-helium", "gemini-3.6-flash", "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite", "gemini-3-flash-preview" -> return "minimal"
            "gemini-2.5-flash", "gemini-2.5-flash-lite" -> return "none"
        }
    }
    if (this != Api.Chat && this != Api.Responses) return ""
    return when (id.replace(dated, "")) {
        "gpt-5", "gpt-5-mini", "gpt-5-nano" -> "minimal"
        "gpt-5.1", "gpt-5.2", "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.5" -> "none"
        "gpt-6-astra", "gpt-6.1-sol", "gpt-6.2-astra", "gpt-6.3-astra",
        "o1", "o3", "o3-mini", "o4-mini" -> "low"
        else -> ""
    }
}

data class Form(
    val api: Api = Api.Chat,
    val address: String = api.base,
    val secret: String = "",
    val model: String = "",
    val limit: String = "512",
    val count: String = "1",
    val parallel: String = "1",
    val prompt: String = DEFAULT_PROMPT,
    val timeout: String = "120",
    val cap: Cap = Cap.AUTO,
    val requestUsage: Boolean = true
) {
    override fun toString() = "Form($api)"

    fun switchTo(next: Api): Form {
        if (api == next) return this
        val trimmed = address.trim().trimEnd('/')
        if (api.base != next.base && trimmed == api.base)
            return copy(api = next, address = next.base, model = "", secret = "")
        val path = if (api.path.isNotEmpty() && trimmed.endsWith(api.path, true))
            trimmed.dropLast(api.path.length) else trimmed
        return copy(api = next, address = path)
    }

    val cost: String
        get() {
            val n = count.toIntOrNull()?.takeIf { it in 1..100 } ?: return "总次数范围为 1 至 100"
            val k = limit.toIntOrNull()?.takeIf { it in 16..131072 } ?: return "输出上限范围为 16 至 131072"
            return "共 $n 次，最多输出 ${n * k} token，可能计费"
        }

    fun validate(list: Boolean = false): Spec {
        val key = secret.trim()
        require(key.length <= 4096 && key.all { it.code in 33..126 }) { "密钥包含无效字符，请只粘贴 API Key 本身。" }
        val url = address.trim()
        val base = url.toHttpUrlOrNull()
        require(base != null && url.length <= 2048 && url.contains("://") && !url.contains('\\') &&
                url.none { it.isWhitespace() || it.isISOControl() } && base.username.isEmpty() &&
                base.password.isEmpty() && base.fragment == null &&
                (base.query == null || (api == Api.Gemini && base.query == "alt=sse"))) {
            "地址应以 https:// 或 http:// 开头，请勿带密钥、空格或查询参数。"
        }
        val id = api.modelId(base, model.trim())
        if (!list) {
            require(id.isNotEmpty() && id.length <= 256 && id.none { it.isISOControl() }) { "请填写模型 ID，或点击「获取」选择模型。" }
            require(key.isEmpty() || key != id) { "模型 ID 与密钥相同，请检查填写位置。" }
            require(prompt.isNotBlank() && prompt.length <= 100000) { "请填写 1 至 100000 字符的测试提示词。" }
            if (api == Api.Gemini) require(Regex("[a-zA-Z0-9][a-zA-Z0-9_.-]*").matches(id)) { "Gemini 模型名格式不正确。" }
        }
        var path = base.encodedPath.trimEnd('/')
        val suffix = Api.entries.find { it.path.isNotEmpty() && path.endsWith(it.path, true) }
        if (suffix != null) {
            require(suffix == api) { "完整地址和接口类型不一致，请只填 Base URL 或切换接口类型。" }
            path = path.dropLast(suffix.path.length)
        }
        val gem = Regex("/models/([^/]+):streamGenerateContent$").find(path)
        if (gem != null) {
            require(api == Api.Gemini && (list || gem.groupValues[1] == id)) { "请核对 Gemini 模型名，或将地址填到 /v1beta。" }
            path = path.take(gem.range.first)
        }
        if (base.isGoogleApi()) {
            if (api == Api.Chat && (path.isEmpty() || path == "/v1beta")) path = "/v1beta/openai"
            if (api == Api.Gemini && path == "/v1beta/openai") path = "/v1beta"
        }
        if (path.isEmpty()) path = if (api == Api.Gemini) "/v1beta" else "/v1"
        val endpoint = base.newBuilder().query(null)
        when {
            list -> endpoint.encodedPath("$path/models")
            api == Api.Gemini -> endpoint.encodedPath("$path/models/$id:streamGenerateContent").addQueryParameter("alt", "sse")
            else -> endpoint.encodedPath(path + api.path)
        }
        fun number(s: String, range: IntRange, name: String) =
            s.toIntOrNull()?.takeIf { it in range } ?: throw IllegalArgumentException("${name}应为 ${range.first} 至 ${range.last} 之间的整数。")
        val total = if (list) 1 else number(count, 1..100, "总次数")
        val concurrency = if (list) 1 else number(parallel, 1..8, "并发数")
        require(concurrency <= total) { "并发数不能超过总次数。" }
        return Spec(api, endpoint.build(), key, id, prompt, if (list) 0 else number(limit, 16..131072, "输出上限"),
            total, concurrency, number(timeout, 5..1800, "超时时间"), cap, requestUsage, list)
    }

    companion object {
        fun origin(address: String): String? = address.trim().toHttpUrlOrNull()?.let {
            "${it.scheme}://${it.host}:${it.port}"
        }
    }
}

class Spec(
    val api: Api, val url: HttpUrl, val key: String, val model: String, val prompt: String,
    val limit: Int, val count: Int, val parallel: Int, val timeout: Int, val cap: Cap,
    val includeUsage: Boolean, val list: Boolean, val demo: Boolean = false
) {
    val effort = if (list || demo) "" else api.lowest(model)
    val host: String = if (demo) "离线" else buildString {
        append(if (url.host.contains(':')) "[${url.host}]" else url.host)
        if (url.port != HttpUrl.defaultPort(url.scheme)) append(":${url.port}")
    }
    val warning: String? get() {
        val messages = mutableListOf<String>()
        if (!url.isHttps && url.host !in listOf("127.0.0.1", "::1", "localhost")) {
            messages += "将通过明文 HTTP 连接 $host，网络上的其他人可能读取${if (key.isEmpty()) "请求内容" else "密钥和请求内容"}。仅在信任该网络时继续。"
        }
        if (!list && (count > 10 || limit * count > 16384)) {
            messages += "本轮计划向 $host 发送 $count 次请求，最多输出 ${count * limit} token，可能产生较高费用。"
        }
        return messages.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    fun request(): Request {
        check(!demo)
        val builder = Request.Builder().url(url).header("User-Agent", "TokenMeter-Android/1.1.1")
            .header("Accept", if (list) "application/json" else "text/event-stream, application/json")
            .header("Cache-Control", "no-store")
        if (api == Api.Claude) builder.header("anthropic-version", "2023-06-01")
        if (key.isNotEmpty()) when (api) {
            Api.Gemini -> builder.header("x-goog-api-key", key)
            Api.Claude -> builder.header("x-api-key", key)
            else -> builder.header("Authorization", "Bearer $key")
        }
        if (list) return builder.get().build()
        val body = buildJsonObject {
            if (api != Api.Gemini) {
                put("model", model)
                put("stream", true)
            }
            when (api) {
                Api.Responses -> {
                    put("input", prompt)
                    put("store", false)
                    put("max_output_tokens", limit)
                    if (effort.isNotEmpty()) putJsonObject("reasoning") { put("effort", effort) }
                }
                Api.Gemini -> {
                    putJsonArray("contents") {
                        addJsonObject {
                            put("role", "user")
                            putJsonArray("parts") { addJsonObject { put("text", prompt) } }
                        }
                    }
                    putJsonObject("generationConfig") {
                        put("maxOutputTokens", limit)
                        if (effort.isNotEmpty()) putJsonObject("thinkingConfig") {
                            if (effort == "none") put("thinkingBudget", 0)
                            else put("thinkingLevel", effort.uppercase())
                        }
                    }
                }
                Api.Chat, Api.Claude -> {
                    putJsonArray("messages") { addJsonObject { put("role", "user"); put("content", prompt) } }
                    val modern = cap == Cap.MODERN || (cap == Cap.AUTO && (url.host == "api.openai.com" ||
                        Regex("(^|/)(gpt-[5-9]|o[1345])", RegexOption.IGNORE_CASE).containsMatchIn(model)))
                    put(if (api == Api.Chat && modern) "max_completion_tokens" else "max_tokens", limit)
                    if (api == Api.Chat && effort.isNotEmpty()) put("reasoning_effort", effort)
                    if (api == Api.Chat && includeUsage) putJsonObject("stream_options") { put("include_usage", true) }
                }
            }
        }
        return builder.post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
    }

    companion object {
        fun demo() = Spec(Api.Chat, Api.Chat.base.toHttpUrlOrNull()!!, "", "离线演示", "", 128, 1, 1, 10, Cap.AUTO, true, false, true)
    }
}
