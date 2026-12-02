package cn.mcvps.manager

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal data class Point(val time: Double, val upload: Double, val download: Double)

internal data class ScreenState(
    val authenticated: Boolean = false,
    val busy: Boolean = false,
    val connection: String = "连接中",
    val message: String = "",
    val frame: JSONObject = JSONObject(),
    val points: List<Point> = emptyList(),
    val logs: JSONArray = JSONArray(),
    val logError: String = "",
    val history: JSONArray = JSONArray(),
    val period: String = "hour",
    val historyNote: String = "",
    val logLimit: Int = 200,
    val liveLogs: Boolean = false
)

internal class MonitorModel(app: Application) : AndroidViewModel(app) {
    val settings = Settings(app)
    private var api: ServerApi? = settings.load()?.let(::ServerApi)
    private val mutable = MutableStateFlow(ScreenState(authenticated = api != null))
    val state = mutable.asStateFlow()
    private var stream: Job? = null
    private var historyJob: Job? = null
    private var actionJob: Job? = null
    private var foreground = false

    fun foreground(value: Boolean) {
        foreground = value
        reconnect()
    }

    fun login(url: String, secret: String, onConnected: () -> Unit) {
        if (mutable.value.busy) return
        runAction {
            val credentials = Credentials(ServerApi.normalize(url), secret.trim())
            require(credentials.secret.matches(Regex("[A-Za-z0-9_-]{40,128}"))) { "请输入部署时生成的管理密钥" }
            val next = ServerApi(credentials)
            val frame = JSONObject(next.get("status"))
            settings.save(credentials)
            api = next
            mutable.value = ScreenState(authenticated = true, frame = frame)
            Alerts.schedule(getApplication())
            onConnected()
            reconnect()
        }
    }

    fun logout() {
        stream?.cancel()
        historyJob?.cancel()
        actionJob?.cancel()
        api = null
        settings.clear()
        Alerts.cancel(getApplication())
        mutable.value = ScreenState()
    }

    fun reconnect() {
        stream?.cancel()
        val current = api ?: return
        if (!foreground) return
        stream = viewModelScope.launch {
            var wait = 1L
            mutable.update { it.copy(connection = "连接中") }
            while (true) {
                val config = mutable.value
                try {
                    current.live(settings.thresholds(), config.liveLogs, config.logLimit).collect { frame ->
                        wait = 1
                        updateFrame(frame)
                    }
                    mutable.update { it.copy(connection = "实时连接断开，正在重连") }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    mutable.update { it.copy(connection = errorMessage(error)) }
                    if (error is ApiException && error.status in listOf(401, 403)) return@launch
                }
                delay(wait * 1000)
                wait = (wait * 2).coerceAtMost(30)
            }
        }
    }

    private fun updateFrame(frame: JSONObject) {
        val system = frame.obj("system")
        val net = system.obj("network")
        val point = Point(system.optDouble("timestamp"), net.optDouble("upload_mbps"), net.optDouble("download_mbps"))
        mutable.update {
            val points = if (point.time.isFinite() && point.time != it.points.lastOrNull()?.time)
                (it.points + point).takeLast(450) else it.points
            it.copy(frame = frame, connection = "实时连接已建立", points = points,
                logs = frame.optJSONArray("logs") ?: it.logs, logError = frame.optString("log_error"))
        }
        Alerts.evaluate(getApplication(), settings, frame)
    }

    fun history(period: String) {
        val current = api ?: return
        historyJob?.cancel()
        mutable.update { it.copy(period = period, history = JSONArray(), historyNote = "正在读取历史流量") }
        historyJob = viewModelScope.launch {
            try {
                val rows = JSONArray(current.get("traffic/$period"))
                mutable.update { it.copy(history = rows, historyNote = if (rows.length() == 0) "暂无历史数据" else "") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutable.update { it.copy(historyNote = errorMessage(error)) }
            }
        }
    }

    fun logConfig(enabled: Boolean, count: Int = mutable.value.logLimit) {
        if (enabled == mutable.value.liveLogs && count == mutable.value.logLimit) return
        mutable.update { it.copy(liveLogs = enabled, logLimit = count,
            logs = if (count == it.logLimit) it.logs else JSONArray()) }
        reconnect()
    }

    fun command(value: String) = runAction {
        val current = api ?: return@runAction
        show(JSONObject(current.post("command", "command", value)).optString("message").ifBlank { "命令已提交" })
    }

    fun service(value: String) = runAction {
        val current = api ?: return@runAction
        show(JSONObject(current.post("service", "action", value)).getString("message"))
    }

    fun systemd() = runAction {
        val current = api ?: return@runAction
        val result = JSONObject(current.get("systemd"))
        show(result.keys().asSequence().joinToString("\n") { "$it = ${result.optString(it)}" })
    }

    fun show(message: String) = mutable.update { it.copy(message = message) }

    private fun runAction(block: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true) }
        actionJob = viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                show(errorMessage(error))
            } finally {
                mutable.update { it.copy(busy = false) }
            }
        }
    }
}

internal fun JSONObject.obj(key: String): JSONObject = optJSONObject(key) ?: JSONObject()
internal fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
