package dev.tokenmeter.app

import android.app.Application
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.tokenmeter.app.core.*
import dev.tokenmeter.app.core.State as ScreenState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class MeterModel(application: Application) : AndroidViewModel(application) {
    val session = Session(viewModelScope)
    private var export: List<Report> = emptyList()
    fun prepare() { export = session.states.value.history }
    fun save(uri: Uri?) {
        val rows = export
        export = emptyList()
        if (uri == null) return
        if (rows.isEmpty()) {
            session.notify("原会话已结束，请重新测试后导出。")
            return
        }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                try {
                    val resolver = getApplication<Application>().contentResolver
                    val stream = resolver.openOutputStream(uri, "wt") ?: return@withContext false
                    Csv.write(stream, rows)
                    true
                } catch (_: Exception) { false }
            }
            session.notify(if (saved) "已导出 ${rows.size} 条测速记录。" else "无法写入文件，请选择其他保存位置。")
        }
    }
}

class MainActivity : ComponentActivity() {
    private val model: MeterModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme { TokenMeter(model) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TokenMeter(model: MeterModel) {
    val session = model.session
    val state by session.states.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val snack = remember { SnackbarHostState() }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var dialog by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv"), model::save)
    val resetPosition = {
        focus.clearFocus()
        scope.launch { scroll.scrollToItem(0) }
        Unit
    }
    fun start(demo: Boolean) {
        resetPosition()
        preview = false
        session.begin(demo = demo)
    }

    LaunchedEffect(state.page) { scroll.scrollToItem(0) }
    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snack.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Short)
        session.notify(null)
    }
    BackHandler(enabled = state.page != Page.SETUP && dialog.isEmpty() && state.models == null && state.warning == null) {
        session.page(Page.SETUP)
    }
    if (state.page == Page.SETUP && state.busy && dialog.isEmpty()) {
        BackHandler { dialog = "exit" }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .statusBarsPadding().navigationBarsPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            val split = maxWidth >= 684.dp
            val short = split && maxHeight < 400.dp
            val action: () -> Unit = { if (state.busy) session.stop() else start(false) }
            Row(Modifier.widthIn(max = 1140.dp).fillMaxSize()) {
                if (split) {
                    Column(Modifier.weight(.46f).fillMaxHeight()) {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                            Header(state.busy, { start(true) }, { dialog = "help" })
                            Hero(state.current, state.status)
                            if (!short) {
                                state.summary?.let { BatchCard(it) }
                            }
                        }
                        if (!keyboard || state.busy) ActionBar(state, action)
                    }
                }
                Column(Modifier.weight(if (split) .54f else 1f).fillMaxHeight()) {
                    if (!split && (!keyboard || state.testing)) Header(state.busy, { start(true) }, { dialog = "help" })
                    Box(Modifier.weight(1f)) {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            state = scroll,
                            contentPadding = PaddingValues(bottom = 18.dp)
                        ) {
                            if (!split) item(key = "hero") { Hero(state.current, state.status) }
                            stickyHeader(key = "pages") {
                                PageTabs(state.page, state.history.size) {
                                    resetPosition()
                                    session.page(it)
                                }
                            }
                            when (state.page) {
                                Page.SETUP -> item("settings") {
                                    ConfigCard(state.form, !state.busy, session::edit,
                                        { dialog = "protocol" }, { dialog = "advanced" }) {
                                        focus.clearFocus()
                                        session.begin(list = true)
                                    }
                                }
                                Page.OUTPUT -> {
                                    if (state.pinned != null && state.testing) item {
                                        TextButton({ session.pin(null) }, modifier = Modifier.padding(start = 12.dp)) {
                                            Text("返回实时测速")
                                        }
                                    }
                                    item("output") {
                                        OutputCard(state.current, preview, { preview = it }, { start(true) }, short)
                                    }
                                    if (!split || short) state.summary?.let { item("summary") { BatchCard(it) } }
                                }
                                Page.HISTORY -> {
                                    item("historyTitle") {
                                        HistoryBar(state.history.size, !state.busy, {
                                            model.prepare()
                                            try {
                                                export.launch("TokenMeter-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".csv")
                                            } catch (_: Exception) {
                                                model.save(null)
                                                session.notify("未找到文件选择器，无法保存 CSV。")
                                            }
                                        }) { dialog = "clear" }
                                    }
                                    if (!split || short) state.summary?.let { item("summary") { BatchCard(it) } }
                                    if (state.history.isEmpty()) item { HistoryEmpty(state.busy) { start(true) } }
                                    else items(state.history, key = { it.meta.id }) { row ->
                                        Record(row) {
                                            preview = false
                                            session.pin(row.meta.id)
                                        }
                                    }
                                }
                            }
                        }
                        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
                    }
                    if (!split && (!keyboard || state.busy)) ActionBar(state, action)
                }
            }
        }
    }
    val close = { dialog = "" }
    when (dialog) {
        "protocol" -> ProtocolDialog(state.form.api, close) { session.edit(state.form.switchTo(it)); close() }
        "advanced" -> OptionsDialog(state.form, close) { session.edit(it); close() }
        "help" -> HelpDialog(close)
        "clear" -> Confirm("清空测速记录？", "这会清除本次会话的全部记录，已导出的文件会保留。", "清空", close) {
            session.clear()
            close()
        }
        "exit" -> Confirm("停止当前任务？", "停止后不再发出排队中的请求，已发出的请求仍可能计费。", "停止", close) {
            session.stop()
            close()
        }
    }
    state.models?.let { models ->
        ModelDialog(models, session::closeModels) {
            session.edit(state.form.copy(model = it))
            session.closeModels()
        }
    }
    state.warning?.let {
        Confirm("确认请求", it, "继续", { session.answer(false) }) { session.answer(true) }
    }
}

@Composable
private fun Header(busy: Boolean, demo: () -> Unit, help: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 17.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(Teal), contentAlignment = Alignment.Center) {
            Pulse(Modifier.size(22.dp), Color.White, 2.3f)
        }
        Spacer(Modifier.width(9.dp))
        FitText("TokenMeter", Modifier.weight(1f), 21, FontWeight.Bold)
        TextButton(onClick = demo, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Icon(Icons.Outlined.PlayCircleOutline, null, Modifier.size(17.dp))
            Spacer(Modifier.width(4.dp))
            Text("离线演示", fontSize = 13.sp)
        }
        IconButton(onClick = help, modifier = Modifier.size(44.dp)) {
            Icon(Icons.AutoMirrored.Outlined.HelpOutline, "指标说明", tint = dim(), modifier = Modifier.size(21.dp))
        }
    }
}

@Composable
private fun ActionBar(s: ScreenState, onClick: () -> Unit) {
    Surface(color = panel(), shadowElevation = 4.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp, 9.dp, 16.dp, 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val label = when (s.work) {
                Work.READY -> s.form.cost
                Work.TEST -> "已完成 ${s.completed} / ${s.requested} 次请求  ·  并发 ${s.form.parallel}"
                Work.MODELS -> "正在获取模型列表"
                Work.DEMO -> "手机本地模拟，无网络请求和费用"
            }
            Text(label, fontSize = 11.sp, color = dim(), lineHeight = 15.sp, maxLines = 2)
            Spacer(Modifier.height(6.dp))
            Button(
                onClick, Modifier.fillMaxWidth().heightIn(min = 49.dp),
                shape = RoundedCornerShape(15.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (s.busy) StopColor else Teal, contentColor = Color.White)
            ) {
                Icon(if (s.busy) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null, Modifier.size(23.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (s.busy) "停止" else "开始测速", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
