package dev.tokenmeter.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tokenmeter.app.core.Page
import dev.tokenmeter.app.core.Report

val Teal = Color(0xFF007C70)
val StopColor = Color(0xFFB4443C)
private val MainLight = lightColorScheme(
    primary = Color(0xFF00766A), onPrimary = Color.White,
    primaryContainer = Color(0xFFE3F5F1), onPrimaryContainer = Color(0xFF075F55),
    background = Color(0xFFF2F6F8), onBackground = Color(0xFF152E38),
    surface = Color.White, surfaceContainer = Color.White, surfaceContainerHigh = Color.White,
    onSurface = Color(0xFF152E38), onSurfaceVariant = Color(0xFF607782),
    surfaceVariant = Color(0xFFF5F8FA), outline = Color(0xFFCFDCE1), outlineVariant = Color(0xFFE0E8EB)
)
private val MainDark = darkColorScheme(
    primary = Color(0xFF6CDAC5), onPrimary = Color(0xFF073A32),
    primaryContainer = Color(0xFF10433E), onPrimaryContainer = Color(0xFF94F0DC),
    background = Color(0xFF0C181F), onBackground = Color(0xFFE7F0F3),
    surface = Color(0xFF16262E), surfaceContainer = Color(0xFF182A33), surfaceContainerHigh = Color(0xFF1B2D36),
    onSurface = Color(0xFFE7F0F3), onSurfaceVariant = Color(0xFFA5B8C1),
    surfaceVariant = Color(0xFF20343E), outline = Color(0xFF3B525D), outlineVariant = Color(0xFF2A414A)
)

@Composable fun AppTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) MainDark else MainLight, content = content)

@Composable fun dim() = MaterialTheme.colorScheme.onSurfaceVariant
@Composable fun ink() = MaterialTheme.colorScheme.onSurface
@Composable fun accent() = MaterialTheme.colorScheme.primary
@Composable fun panel() = MaterialTheme.colorScheme.surface
@Composable fun soft() = MaterialTheme.colorScheme.primaryContainer
@Composable fun hairline() = MaterialTheme.colorScheme.outlineVariant

@Composable
fun Sheet(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 15.dp),
        shape = RoundedCornerShape(20.dp), color = panel(), border = BorderStroke(1.dp, hairline())
    ) {
        Column(Modifier.fillMaxWidth().padding(15.dp), content = content)
    }
}

@Composable
fun FitText(
    text: String, modifier: Modifier = Modifier, size: Int, weight: FontWeight = FontWeight.Normal,
    color: Color = ink(), min: Int = 11
) {
    var font by remember(text.length, size) { mutableIntStateOf(size) }
    Text(text, modifier = modifier, fontSize = font.sp, lineHeight = (font * 1.16f).sp, maxLines = 1,
        fontWeight = weight, softWrap = false, overflow = TextOverflow.Ellipsis, color = color,
        onTextLayout = { if (it.hasVisualOverflow && font > min) font-- })
}

@Composable
fun Pulse(modifier: Modifier, color: Color, thickness: Float) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(w * .05f, h * .54f); lineTo(w * .26f, h * .54f)
            lineTo(w * .39f, h * .15f); lineTo(w * .57f, h * .85f)
            lineTo(w * .73f, h * .42f); lineTo(w * .95f, h * .42f)
        }
        drawPath(p, color, style = Stroke(thickness.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun Hero(r: Report?, status: String) {
    val pale = Color(0xFFC1EFE6)
    val overall = r?.showOverall == true
    Box(Modifier.fillMaxWidth().padding(horizontal = 15.dp).clip(RoundedCornerShape(23.dp))
        .background(Brush.linearGradient(listOf(Color(0xFF075753), Color(0xFF008376), Color(0xFF008F7C))))) {
        Canvas(Modifier.matchParentSize()) {
            val c = Offset(size.width * .92f, size.height * .13f)
            for (k in 1..3) drawCircle(Color.White.copy(alpha = .053f), size.width * (.11f * k), c, style = Stroke(1.dp.toPx()))
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 19.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Bolt, null, Modifier.size(18.dp), tint = Color(0xFF9CF4DC))
                Text(if (overall) "端到端速度" else "生成速度", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                Row(Modifier.clip(CircleShape).background(Color.White.copy(alpha = .14f))
                    .padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(if (r?.error != null) Color(0xFFFFB4A5) else Color(0xFF9BFFE1)))
                    Spacer(Modifier.width(6.dp))
                    Text(status, fontSize = 11.sp, color = Color.White, lineHeight = 14.sp, maxLines = 1)
                }
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 51.dp), contentAlignment = Alignment.CenterEnd) {
                Pulse(Modifier.fillMaxWidth(.30f).height(34.dp), Color(0x808CEBD9), 1.9f)
                Row(Modifier.fillMaxWidth().padding(end = 92.dp), verticalAlignment = Alignment.CenterVertically) {
                    FitText((if (overall) r?.fullRate else r?.rate) ?: "—", Modifier.weight(1f, fill = false), 40, FontWeight.Bold, Color.White, 19)
                    Text("tok/s", Modifier.padding(start = 7.dp, top = 15.dp), color = pale, fontSize = 15.sp)
                }
            }
            HorizontalDivider(color = Color.White.copy(alpha = .20f))
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                listOf(
                    Triple("首字延迟", r?.delay ?: "—", "ms"),
                    if (overall) Triple("生成速度", "—", "tok/s") else Triple("端到端速度", r?.fullRate ?: "—", "tok/s"),
                    Triple("总耗时", r?.seconds ?: "—", "s")
                ).forEachIndexed { index, (label, value, unit) ->
                    if (index != 0) Box(Modifier.width(1.dp).height(26.dp).background(Color.White.copy(.2f)))
                    Column(Modifier.weight(if (index == 1) 1.18f else 1f).padding(start = if (index == 0) 0.dp else 13.dp)) {
                        Text(label, fontSize = 11.sp, lineHeight = 15.sp, color = pale, maxLines = 1)
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FitText(value, Modifier.weight(1f, false), 18, FontWeight.SemiBold, Color.White, 10)
                            Text(unit, Modifier.padding(start = 4.dp, top = 2.dp), color = pale, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PageTabs(page: Page, total: Int, select: (Page) -> Unit) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
        .padding(horizontal = 15.dp, vertical = 8.dp).clip(RoundedCornerShape(15.dp))
        .background(if (isSystemInDarkTheme()) Color(0xFF13252F) else Color(0xFFE6EDF0)).padding(4.dp)) {
        for (p in Page.entries) {
            val active = p == page
            val tint = if (active) accent() else dim()
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(11.dp)).background(if (active) panel() else Color.Transparent)
                    .clickable(role = androidx.compose.ui.semantics.Role.Tab) { select(p) }
                    .heightIn(min = 39.dp).padding(horizontal = 3.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
            ) {
                val icon = when (p) {
                    Page.SETUP -> Icons.Outlined.Tune
                    Page.OUTPUT -> Icons.Outlined.Insights
                    Page.HISTORY -> Icons.Outlined.History
                }
                Icon(icon, null, Modifier.size(17.dp), tint)
                Spacer(Modifier.width(5.dp))
                FitText(p.title + if (p == Page.HISTORY && total > 0) " $total" else "",
                    Modifier.weight(1f, false), 13, if (active) FontWeight.Bold else FontWeight.Medium, tint)
            }
        }
    }
}
