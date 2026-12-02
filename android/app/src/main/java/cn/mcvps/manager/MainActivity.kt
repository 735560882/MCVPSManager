package cn.mcvps.manager

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private val model by viewModels<MonitorModel>()
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme(colorScheme = Palette) { Manager(model) {
            if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } } }
    }

    override fun onStart() {
        super.onStart()
        model.foreground(true)
    }

    override fun onStop() {
        model.foreground(false)
        super.onStop()
    }
}

private val Mint = Color(0xFF83DFC4)
private val Blue = Color(0xFF8ABBFF)
private val Warn = Color(0xFFFFC477)
private val Danger = Color(0xFFFFAAA1)
private val Palette = darkColorScheme(primary = Mint, onPrimary = Color(0xFF002119), secondary = Blue,
    background = Color(0xFF101518), surface = Color(0xFF101518), surfaceVariant = Color(0xFF212A30),
    error = Danger)

@Composable
private fun Manager(model: MonitorModel, requestNotifications: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val pages = listOf("总览", "带宽", "游戏", "系统", "日志", "设置")
    var page by rememberSaveable { mutableIntStateOf(0) }
    var configure by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    LaunchedEffect(page, state.authenticated, configure) {
        model.logConfig(state.authenticated && page == 4 && !configure)
    }
    Scaffold(
        topBar = {
            Column(Modifier.statusBarsPadding().fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("MC VPS Manager", style = MaterialTheme.typography.headlineSmall)
                if (state.authenticated) Text(state.connection,
                    color = if (state.connection == "实时连接已建立") Mint else Warn,
                    style = MaterialTheme.typography.labelMedium)
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
            }
        },
        bottomBar = {
            if (state.authenticated && !configure) {
                NavigationBar {
                    pages.forEachIndexed { index, title ->
                        val glyphs = listOf("◉", "↕", "◇", "▤", "≡", "⚙")
                        NavigationBarItem(selected = page == index, onClick = { page = index },
                            icon = { Text(glyphs[index]) }, label = { Text(title, maxLines = 1) })
                    }
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding()) {
            if (!state.authenticated || configure) {
                Login(model, state.busy, configure) { configure = false; page = 0 }
            } else {
                val system = state.frame.obj("system")
                val game = state.frame.obj("minecraft")
                if (page == 4) Logs(state, model)
                else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (page) {
                        0 -> Overview(system, game, state.points)
                        1 -> Bandwidth(system.obj("network"), state, model)
                        2 -> Game(game, model, state.busy) { text, action -> confirm = text to action }
                        3 -> SystemPanel(system, game)
                        5 -> Preferences(model, requestNotifications, { configure = true }) {
                            confirm = "清除本机保存的认证密钥并退出？" to { model.logout(); page = 0 }
                        }
                    }
                }
            }
        }
    }
    confirm?.let { (message, action) ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("确认操作") },
            text = { Text(message) }, dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } },
            confirmButton = { Button(onClick = { confirm = null; action() }) { Text("确认") } })
    }
    if (state.message.isNotBlank()) {
        AlertDialog(onDismissRequest = { model.show("") }, title = { Text("服务器消息") },
            text = { Text(state.message, Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { model.show("") }) { Text("关闭") } })
    }
}

@Composable
private fun Login(model: MonitorModel, busy: Boolean, editing: Boolean, close: () -> Unit) {
    var url by rememberSaveable { mutableStateOf(model.settings.url) }
    var secret by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(if (editing) "服务器配置" else "登录管理服务", style = MaterialTheme.typography.headlineSmall)
        Text("使用 VPS 部署时生成的管理密钥。")
        OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("HTTPS API 地址") },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        OutlinedTextField(secret, { secret = it }, Modifier.fillMaxWidth(), label = { Text("管理密钥") },
            visualTransformation = PasswordVisualTransformation(), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        Button(onClick = { model.login(url, secret) { secret = ""; close() } }, enabled = !busy && secret.isNotBlank()) {
            Text(if (busy) "验证中…" else if (editing) "验证并保存" else "连接")
        }
        if (editing) TextButton(onClick = close, enabled = !busy) { Text("返回") }
    }
}

