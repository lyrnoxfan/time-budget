package dev.screentime

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import dev.screentime.core.*
import kotlinx.coroutines.*
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    private var refresh by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); refresh++ }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repo = (application as TimeApp).usage
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF286044), background = Color(0xFFF7F8F3))) {
                var selected by remember { mutableIntStateOf(0) }
                var offset by remember { mutableLongStateOf(0) }
                var state by remember { mutableStateOf(UsageView()) }
                var targetRule by remember { mutableStateOf<String?>(null) }
                var ruleLaunch by remember { mutableIntStateOf(0) }
                val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                val scope = rememberCoroutineScope()
                val end = LocalDate.now().minusDays(offset)
                val start = periodStart(end, when(selected) { 2 -> Period.WEEK; 3 -> Period.MONTH; else -> Period.DAY })
                LaunchedEffect(refresh, start, end) {
                    state = UsageView(loading = true)
                    state = try { withContext(Dispatchers.IO) {
                        val collected = repo.collect()
                        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        val apps = packageManager.queryIntentActivities(intent, 0).associate { ri ->
                            ri.activityInfo.packageName to AppRow(ri.loadLabel(packageManager).toString(), ri.loadIcon(packageManager))
                        }
                        UsageView(repo.permitted(), collected, repo.read(start,end), loading=false, apps = apps)
                    } } catch (e: CancellationException) { throw e } catch (_: Exception) { UsageView(loading=false,error=true) }
                }
                val rows = state.rows
                val d = rows.filter { it.pkg == Usage.DEVICE }
                val coverage = rows.filter { it.pkg == Usage.COVERAGE }.sumOf { it.ms }
                val rankings = rows.asSequence().filterNot { it.pkg.startsWith('@') }.groupBy { it.pkg }
                val all = (rankings.keys + state.apps.keys).sortedByDescending { pkg -> rankings[pkg]?.sumOf { it.ms } ?: 0 }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding(), state = listState, contentPadding=PaddingValues(20.dp), verticalArrangement=Arrangement.spacedBy(14.dp)) {
                        item {
                            Text("时光预算", style=MaterialTheme.typography.headlineMedium)
                            Text("本机用量 · 只读取前台时长事件，不读取应用内容")
                            if (!state.allowed && !state.loading && !state.error) {
                                Text("当前没有使用情况访问权限。历史记录仍保留。")
                                Button(onClick = { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }) { Text("打开使用情况访问设置") }
                            }
                            if (state.error) Text("读取失败，请重试。")
                            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (state.allowed && !state.collected) Text("本次没有完成采集，显示已有记录。")
                            TextButton(onClick = { refresh++ }) { Text("刷新") }
                            Controls(application as TimeApp, refresh, targetRule, ruleLaunch, state.apps.mapValues { it.value.name })
                        }
                        item {
                            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                listOf("今日","昨日","本周","本月").forEachIndexed { i,label -> FilterChip(selected == i, { selected=i; offset=if(i==1) 1 else 0 }, { Text(label) }) }
                            }
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                TextButton(onClick={ offset++ }) { Text("前一天") }
                                Text(if (start == end) end.toString() else "$start 至 $end", Modifier.weight(1f))
                                TextButton(onClick={ offset-- }, enabled=offset>0) { Text("后一天") }
                            }
                        }
                        item {
                            Text("设备活跃使用（估算）",style=MaterialTheme.typography.titleMedium)
                            Text(if (coverage == 0L) "暂无可用估算" else format(d.sumOf { it.ms }),style=MaterialTheme.typography.headlineLarge)
                            Text("亮屏：${rows.filter { it.pkg == Usage.SCREEN }.takeIf { it.isNotEmpty() }?.let { format(it.sumOf { s -> s.ms }) } ?: "暂无记录"}")
                            Text("活跃使用为亮屏且解锁时有前台应用的区间；分屏不重复累计设备用量。未采集或无法判定的区间不计入。")
                        }
                        if (d.isNotEmpty()) item {
                            Text("小时分布",style=MaterialTheme.typography.titleMedium)
                            val hours = d.groupBy { it.hour }.mapValues { (_,v) -> v.sumOf { it.ms } }
                            val max = hours.values.maxOrNull()?.coerceAtLeast(1) ?: 1
                            hours.toSortedMap().forEach { (hour,value) ->
                                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                    Text("%02d:00".format(hour)); LinearProgressIndicator(progress={value.toFloat()/max},modifier=Modifier.weight(1f)); Text(format(value))
                                }
                            }
                        }
                        item { Text("应用排行", style=MaterialTheme.typography.titleMedium) }
                        items(all, key={it}) { pkg ->
                            val app = state.apps[pkg]
                            val slices = rankings[pkg]
                            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                app?.icon?.let { icon ->
                                    val image = remember(icon) { icon.toBitmap(80,80).asImageBitmap() }
                                    Image(image,null,Modifier.size(38.dp))
                                }
                                Column(Modifier.weight(1f)) { Text(app?.name ?: pkg); Text(pkg,style=MaterialTheme.typography.bodySmall) }
                                Column(horizontalAlignment=Alignment.End) {
                                    Text(slices?.let { format(it.sumOf { s -> s.ms }) } ?: "暂无记录")
                                    if (slices != null) Text("前台进入 ${slices.sumOf { it.entries }} 次",style=MaterialTheme.typography.bodySmall)
                                    if (app != null && pkg != packageName) TextButton(onClick = {
                                        targetRule = pkg
                                        ruleLaunch++
                                        scope.launch { listState.scrollToItem(0) }
                                    }) { Text("设置限额") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
private data class AppRow(val name:String,val icon:Drawable?)
private data class UsageView(val allowed:Boolean=false, val collected:Boolean=false,val rows:List<Slice> = emptyList(),val loading:Boolean=true,val error:Boolean=false,val apps: Map<String,AppRow> = emptyMap())
private fun format(ms:Long): String = if (ms >= 60_000) "${ms/3_600_000} 小时 ${(ms/60_000)%60} 分" else "${ms/1000} 秒"
