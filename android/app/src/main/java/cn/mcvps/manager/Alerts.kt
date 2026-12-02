package cn.mcvps.manager

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal object Alerts {
    private const val CHANNEL = "server_alerts"

    fun schedule(context: Context) {
        val work = PeriodicWorkRequestBuilder<AlertWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(CHANNEL, ExistingPeriodicWorkPolicy.KEEP, work)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(CHANNEL)
    }

    @Synchronized
    fun evaluate(context: Context, settings: Settings, frame: JSONObject) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val mgr = context.getSystemService(NotificationManager::class.java)
        if (!mgr.areNotificationsEnabled()) return
        mgr.createNotificationChannel(NotificationChannel(CHANNEL, "服务器告警", NotificationManager.IMPORTANCE_DEFAULT))
        val config = settings.thresholds()
        val system = frame.obj("system")
        val timestamp = system.optDouble("timestamp")
        val utilization = system.obj("network").optDouble("utilization")
        val prefs = settings.prefs
        val edit = prefs.edit()
        val source = settings.url
        val oldSource = prefs.getString("alerts_source", "")
        edit.putString("alerts_source", source)
        fun notify(id: Int, message: String) {
            val pending = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            mgr.notify(id, NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_server)
                .setContentTitle("MC VPS Manager").setContentText(message).setContentIntent(pending).setAutoCancel(true).build())
        }
        fun threshold(id: Int, level: Int, message: String) {
            val key = "alert_$id"
            val previous = if (oldSource == source) prefs.getInt(key, 0) else 0
            if (level > previous) notify(id, message)
            edit.putInt(key, level)
        }
        if (timestamp.isFinite() && kotlin.math.abs(System.currentTimeMillis() / 1000.0 - timestamp) < 30) {
            threshold(1, if (system.optBoolean("cpu_sustained")) 1 else 0, "CPU 持续高负载")
            threshold(2, if (system.obj("ram").optDouble("percent") >= config.ram) 1 else 0, "内存可用空间不足")
            threshold(3, if (system.obj("disk").optDouble("percent") >= config.disk) 1 else 0, "磁盘可用空间不足")
            threshold(4, when {
                utilization >= 95 -> 2
                utilization >= config.bandwidth -> 1
                else -> 0
            }, if (utilization >= 95) "带宽达到 95%，严重告警" else "带宽达到自定义告警阈值")
        }
        val events = frame.obj("minecraft").optJSONArray("events")?.objects().orEmpty()
        val cutoff = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(30)
        var last = if (oldSource == source) prefs.getLong("alert_event", cutoff) else cutoff
        for (event in events) {
            val time = (event.optDouble("timestamp") * 1000).toLong()
            if (time > last) {
                val stopped = event.optString("kind") == "stopped"
                notify(if (stopped) 5 else 6, if (stopped) "Minecraft 意外停止" else "Minecraft 重启完成")
                last = time
            }
        }
        edit.putLong("alert_event", last).apply()
    }
}

class AlertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val settings = Settings(applicationContext)
        val credentials = settings.load() ?: return Result.success()
        return try {
            val frame = JSONObject(ServerApi(credentials).get("status?${settings.thresholds().query}"))
            if (settings.url == credentials.url) Alerts.evaluate(applicationContext, settings, frame)
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: ApiException) {
            if (error.status == 401) Result.success() else Result.retry()
        } catch (error: Exception) {
            Result.retry()
        }
    }
}
