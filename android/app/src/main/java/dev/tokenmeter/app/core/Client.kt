package dev.tokenmeter.app.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.*
import okio.Buffer
import okio.BufferedSource
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private fun BufferedSource.limited(max: Long): String {
    val b = Buffer()
    while (b.size < max) {
        if (read(b, minOf(8192, max - b.size)) < 0) break
    }
    return b.readUtf8()
}

private fun httpMessage(code: Int, detail: String): String {
    val message = when (code) {
        400, 422 -> "请检查模型与高级选项中的请求参数。"
        401, 403 -> "请检查密钥、模型权限或访问区域。"
        402 -> "请检查账户余额。"
        404 -> "请检查接口地址、类型和模型 ID。"
        429 -> "请求受限，请检查额度或降低并发数。"
        in 300..399 -> "未跟随重定向，请直接填写最终 API 地址。"
        in 500..599 -> "服务端异常，请稍后重试。"
        else -> "接口请求失败。"
    }
    return "HTTP $code · $message $detail".trim()
}

fun friendly(ex: Throwable, key: String): String {
    val raw = when (ex) {
        is RequestFailure -> ex.message.orEmpty()
        is InterruptedIOException -> "请求超时，请检查网络或增加超时时间。"
        is UnknownHostException -> "无法解析服务域名，请检查网络和接口地址。"
        is SSLException -> "HTTPS 连接失败，请检查系统时间、证书和接口地址。"
        is ConnectException -> "无法连接服务，请检查网络、主机和端口。手机上的 127.0.0.1 指手机自身。"
        is IOException -> "读取响应时网络连接中断，请重试。"
        else -> "处理响应失败，请核对接口类型和返回格式。"
    }
    return (if (key.isEmpty()) raw else raw.replace(key, "[已隐藏]"))
        .replace(Regex("""(?i)(\bsk-[a-z0-9_\-*]{5,}|Bearer\s+[^\s,]+)"""), "[已隐藏]")
        .replace(Regex("[\\x00-\\x1f]+"), " ").take(360)
}

class Client(private val client: OkHttpClient = OkHttpClient.Builder()
    .dispatcher(Dispatcher().apply { maxRequestsPerHost = 8 })
    .followRedirects(false).followSslRedirects(false)
    .retryOnConnectionFailure(false).connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS).build()) {

    /** Keep the continuation cancellable until the final body byte, not only until headers. */
    private suspend fun <T> request(spec: Spec, meter: Meter?, block: (BufferedSource) -> T): T =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(spec.request())
            val seconds = if (spec.list) minOf(30, spec.timeout) else spec.timeout
            call.timeout().timeout(seconds.toLong(), TimeUnit.SECONDS)
            cont.invokeOnCancellation { call.cancel() }
            meter?.start()
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            val source = it.body?.source() ?: throw RequestFailure("接口没有返回内容。")
                            if (!it.isSuccessful) {
                                val info = try { parseObj(source.limited(16384)).detail() } catch (_: RequestFailure) { "" }
                                throw RequestFailure(httpMessage(it.code, info))
                            }
                            block(source)
                        }
                        if (cont.isActive) cont.resume(result)
                    } catch (e: Exception) {
                        if (cont.isActive) {
                            val failure = if (call.isCanceled()) InterruptedIOException("timeout") else e
                            cont.resumeWithException(failure)
                        }
                    }
                }
            })
        }

    suspend fun models(spec: Spec): List<String> = request(spec, null) { source ->
        val root = parseObj(source.limited(4_194_304))
        root.checkError()
        val ids = (root.items("data") + root.items("models")).asSequence().mapNotNull { obj ->
            var name = obj.str("id").ifBlank { obj.str("name") }
            if (spec.api == Api.Gemini) {
                val methods = obj["supportedGenerationMethods"] as? JsonArray
                if (methods != null && JsonPrimitive("generateContent") !in methods) return@mapNotNull null
            }
            name = spec.api.modelId(spec.url, name)
            name.takeIf { it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl) && it != spec.key }
        }.distinct().take(5000).sorted().toList()
        if (ids.isEmpty()) throw RequestFailure("接口没有返回可用模型，可手动填写模型 ID。")
        ids
    }

    suspend fun run(spec: Spec, meter: Meter): Report {
        return try {
            val decoder = StreamDecoder(spec.api, meter)
            val end = if (spec.demo) demo(decoder, meter)
                else request(spec, meter) { decoder.read(it) }
            meter.snapshot(Phase.SUCCESS, endAt = end)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            meter.snapshot(Phase.FAILED, friendly(e, spec.key))
        }
    }

    private suspend fun demo(decoder: StreamDecoder, meter: Meter): Double {
        val text = "【离线演示】这些文字由手机本地模拟生成。首字延迟记录发出请求到收到第一段正文的等待时间。接下来，文字会分批到达，曲线记录每次收到正文的时间与累计字符数。测试结束后，可在记录中比较生成速度和端到端速度，也可以把结果导出为 CSV 表格。演示数据不代表真实模型性能。"
        meter.start()
        delay(420)
        val delays = listOf(38L, 59L, 108L, 45L, 42L, 61L, 55L, 39L)
        for ((i, part) in text.chunked(3).withIndex()) {
            if (i > 0) delay(if (i == 19) 230 else delays[i % delays.size])
            decoder.feed("data: {\"choices\":[{\"delta\":{\"content\":${JsonPrimitive(part)}}}]}\n\n", meter.now())
        }
        delay(55)
        decoder.feed("data: {\"choices\":[],\"usage\":{\"prompt_tokens\":32,\"completion_tokens\":128}}\n\ndata: [DONE]\n\n", meter.now())
        val end = meter.now()
        decoder.finish(end)
        return end
    }
}
