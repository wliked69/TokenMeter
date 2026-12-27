package dev.tokenmeter.app.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Page(val title: String) { SETUP("配置"), OUTPUT("输出"), HISTORY("记录") }
enum class Work { READY, MODELS, TEST, DEMO }

data class State(
    val form: Form = Form(),
    val page: Page = Page.SETUP,
    val work: Work = Work.READY,
    val live: Report? = null,
    val pinned: Int? = null,
    val history: List<Report> = emptyList(),
    val completed: Int = 0,
    val requested: Int = 0,
    val summary: Summary? = null,
    val models: List<String>? = null,
    val message: String? = null,
    val warning: String? = null
) {
    val busy get() = work != Work.READY
    val testing get() = work == Work.DEMO || work == Work.TEST
    val current: Report? get() = (if (pinned != null) history.find { it.meta.id == pinned } else null)
        ?: live ?: history.firstOrNull()
    val status get() = when {
        work == Work.MODELS -> "获取模型"
        work == Work.DEMO -> "离线演示"
        work == Work.TEST -> "测速中  $completed/$requested"
        current == null -> "待测速"
        current?.meta?.demo == true -> if (current?.ok == true) "离线演示" else "已停止"
        else -> "#${current?.meta?.id}  ${current?.status}"
    }
}

/** UI and the batch scheduler share one serial dispatcher. Only the network workers touch meters concurrently. */
class Session(private val scope: CoroutineScope, private val client: Client = Client()) {
    private val mutableState = MutableStateFlow(State())
    val states = mutableState.asStateFlow()
    private var state: State
        get() = mutableState.value
        set(v) { mutableState.value = v }
    private var work: Job? = null
    private var pending: Spec? = null
    private var keyOrigin: String? = null
    private var batch = 0
    private var serial = 0

    fun page(p: Page) { state = state.copy(page = p) }
    fun pin(id: Int?) { state = state.copy(pinned = id, page = Page.OUTPUT) }
    fun notify(message: String?) { state = state.copy(message = message) }
    fun closeModels() { state = state.copy(models = null) }
    fun edit(next: Form) {
        if (state.busy || pending != null) return
        val old = state.form
        var revised = next
        val origin = Form.origin(next.address)
        if (next.secret.isEmpty()) keyOrigin = null
        else if (next.secret != old.secret || keyOrigin == null) keyOrigin = origin
        else if (origin != null && origin != keyOrigin) {
            revised = next.copy(secret = "")
            keyOrigin = null
        }
        val changed = old.secret.isNotEmpty() && revised.secret.isEmpty() && old.address != revised.address
        state = state.copy(form = revised, message = if (changed) "服务地址已改变，旧密钥已清除。" else null)
    }

    fun clear() {
        if (!state.busy) {
            serial = 0
            batch = 0
            state = State(form = state.form, page = state.page)
        }
    }

    fun begin(demo: Boolean = false, list: Boolean = false) {
        if (state.busy || pending != null) return
        val spec = try { if (demo) Spec.demo() else state.form.validate(list) }
        catch (e: IllegalArgumentException) {
            state = state.copy(page = Page.SETUP, message = e.message)
            return
        }
        if (spec.warning != null) {
            pending = spec
            state = state.copy(warning = spec.warning)
            return
        }
        start(spec)
    }

    fun answer(approved: Boolean) {
        val spec = pending ?: return
        pending = null
        state = state.copy(warning = null)
        if (approved) start(spec)
    }

    fun stop() { work?.cancel() }

    private fun start(spec: Spec) {
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (spec.list) {
                    state = state.copy(work = Work.MODELS, message = null)
                    val choices = client.models(spec)
                    state = state.copy(models = choices)
                } else batch(spec)
            } catch (e: CancellationException) {
                if (spec.list) notify("已停止获取模型。")
                throw e
            } catch (e: Exception) {
                notify(friendly(e, spec.key))
            } finally {
                state = state.copy(work = Work.READY, live = null)
                work = null
            }
        }
        work = task
        task.start()
    }

    private suspend fun batch(spec: Spec) {
        val round = ++batch
        val active = mutableListOf<Meter>()
        val results = mutableListOf<Report>()
        var next = 0
        state = state.copy(work = if (spec.demo) Work.DEMO else Work.TEST,
            page = Page.OUTPUT, pinned = null, live = null, message = null,
            completed = 0, requested = spec.count, summary = null)
        val started = System.nanoTime()
        try {
            coroutineScope {
                val ticker = launch {
                    while (isActive) {
                        delay(110)
                        active.firstOrNull()?.let { state = state.copy(live = it.snapshot()) }
                    }
                }
                try {
                    List(spec.parallel) {
                        launch {
                            while (isActive && next < spec.count) {
                                val meter = Meter(Meta(spec, ++serial, round, ++next))
                                active += meter
                                if (active.size == 1) state = state.copy(live = meter.snapshot())
                                val row = try { client.run(spec, meter) }
                                catch (_: CancellationException) { meter.snapshot(Phase.CANCELED) }
                                active.remove(meter)
                                results += row
                                state = state.copy(history = (listOf(row) + state.history).take(300),
                                    live = active.firstOrNull()?.snapshot(), completed = results.size)
                            }
                        }
                    }.joinAll()
                } finally {
                    ticker.cancel()
                }
            }
        } finally {
            if (spec.count > 1) {
                val duration = (System.nanoTime() - started) / 1e6
                state = state.copy(summary = Summary.from(round, spec.count, results, duration))
            }
        }
    }
}
