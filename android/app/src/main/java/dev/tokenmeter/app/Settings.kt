package dev.tokenmeter.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.tokenmeter.app.core.*

@Composable
private fun Field(
    label: String, text: String, onChange: (String) -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, keyboard: KeyboardType = KeyboardType.Ascii,
    max: Int = 256, obscure: Boolean = false, last: Boolean = false, placeholder: String = "",
    suffix: (@Composable () -> Unit)? = null
) {
    val manager = LocalFocusManager.current
    OutlinedTextField(
        value = text, onValueChange = { input ->
            val value = if (keyboard == KeyboardType.Number) input.filter { it in '0'..'9' }
                else input.filterNot { it == '\r' || it == '\n' }
            if (value.length <= max) onChange(value)
        },
        modifier = modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        visualTransformation = if (obscure) PasswordVisualTransformation() else VisualTransformation.None,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        placeholder = if (placeholder.isBlank()) null else { { Text(placeholder, fontSize = 13.sp, maxLines = 1) } },
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboard, autoCorrectEnabled = false,
            imeAction = if (last) ImeAction.Done else ImeAction.Next
        ),
        keyboardActions = KeyboardActions(
            onNext = { manager.moveFocus(FocusDirection.Next) },
            onDone = { manager.clearFocus() }
        ),
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
        shape = RoundedCornerShape(12.dp), trailingIcon = suffix
    )
}

@Composable
fun ConfigCard(
    f: Form, enabled: Boolean, update: (Form) -> Unit,
    chooseProtocol: () -> Unit, advanced: () -> Unit, fetch: () -> Unit
) {
    Sheet {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("接口配置", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Row(Modifier.clickable(enabled = enabled, onClick = advanced).heightIn(min = 34.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Tune, null, Modifier.size(16.dp), tint = accent())
                Text("高级选项", Modifier.padding(start = 4.dp), fontSize = 13.sp, color = accent())
            }
        }
        Spacer(Modifier.height(4.dp))
        Surface(
            onClick = chooseProtocol, enabled = enabled, color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
        ) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Hub, null, Modifier.size(19.dp), tint = accent())
                FitText(f.api.title, Modifier.padding(horizontal = 10.dp).weight(1f), 14, FontWeight.Medium)
                Icon(Icons.Outlined.ExpandMore, "切换接口", Modifier.size(20.dp), tint = dim())
            }
        }
        Spacer(Modifier.height(5.dp))
        Field("接口地址 · Base URL", f.address, { update(f.copy(address = it)) }, enabled = enabled,
            keyboard = KeyboardType.Uri, max = 2048)
        Spacer(Modifier.height(6.dp))
        Field("API Key · 仅本次使用", f.secret, { update(f.copy(secret = it)) },
            enabled = enabled, keyboard = KeyboardType.Password, max = 4096, obscure = true,
            placeholder = "免密服务可以留空",
            suffix = if (f.secret.isEmpty()) null else { {
                IconButton({ update(f.copy(secret = "")) }, enabled = enabled) {
                    Icon(Icons.Outlined.Close, "清除密钥", Modifier.size(18.dp))
                }
            } })
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Field("模型 ID", f.model, { update(f.copy(model = it)) }, Modifier.weight(1f), enabled,
                placeholder = "输入或获取模型")
            FilledTonalButton(
                onClick = fetch, enabled = enabled, modifier = Modifier.padding(top = 7.dp).height(55.dp),
                contentPadding = PaddingValues(horizontal = 18.dp), shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = soft(), contentColor = accent())
            ) { Text("获取", fontWeight = FontWeight.SemiBold) }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("输出上限", f.limit, { update(f.copy(limit = it)) }, Modifier.weight(1.24f), enabled, KeyboardType.Number, 6)
            Field("总次数", f.count, { update(f.copy(count = it)) }, Modifier.weight(1f), enabled, KeyboardType.Number, 3)
            Field("并发数", f.parallel, { update(f.copy(parallel = it)) }, Modifier.weight(1f), enabled, KeyboardType.Number, 2, last = true)
        }
        Spacer(Modifier.height(13.dp))
        HorizontalDivider(color = hairline())
        Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = advanced).padding(top = 14.dp, bottom = 1.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Outlined.Notes, null, Modifier.size(18.dp), tint = dim())
            Text("提示词", fontSize = 13.sp, modifier = Modifier.padding(horizontal = 8.dp))
            Text(f.prompt, Modifier.weight(1f), fontSize = 12.sp, color = dim(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Outlined.ChevronRight, "编辑提示词", Modifier.size(18.dp), tint = dim())
        }
    }
}

@Composable
private fun PopupPanel(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.imePadding().padding(horizontal = 16.dp, vertical = 20.dp).widthIn(max = 490.dp).fillMaxWidth(),
            shape = RoundedCornerShape(24.dp), color = panel()
        ) {
            Column(Modifier.padding(18.dp, 12.dp, 18.dp, 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    IconButton(close) { Icon(Icons.Outlined.Close, "关闭", Modifier.size(22.dp), tint = dim()) }
                }
                body()
            }
        }
    }
}