@Composable
private fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Palette.surfaceVariant)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Mint)
            content()
        }
    }
}

private fun format(value: Double, digits: Int = 1) =
    if (value.isFinite()) String.format(Locale.ROOT, "%.${digits}f", value) else "N/A"
private fun metric(value: Double, unit: String, digits: Int = 1) =
    if (value.isFinite()) "${format(value, digits)} $unit" else "N/A"
private fun bytes(value: Double): String {
    if (!value.isFinite()) return "N/A"
    val units = listOf("B", "KiB", "MiB", "GiB", "TiB")
    var scaled = value
    var index = 0
    while (scaled >= 1024 && index < units.lastIndex) { scaled /= 1024; index++ }
    return metric(scaled, units[index], if (index == 0) 0 else 2)
}
private fun duration(seconds: Double): String {
    if (!seconds.isFinite()) return "N/A"
    val total = seconds.toLong()
    return "${total / 86400} 天 ${total / 3600 % 24} 小时 ${total / 60 % 60} 分"
}
private fun serverState(game: JSONObject): String {
    val active = game.obj("state").optString("ActiveState")
    return when (active) {
        "active" -> if (game.optBoolean("rcon_available")) "在线" else "服务运行 · 游戏响应未知"
        "inactive", "failed" -> "离线"
        "activating" -> "正在启动"
        "deactivating" -> "正在停止"
        else -> "状态未知"
    }
}
private fun players(game: JSONObject) =
    "${format(game.optDouble("online"), 0)} / ${format(game.optDouble("maximum", game.optDouble("configured_maximum")), 0)}"

@Composable
private fun Overview(system: JSONObject, game: JSONObject, points: List<Point>) {
    Panel("Minecraft · ${serverState(game)}") {
        Text(players(game), style = MaterialTheme.typography.headlineMedium)
        Text("在线玩家 / 最大人数")
    }
    Panel("资源占用") {
        Usage("CPU", system.optDouble("cpu"))
        Usage("内存", system.obj("ram").optDouble("percent"))
        Usage("磁盘", system.obj("disk").optDouble("percent"))
        Text("温度 ${metric(system.optDouble("temperature"), "°C")}   ·   负载 ${load(system)}")
        Text("运行时间 ${duration(system.optDouble("uptime"))}")
    }
    val net = system.obj("network")
    Panel("实时带宽") {
        NetworkSummary(net)
        LiveChart(points, net.optDouble("capacity_mbps", 10.0))
    }
}

