package dev.tokenmeter.app

import android.graphics.Paint
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tokenmeter.app.core.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

@Composable
fun OutputCard(row: Report?, preview: Boolean, change: (Boolean) -> Unit, demo: () -> Unit, compact: Boolean) {
    Sheet {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("本次输出", Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
            if (row != null) {
                Text("${row.chars} 字符", color = dim(), fontSize = 12.sp)
                Spacer(Modifier.width(8.dp))
                Tag(when {
                    row.meta.demo -> "模拟数据"
                    row.error != null -> "不参与统计"
                    row.live && row.chars == 0 -> "等待中"
                    row.estimated -> "正文估算"
                    else -> "接口用量"
                })
            }
        }
        if (row == null) {
            Empty("开始测速后查看输出和曲线", demo)
            return@Sheet
        }
        val meta = row.meta
        Text(
            if (meta.demo) "#${meta.id} · 离线演示" else "#${meta.id} · ${meta.model} · ${meta.host}",
            Modifier.padding(top = 6.dp), color = dim(), fontSize = 12.sp,
            lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        if (row.error != null) {
            val error = MaterialTheme.colorScheme.error
            SelectionContainer {
                Text(row.error, Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(12.dp))
                    .background(error.copy(alpha = .09f)).padding(14.dp), fontSize = 14.sp, color = error, lineHeight = 22.sp)
            }
            if (row.chars == 0) {
                Text("输入 ${row.input ?: "—"}  ·  输出 ${row.outputText}  ·  推理 ${row.reasoning ?: "—"}  tokens",
                    Modifier.padding(top = 12.dp), color = dim(), fontSize = 13.sp, lineHeight = 19.sp)
                if (meta.effort.isNotEmpty()) Text("请求推理强度  ${meta.effort}",
                    Modifier.padding(top = 7.dp), color = dim(), fontSize = 12.sp)
                return@Sheet
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("接收曲线", "正文预览").forEachIndexed { i, label ->
                val on = (i == 1) == preview
                Box(Modifier.clip(RoundedCornerShape(11.dp)).background(if (on) soft() else Color.Transparent)
                    .clickable { change(i == 1) }.padding(horizontal = 12.dp, vertical = 9.dp)) {
                    Text(label, fontSize = 13.sp, color = if (on) accent() else dim(), fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
        if (row.points.isEmpty()) {
            Box(Modifier.fillMaxWidth().height(134.dp), contentAlignment = Alignment.Center) {
                if (row.live) CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 3.dp)
                else Pulse(Modifier.size(52.dp, 28.dp), dim(), 1.7f)
            }
        } else if (preview) {
            val position = rememberScrollState()
            LaunchedEffect(row.chars, row.meta.id, row.live) {
                if (row.live) position.scrollTo(position.maxValue)
            }
            SelectionContainer {
                Text(row.preview, Modifier.padding(vertical = 12.dp).fillMaxWidth().heightIn(min = 116.dp, max = 280.dp)
                    .verticalScroll(position), fontSize = 14.sp, lineHeight = 23.sp)
            }
        } else Plot(row, compact)
        if (row.note.isNotBlank() && row.error == null) Text(row.note, Modifier.padding(bottom = 10.dp), color = dim(), fontSize = 12.sp, lineHeight = 18.sp)
        HorizontalDivider(color = hairline())
        Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Stat("输入", row.input?.toString() ?: "—")
            Stat("输出", row.outputText)
            Stat("推理", row.reasoning?.toString() ?: "—")
            Stat("正文", row.answer?.let { (if (row.estimated) "≈" else "") + it } ?: "—")
        }
        var details by remember { mutableStateOf(false) }
        Row(Modifier.padding(top = 11.dp).fillMaxWidth().clickable { details = !details }.heightIn(min = 32.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("单位为 token", Modifier.weight(1f), fontSize = 11.sp, color = dim())
            Text("请求详情", fontSize = 12.sp, color = accent())
            Icon(if (details) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = accent(), modifier = Modifier.size(17.dp))
        }
        if (details) {
            val fields = listOf(
                "接口类型" to row.meta.api.title,
                "接口主机" to row.meta.host,
                "本轮序号" to "第 ${meta.batch} 轮，第 ${meta.index} 次",
                "并发数" to meta.parallel.toString(),
                "输出上限" to meta.limit.toString(),
                "请求推理强度" to meta.effort.ifBlank { "未指定" },
                "首段（含推理）" to (row.firstAny.format(0) + " ms"),
                "首段正文" to (row.delay + " ms"),
                "最后正文" to (row.last.format(0) + " ms"),
                "正文批数" to row.sample.batches.toString(),
                "首批结束" to (row.sample.firstEnd.format(0) + " ms"),
                "首批 / 最大批" to "${row.sample.firstChars} / ${row.sample.maxChars} 字符",
                "生成速度依据" to row.sample.basis,
                "结束原因" to row.reason.ifBlank { row.status }
            )
            fields.forEach { (label, value) ->
                Row(Modifier.padding(vertical = 4.dp)) {
                    Text(label, Modifier.width(115.dp), color = dim(), fontSize = 12.sp)
                    Text(value, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun Plot(r: Report, compact: Boolean) {
    val muted = dim()
    val grid = hairline()
    val green = accent()
    val backdrop = panel()
    val top = ceil(r.chars / 4.0).coerceAtLeast(1.0) * 4
    val span = max(100.0, r.elapsed)
    var selection by remember(r.meta.id) { mutableStateOf<Float?>(null) }
    val point = selection?.let { fraction -> r.points.minByOrNull { abs(it.ms - fraction * span) } }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    Column(Modifier.padding(top = 9.dp)) {
        Canvas(Modifier.fillMaxWidth().height(if (compact) 106.dp else 153.dp).semantics {
            contentDescription = "累计接收 ${r.chars} 个字符，总耗时 ${r.seconds} 秒"
        }.pointerInput(r.meta.id) {
            detectTapGestures { hit ->
                val x = (hit.x - 38.dp.toPx()) / (size.width - 52.dp.toPx()).coerceAtLeast(1f)
                selection = x.coerceIn(0f, 1f)
            }
        }) {
            val x0 = 38.dp.toPx()
            val x1 = size.width - 14.dp.toPx()
            val y0 = 10.dp.toPx()
            val y1 = size.height - 23.dp.toPx()
            val w = x1 - x0
            val h = y1 - y0
            if (w <= 0f || h <= 0f) return@Canvas
            paint.color = muted.toArgb()
            paint.textSize = 10.dp.toPx()
            paint.textAlign = Paint.Align.RIGHT
            for (i in 0..4) {
                val y = y1 - h * i / 4
                drawLine(grid, Offset(x0, y), Offset(x1, y), 1.dp.toPx())
                val count = (i * top / 4).roundToInt()
                val label = if (count > 99999) "${count / 1000}k" else count.toString()
                drawContext.canvas.nativeCanvas.drawText(label, x0 - 7.dp.toPx(), y + 3.dp.toPx(), paint)
            }
            paint.textAlign = Paint.Align.CENTER
            val steps = if (w < 220.dp.toPx() || span >= 100000) 3 else 4
            for (i in 0..steps) {
                val seconds = span * i / steps / 1000.0
                val t = if (i == 0) "0" else seconds.format(if (span < 1000) 2 else if (span < 100000) 1 else 0)
                val label = "$t s"
                val x = min(x0 + w * i / steps, size.width - paint.measureText(label) / 2)
                drawContext.canvas.nativeCanvas.drawText(label, x, size.height - 5.dp.toPx(), paint)
            }
            fun location(m: Mark) = Offset(x0 + w * (m.ms / span).toFloat().coerceIn(0f, 1f), y1 - h * (m.chars / top).toFloat())
            val path = Path().apply {
                moveTo(x0, y1)
                var y = y1
                r.points.forEach { mark ->
                    val p = location(mark)
                    lineTo(p.x, y)
                    lineTo(p.x, p.y)
                    y = p.y
                }
                lineTo(x1, y)
            }
            val area = Path().apply { addPath(path); lineTo(x1, y1); close() }
            drawPath(area, Brush.verticalGradient(listOf(green.copy(.22f), green.copy(.01f))))
            drawPath(path, green, style = Stroke(1.9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val pos = location(point ?: r.points.last())
            if (point != null) drawLine(green.copy(.4f), Offset(pos.x, y0), Offset(pos.x, y1), 1.dp.toPx())
            drawCircle(green, 4.3.dp.toPx(), pos)
            drawCircle(backdrop, 2.1.dp.toPx(), pos)
        }
        Text(point?.let { "${(it.ms / 1000).format(3)} 秒 · 累计 ${it.chars} 字符" } ?: "累计正文字符数 · 轻触曲线查看时间点",
            Modifier.padding(top = 4.dp, bottom = 9.dp), color = if (point == null) dim() else green,
            fontSize = 11.sp, lineHeight = 15.sp)
    }
}

@Composable
private fun RowScope.Stat(label: String, value: String, highlight: Boolean = false) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
        Text(label, color = dim(), fontSize = 11.sp, lineHeight = 16.sp, maxLines = 1)
        Spacer(Modifier.height(4.dp))
        FitText(value, Modifier.fillMaxWidth(), 15, FontWeight.SemiBold, if (highlight) accent() else ink())
    }
}

@Composable
private fun Tag(text: String, error: Boolean = false) {
    val color = if (error) MaterialTheme.colorScheme.error else accent()
    Text(text, Modifier.clip(CircleShape).background(color.copy(alpha = .095f)).padding(horizontal = 9.dp, vertical = 4.dp),
        fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, color = color, fontWeight = FontWeight.Medium)
}

@Composable
fun BatchCard(summary: Summary) {
    Sheet(Modifier.padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("第 ${summary.batch} 轮汇总", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Tag("${summary.success} / ${summary.requested} 成功")
        }
        Spacer(Modifier.height(12.dp))
        Row {
            Stat("均速 tok/s", summary.mean.format(1, summary.estimated), true)
            Stat("首字 P95 ms", summary.p95.format(0))
            Stat("总吞吐 tok/s", summary.throughput.format(1, summary.totalEst))
        }
        Text("已结束 ${summary.completed} 次 · 有效速度样本 ${summary.valid} 次", Modifier.padding(top = 10.dp), color = dim(), fontSize = 11.sp)
    }
}

@Composable
fun HistoryBar(count: Int, enabled: Boolean, export: () -> Unit, clear: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 17.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("测试记录", Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        TextButton(onClick = clear, enabled = enabled && count > 0) { Text("清空", fontSize = 13.sp) }
        TextButton(onClick = export, enabled = enabled && count > 0) {
            Icon(Icons.Outlined.FileDownload, null, Modifier.size(18.dp))
            Text("导出 CSV", Modifier.padding(start = 4.dp), fontSize = 13.sp)
        }
    }
}

@Composable
private fun Empty(text: String, demo: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(vertical = 25.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Pulse(Modifier.size(70.dp, 34.dp), accent().copy(.6f), 2.4f)
        Text(text, Modifier.padding(top = 13.dp), fontSize = 13.sp, color = dim())
        if (demo != null) TextButton(onClick = demo) { Text("试试离线演示") }
    }
}

@Composable
fun HistoryEmpty(busy: Boolean, demo: () -> Unit) {
    Sheet { Empty(if (busy) "测试结束后会显示记录" else "当前会话还没有记录", if (busy) null else demo) }
}

@Composable
fun Record(r: Report, view: () -> Unit) {
    val stamp = remember(r.started) { DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
        .format(Instant.ofEpochMilli(r.started).atZone(ZoneId.systemDefault())) }
    Surface(onClick = view, modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp).padding(top = 10.dp),
        color = panel(), shape = RoundedCornerShape(17.dp), border = BorderStroke(1.dp, hairline())) {
        Column(Modifier.padding(15.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("#${r.meta.id}", fontSize = 12.sp, color = dim())
                Text(r.meta.model, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Tag(r.status, r.error != null)
                Icon(Icons.Outlined.ChevronRight, "查看详情", Modifier.size(17.dp), tint = dim())
            }
            Text("$stamp  ·  第 ${r.meta.batch} 轮  ·  ${r.meta.host}", Modifier.padding(top = 4.dp), fontSize = 11.sp, color = dim(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            if (r.error == null) {
                Row {
                    Stat("生成 tok/s", r.rate, true)
                    Stat("首字 ms", r.delay)
                    Stat("总耗时 s", r.seconds)
                    Stat("输出", r.outputText)
                }
            } else Text(r.error, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