@Composable
fun ProtocolDialog(current: Api, close: () -> Unit, choose: (Api) -> Unit) {
    PopupPanel("选择接口", close) {
        Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState())) {
            Api.entries.forEach { api ->
                val active = current == api
                Surface(onClick = { choose(api) }, color = if (active) soft() else panel(), shape = RoundedCornerShape(13.dp)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(api.title, color = if (active) accent() else ink(), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(api.path.ifEmpty { "/models/{模型}:streamGenerateContent" }, color = dim(), fontSize = 11.sp)
                        }
                        if (active) Icon(Icons.Outlined.CheckCircle, "当前接口", tint = accent(), modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun OptionsDialog(form: Form, close: () -> Unit, apply: (Form) -> Unit) {
    var prompt by remember { mutableStateOf(form.prompt) }
    var timeout by remember { mutableStateOf(form.timeout) }
    var cap by remember { mutableStateOf(form.cap) }
    var usage by remember { mutableStateOf(form.requestUsage) }
    PopupPanel("高级选项", close) {
        Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("测试提示词", Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { prompt = DEFAULT_PROMPT }) { Text("恢复默认", fontSize = 13.sp) }
            }
            OutlinedTextField(prompt, { if (it.length <= 100000) prompt = it }, Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp), minLines = 4, maxLines = 7, textStyle = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            Field("单次请求超时（5 至 1800 秒）", timeout, { timeout = it }, keyboard = KeyboardType.Number, last = true, max = 4)
            if (form.api == Api.Chat) {
                Text("输出上限字段", Modifier.padding(top = 18.dp, bottom = 7.dp), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                for (option in Cap.entries) {
                    Row(Modifier.fillMaxWidth().clickable { cap = option }.heightIn(min = 41.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = cap == option, onClick = null)
                        Text(option.label, Modifier.padding(start = 10.dp), fontSize = 14.sp)
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 9.dp), color = hairline())
                Row(Modifier.clickable { usage = !usage }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("请求返回用量", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("stream_options.include_usage", fontSize = 12.sp, color = dim())
                    }
                    Switch(usage, onCheckedChange = { usage = it })
                }
                Text("如果接口拒绝此字段，可关闭它。没有用量时会显示估算值。", color = dim(), fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
        Button(onClick = { apply(form.copy(prompt = prompt, timeout = timeout, cap = cap, requestUsage = usage)) },
            enabled = prompt.isNotBlank() && (timeout.toIntOrNull() ?: 0) in 5..1800,
            modifier = Modifier.padding(top = 15.dp).fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(13.dp)) { Text("应用") }
    }
}

@Composable
fun ModelDialog(items: List<String>, close: () -> Unit, choose: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(items, query) { items.filter { it.contains(query.trim(), ignoreCase = true) } }
    PopupPanel("选择模型 · ${items.size}", close) {
        Field("搜索模型", query, { query = it }, last = true)
        Spacer(Modifier.height(10.dp))
        if (filtered.isEmpty()) Text("未找到匹配的模型", color = dim(), modifier = Modifier.padding(12.dp))
        LazyColumn(Modifier.weight(1f, false)) {
            items(filtered, key = { it }) { name ->
                Text(name, Modifier.fillMaxWidth().clickable { choose(name) }.padding(horizontal = 8.dp, vertical = 14.dp),
                    fontSize = 14.sp, lineHeight = 20.sp)
                HorizontalDivider(color = hairline())
            }
        }
    }
}

@Composable
fun Confirm(title: String, message: String, action: String, cancel: () -> Unit, ok: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Text(title, fontSize = 19.sp, fontWeight = FontWeight.SemiBold) },
        text = { Text(message) }, confirmButton = { TextButton(ok) { Text(action) } },
        dismissButton = { TextButton(cancel) { Text("取消") } })
}

@Composable
fun HelpDialog(close: () -> Unit) {
    PopupPanel("使用与指标说明", close) {
        Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState())) {
            listOf(
                "开始测试" to "选择协议，填入服务商的接口地址和密钥，再选择文本模型。只填域名时会补版本路径，也可粘贴完整接口地址。离线演示不发请求。真实测试可能产生费用，停止后已发出的请求仍可能计费。",
                "首字延迟" to "发出请求到首段非空正文的毫秒数，含网络、排队与此前的推理。含推理的首段时间可在详情中查看。",
            "生成速度" to "首批后的正文 token 数除以首批结束至末段正文的秒数。优先扣除首批报告的正文用量，否则按加权字符占比估算并标 ≈。这是客户端观察值。",
            "为什么生成速度是 —" to "每批从收到正文起合并 10 毫秒内的分片。少于 4 批、计时间隔不足 100 毫秒、单批占加权正文至少三分之一或非流式时，主卡显示端到端速度。该次不计入生成均速。",
                "端到端速度" to "总输出 token 数除以整个请求的秒数，包括首字等待。总输出可能含推理。曲线记录累计正文字数，轻触查看时间点。",
                "用量与估算" to "优先使用接口返回的用量。≈ 表示估算值，按每 4 个 ASCII 字符约 1 个 token，其他字符每个约 1 个。实际分词可能有较大差异。",
                "批量测试" to "总次数已经包括并发。均速按有效样本取平均，首字 P95 使用有首字数据的成功记录，总吞吐按成功输出总数除以整轮实际秒数。",
                "隐私" to "核对域名后再输入密钥。只向所填地址请求，不跟随重定向。设置和最近 300 条记录仅在当前会话保存。CSV 不含提示词、正文、密钥或错误详情。"
            ).forEach { (head, detail) ->
                Text(head, Modifier.padding(top = 12.dp, bottom = 4.dp), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(detail, fontSize = 13.sp, lineHeight = 20.sp, color = dim())
            }
        }
    }
}