@Composable
private fun Usage(label: String, value: Double) {
    Text("$label  ${metric(value, "%")}")
    if (value.isFinite()) LinearProgressIndicator({ (value / 100).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
}

private fun load(system: JSONObject): String = system.optJSONArray("load")?.let { load ->
    (0 until load.length()).joinToString(" / ") { format(load.optDouble(it), 2) }
} ?: "N/A"

@Composable
private fun NetworkSummary(net: JSONObject) {
    Text("↑ ${metric(net.optDouble("upload_mbps"), "Mbps", 2)}    ↓ ${metric(net.optDouble("download_mbps"), "Mbps", 2)}")
    val used = net.optDouble("utilization")
    val label = when { used >= 95 -> "严重告警"; used >= 80 -> "带宽告警"; else -> "" }
    Text("占用 ${metric(used, "%")}  $label", color = when { used >= 95 -> Danger; used >= 80 -> Warn; else -> Mint })
    val link = if (net.isNull("link_up")) "未知" else if (net.optBoolean("link_up")) "已连接" else "已断开"
    Text("网卡 ${net.optString("interface", "N/A")} · $link")
}

@Composable
private fun LiveChart(points: List<Point>, reference: Double) {
    val end = points.lastOrNull()?.time ?: 0.0
    val values = points.filter { it.time >= end - 60 }
    val maximum = maxOf(reference * 1.18, values.maxOfOrNull {
        maxOf(it.upload.takeIf(Double::isFinite) ?: 0.0, it.download.takeIf(Double::isFinite) ?: 0.0)
    } ?: 0.0)
    Canvas(Modifier.fillMaxWidth().height(140.dp).semantics {
        contentDescription = "最近 60 秒上传下载曲线与 ${format(reference, 0)} Mbps 参考线"
    }) {
        val lineY = size.height * (1 - reference / maximum).toFloat()
        drawLine(Warn, Offset(0f, lineY), Offset(size.width, lineY), strokeWidth = 1.dp.toPx())
        fun line(color: Color, read: (Point) -> Double) {
            val path = Path()
            var previous: Double? = null
            for (point in values) {
                val value = read(point)
                if (!value.isFinite()) { previous = null; continue }
                val x = ((point.time - end + 60) / 60).toFloat() * size.width
                val y = size.height * (1 - value / maximum).toFloat()
                if (previous?.let { point.time - it in 0.0..6.0 } == true) path.lineTo(x, y)
                else { path.moveTo(x, y); drawCircle(color, 2.dp.toPx(), Offset(x, y)) }
                previous = point.time
            }
            drawPath(path, color, style = Stroke(2.dp.toPx()))
        }
        line(Mint) { it.upload }
        line(Blue) { it.download }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("上传", color = Mint); Text("下载", color = Blue)
        Text("${format(reference, 0)} Mbps 参考线", color = Warn)
    }
    Text("最近 60 秒 · 纵轴单位 Mbps", style = MaterialTheme.typography.labelSmall)
}

@Composable
private fun Bandwidth(net: JSONObject, state: ScreenState, model: MonitorModel) {
    LaunchedEffect(Unit) { model.history(state.period) }
    Panel("实时上下行") {
        NetworkSummary(net)
        LiveChart(state.points, net.optDouble("capacity_mbps", 10.0))
    }
    Panel("滑动窗口流量") {
        listOf("60" to "1 分钟", "300" to "5 分钟", "900" to "15 分钟").forEach { (key, label) ->
            val window = net.obj("windows").obj(key)
            val coverage = window.optDouble("covered_seconds")
            Text("$label  ↑ ${bytes(window.optDouble("tx"))}  ↓ ${bytes(window.optDouble("rx"))}")
            if (coverage.isFinite() && coverage < key.toInt()) Text("已覆盖 ${format(coverage, 0)} 秒", color = Warn)
        }
    }
    Panel("vnStat 历史趋势") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("hour" to "每小时", "day" to "每日", "month" to "每月").forEach { (period, title) ->
                FilterChip(state.period == period, { model.history(period) }, label = { Text(title) })
            }
        }
        if (state.historyNote.isNotEmpty()) Text(state.historyNote, color = Warn)
        val rows = state.history.objects()
        if (rows.isNotEmpty()) {
            val maximum = rows.maxOf { maxOf(it.optDouble("tx", 0.0), it.optDouble("rx", 0.0)) }.coerceAtLeast(1.0)
            Canvas(Modifier.fillMaxWidth().height(112.dp).semantics { contentDescription = "上传与下载历史柱状图" }) {
                val width = size.width / rows.size
                rows.forEachIndexed { index, row ->
                    listOf("tx" to Mint, "rx" to Blue).forEachIndexed { series, (key, color) ->
                        val height = (row.optDouble(key, 0.0) / maximum).toFloat() * size.height
                        drawRect(color, Offset(index * width + series * width * .42f, size.height - height),
                            androidx.compose.ui.geometry.Size(width * .37f, height))
                    }
                }
            }
            Text("↑ 上传 · ↓ 下载 · 从旧到新 · VPS 本地时间")
            rows.asReversed().forEach { row ->
                val date = row.obj("date")
                val time = row.optJSONObject("time")
                val label = buildString {
                    append(String.format(Locale.ROOT, "%04d-%02d", date.optInt("year"), date.optInt("month")))
                    if (date.has("day")) append(String.format(Locale.ROOT, "-%02d", date.optInt("day")))
                    if (time != null) append(String.format(Locale.ROOT, " %02d:00", time.optInt("hour")))
                }
                Text("$label   ↑ ${bytes(row.optDouble("tx"))}  ↓ ${bytes(row.optDouble("rx"))}",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun Game(game: JSONObject, model: MonitorModel, busy: Boolean, confirm: (String, () -> Unit) -> Unit) {
    var command by rememberSaveable { mutableStateOf("") }
    Panel(serverState(game)) {
        Text("在线玩家 ${players(game)}")
        val list = game.optJSONArray("players")
        Text(if (list == null) "玩家列表 N/A" else if (list.length() == 0) "当前无人在线"
        else (0 until list.length()).joinToString("、") { list.optString(it) })
        Text("Minecraft ${game.optString("minecraft", "1.20.1")} · Forge ${game.optString("forge", "47.4.28")} · Java 17")
        ProcessInfo(game)
        val tps = game.optDouble("tps")
        val mspt = game.optDouble("mspt")
        Text("TPS ${format(tps, 2)}  ·  MSPT ${metric(mspt, "ms", 2)}")
        if (!tps.isFinite()) Text(game.optString("tick_reason", "暂无可靠采样"))
        Text("JVM 堆  N/A\n${game.optString("heap_reason", "暂无可靠采样")}")
    }
    Panel("服务管理") {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("start" to "启动", "stop" to "停止", "restart" to "重启").forEach { (action, label) ->
                OutlinedButton(enabled = !busy, onClick = {
                    val warning = if (action == "start") "" else "，此操作可能导致玩家掉线"
                    confirm("确认${label} Minecraft$warning？") { model.service(action) }
                }) { Text(label) }
            }
        }
        TextButton(onClick = model::systemd, enabled = !busy) { Text("查看 systemd 状态") }
    }
    Panel("Minecraft 控制台") {
        Text("支持 list、save-all、say、op、deop、whitelist add/remove/list。")
        OutlinedTextField(command, { if (it.length <= 180) command = it }, Modifier.fillMaxWidth(),
            label = { Text("控制台命令") }, singleLine = true)
        Button(enabled = !busy && command.isNotBlank(), onClick = {
            val value = command.trim()
            if (value in listOf("list", "whitelist list")) model.command(value)
            else confirm("确认执行「$value」？") { model.command(value) }
        }) { Text("执行") }
    }
}

@Composable
private fun ProcessInfo(game: JSONObject) {
    val process = game.obj("process")
    val started = process.optDouble("started_at").takeIf(Double::isFinite)?.let {
        Instant.ofEpochSecond(it.toLong()).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
    } ?: game.obj("state").optString("ActiveEnterTimestamp").ifBlank { "N/A" }
    Text("Java PID ${process.optString("pid", "N/A")} · ${process.optString("status", "N/A")}")
    Text("进程 CPU ${metric(process.optDouble("cpu"), "%")} · RSS ${bytes(process.optDouble("rss"))}")
    Text("启动时间 $started")
}

@Composable
private fun SystemPanel(system: JSONObject, game: JSONObject) {
    Panel("处理器") {
        Usage("总 CPU", system.optDouble("cpu"))
        val cores = system.optJSONArray("cores")
        if (cores != null) repeat(cores.length()) { Usage("核心 ${it + 1}", cores.optDouble(it)) }
        Text("温度 ${metric(system.optDouble("temperature"), "°C")}")
        Text("负载（1 / 5 / 15 分钟）${load(system)}")
    }
    Panel("内存与磁盘") {
        listOf("ram" to "RAM", "swap" to "Swap", "disk" to "磁盘").forEach { (key, title) ->
            val pool = system.obj(key)
            Text("$title  ${bytes(pool.optDouble("used"))} / ${bytes(pool.optDouble("total"))}")
        }
        Text("运行时间 ${duration(system.optDouble("uptime"))}")
    }
    val net = system.obj("network")
    Panel("网络与服务") {
        NetworkSummary(net)
        Text("网卡丢弃包累计  RX ${format(net.optDouble("drops_in"), 0)} / TX ${format(net.optDouble("drops_out"), 0)}")
        Text("Minecraft · ${serverState(game)}")
        ProcessInfo(game)
    }
}

@Composable
private fun Logs(state: ScreenState, model: MonitorModel) {
    var search by rememberSaveable { mutableStateOf("") }
    var level by rememberSaveable { mutableStateOf("全部") }
    var paused by rememberSaveable { mutableStateOf(false) }
    val clip = LocalClipboardManager.current
    val lines = remember(state.logs, search, level) {
        state.logs.objects().filter { (level == "全部" || it.optString("level") == level) &&
            it.optString("text").contains(search, ignoreCase = true) }
    }
    val list = rememberLazyListState()
    LaunchedEffect(lines, paused) {
        if (!paused && lines.isNotEmpty()) list.scrollToItem(lines.lastIndex)
    }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text("搜索日志") }, singleLine = true)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("全部", "INFO", "WARN", "ERROR").forEach { option ->
                FilterChip(level == option, { level = option }, label = { Text(option) })
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(100, 200, 500).forEach { count ->
                FilterChip(state.logLimit == count, { model.logConfig(true, count) }, label = { Text("$count 行") })
            }
            TextButton(onClick = { paused = !paused }) { Text(if (paused) "继续滚动" else "暂停滚动") }
            TextButton(onClick = { clip.setText(AnnotatedString(lines.joinToString("\n") { it.optString("text") })) },
                enabled = lines.isNotEmpty()) { Text("复制") }
        }
        if (state.logError.isNotEmpty()) Text(state.logError, color = Warn)
        else if (lines.isEmpty()) Text("等待日志或调整筛选条件")
        LazyColumn(state = list, modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(lines) { entry ->
                val color = when (entry.optString("level")) {
                    "ERROR" -> Danger
                    "WARN" -> Warn
                    else -> MaterialTheme.colorScheme.onSurface
                }
                Text(entry.optString("text"), color = color, fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun Preferences(model: MonitorModel, notifications: () -> Unit, configure: () -> Unit, logout: () -> Unit) {
    val settings = model.settings
    val initial = remember { settings.thresholds() }
    var cpu by rememberSaveable { mutableStateOf(initial.cpu.toString()) }
    var seconds by rememberSaveable { mutableStateOf(initial.seconds.toString()) }
    var ram by rememberSaveable { mutableStateOf(initial.ram.toString()) }
    var disk by rememberSaveable { mutableStateOf(initial.disk.toString()) }
    var bandwidth by rememberSaveable { mutableStateOf(initial.bandwidth.toString()) }
    Panel("服务器连接") {
        Text(settings.url)
        OutlinedButton(onClick = configure) { Text("服务器配置") }
        TextButton(onClick = model::reconnect) { Text("重新连接") }
        TextButton(onClick = logout) { Text("退出并清除密钥") }
    }
    Panel("通知阈值") {
        fun valid(value: String, range: IntRange) = value.toIntOrNull()?.let { it in range } == true
        ThresholdField("CPU 使用率 %", cpu) { cpu = it }
        ThresholdField("CPU 持续秒数（10–3600）", seconds) { seconds = it }
        ThresholdField("RAM 使用率 %", ram) { ram = it }
        ThresholdField("磁盘使用率 %", disk) { disk = it }
        ThresholdField("带宽预警 %（1–94）", bandwidth) { bandwidth = it }
        Text("严重带宽告警固定为 95%。后台检查由系统调度，最短周期约 15 分钟。")
        Button(enabled = listOf(cpu, ram, disk).all { valid(it, 1..100) } &&
            valid(seconds, 10..3600) && valid(bandwidth, 1..94), onClick = {
                settings.prefs.edit().putInt("cpu", cpu.toInt()).putInt("seconds", seconds.toInt())
                    .putInt("ram", ram.toInt()).putInt("disk", disk.toInt()).putInt("bandwidth", bandwidth.toInt()).apply()
                model.reconnect()
                model.show("通知阈值已保存")
            }) { Text("保存阈值") }
        if (Build.VERSION.SDK_INT >= 33) TextButton(onClick = notifications) { Text("授予通知权限") }
    }
}

@Composable
private fun ThresholdField(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= 4 && it.all(Char::isDigit)) change(it) }, Modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}
