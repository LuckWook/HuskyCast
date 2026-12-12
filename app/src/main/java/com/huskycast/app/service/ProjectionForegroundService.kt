package com.huskycast.app.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import com.huskycast.app.MainActivity
import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.core.ConnectionState
import com.huskycast.app.media.H264ScreenEncoder
import com.huskycast.app.media.OffscreenCarPlayEncoder
import com.huskycast.app.model.HuskyPrefs
import com.huskycast.app.network.HuskyWifiConnector
import com.huskycast.app.network.LanBrowserMirrorServer
import com.huskycast.app.transport.RidedaemonTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ProjectionForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sessionJob: Job? = null

    private lateinit var wifiConnector: HuskyWifiConnector
    private var btConnector: Any? = null
    private val transport = RidedaemonTransport()
    private var mediaProjection: MediaProjection? = null
    private var encoder: H264ScreenEncoder? = null
    private var offscreenEncoder: OffscreenCarPlayEncoder? = null
    private var lanServer: LanBrowserMirrorServer? = null

    private var lastLocation: Location? = null
    private var totalDistanceMeters = 0f

    private val locationListener = LocationListener { loc ->
        val speedKmh = (loc.speed * 3.6f).coerceAtLeast(0f)
        lastLocation?.let { prev ->
            val delta = prev.distanceTo(loc)
            if (delta in 1.5f..500f) {
                totalDistanceMeters += delta
            }
        }
        lastLocation = loc
        CastStateHolder.update {
            it.copy(
                speedKmh = speedKmh,
                tripDistanceKm = totalDistanceMeters / 1000f
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        CastStateHolder.init(applicationContext)
        wifiConnector = HuskyWifiConnector(this)
        btConnector = runCatching {
            val cls = Class.forName("com.huskycast.app.network.HuskyBluetoothConnector")
            cls.getConstructor(Context::class.java).newInstance(this)
        }.getOrNull()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCasting()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_OFFSCREEN_HUD -> {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification("真·息屏直推中（可锁屏放兜里）"),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
                startGpsTracking()
                startOffscreenHudLoop()
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
                if (resultCode != Activity.RESULT_OK || data == null) {
                    CastStateHolder.update {
                        it.copy(state = ConnectionState.ERROR, message = "未获得屏幕录制权限")
                    }
                    stopSelf()
                    return START_NOT_STICKY
                }
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification("正在连接哈士奇 150 仪表..."),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
                startGpsTracking()
                startCastingLoop(resultCode, data)
            }
            ACTION_START_LAN_BROWSER -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
                if (resultCode != Activity.RESULT_OK || data == null) {
                    CastStateHolder.update {
                        it.copy(state = ConnectionState.ERROR, message = "未获得屏幕录制权限")
                    }
                    stopSelf()
                    return START_NOT_STICKY
                }
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification("正在启动局域网浏览器投屏..."),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
                startGpsTracking()
                startLanBrowserCast(resultCode, data)
            }
        }
        return START_STICKY
    }

    private fun startOffscreenHudLoop() {
        stopActiveStreamsOnly()
        val config = HuskyPrefs.load(this)
        connectBluetoothSafely()

        sessionJob = serviceScope.launch {
            var retryDelayMs = 3000L
            while (isActive) {
                CastStateHolder.update {
                    it.copy(state = ConnectionState.CONNECTING_WIFI, message = "正在连接 ${config.ssid}...")
                }

                val wifiNetwork = wifiConnector.connectToHuskyAp(config.ssid, config.password)

                CastStateHolder.update {
                    it.copy(state = ConnectionState.DISCOVERING_HUD, message = "正在与哈士奇 150 握手...")
                }

                val startRes = transport.startSession(this@ProjectionForegroundService, wifiNetwork, config)
                if (startRes.isSuccess) {
                    val host = startRes.getOrDefault("EasyConn")
                    retryDelayMs = 3000L
                    CastStateHolder.update {
                        it.copy(
                            state = ConnectionState.STREAMING,
                            hudHost = host,
                            message = "真·息屏直推中（可按电源键锁屏）"
                        )
                    }
                    updateNotification("真·息屏直推中 · 手机可锁屏放兜里")

                    offscreenEncoder?.stop()
                    offscreenEncoder = OffscreenCarPlayEncoder(this@ProjectionForegroundService, config) { bytes, isKey ->
                        transport.pushAvccOrAnnexBFrame(bytes, isKey)
                    }.also { it.start() }

                    while (isActive && CastStateHolder.status.value.state == ConnectionState.STREAMING) {
                        delay(1500)
                    }
                } else {
                    val errMsg = startRes.exceptionOrNull()?.message ?: "握手失败"
                    CastStateHolder.log("息屏直推连接异常: $errMsg")
                    if (!config.autoReconnect) {
                        CastStateHolder.update {
                            it.copy(state = ConnectionState.ERROR, message = errMsg)
                        }
                        break
                    }
                    CastStateHolder.update {
                        it.copy(
                            state = ConnectionState.RECONNECTING,
                            message = "连接断开，${retryDelayMs / 1000}秒后自动重连..."
                        )
                    }
                    delay(retryDelayMs)
                    retryDelayMs = (retryDelayMs * 2).coerceAtMost(10_000L)
                }
            }
        }
    }

    private fun startLanBrowserCast(resultCode: Int, data: Intent) {
        stopActiveStreamsOnly()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(resultCode, data)
        mediaProjection = mp
        if (mp == null) {
            CastStateHolder.update {
                it.copy(state = ConnectionState.ERROR, message = "无法创建屏幕捕获会话")
            }
            return
        }

        val densityDpi = resources.displayMetrics.densityDpi
        sessionJob = serviceScope.launch {
            runCatching {
                val server = LanBrowserMirrorServer(mp, width = 800, height = 352, port = 8080)
                val url = server.start(densityDpi)
                lanServer = server
                CastStateHolder.update {
                    it.copy(
                        state = ConnectionState.STREAMING,
                        hudHost = url,
                        message = "浏览器打开: $url"
                    )
                }
                updateNotification("局域网预览: $url")
            }.onFailure { t ->
                CastStateHolder.log("局域网投屏启动失败: ${t.message}")
                CastStateHolder.update {
                    it.copy(state = ConnectionState.ERROR, message = "局域网投屏启动失败: ${t.message}")
                }
            }
        }
    }

    private fun startCastingLoop(resultCode: Int, data: Intent) {
        stopActiveStreamsOnly()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpm.getMediaProjection(resultCode, data)

        val config = HuskyPrefs.load(this)
        val densityDpi = resources.displayMetrics.densityDpi
        connectBluetoothSafely()

        sessionJob = serviceScope.launch {
            var retryDelayMs = 3000L
            while (isActive) {
                CastStateHolder.update {
                    it.copy(state = ConnectionState.CONNECTING_WIFI, message = "正在连接 ${config.ssid}...")
                }

                val wifiNetwork = wifiConnector.connectToHuskyAp(config.ssid, config.password)

                CastStateHolder.update {
                    it.copy(state = ConnectionState.DISCOVERING_HUD, message = "正在与哈士奇 150 握手...")
                }

                val startRes = transport.startSession(this@ProjectionForegroundService, wifiNetwork, config)
                if (startRes.isSuccess) {
                    val host = startRes.getOrDefault("EasyConn")
                    retryDelayMs = 3000L
                    CastStateHolder.update {
                        it.copy(
                            state = ConnectionState.STREAMING,
                            hudHost = host,
                            message = "已连接仪表，正在实时推流"
                        )
                    }
                    updateNotification("正在向哈士奇 150 投屏")

                    val mp = mediaProjection
                    if (mp != null) {
                        encoder?.stop()
                        encoder = H264ScreenEncoder(mp, config) { bytes, isKey ->
                            transport.pushAvccOrAnnexBFrame(bytes, isKey)
                        }.also { it.start(densityDpi) }
                    }
                    while (isActive && CastStateHolder.status.value.state == ConnectionState.STREAMING) {
                        delay(1500)
                    }
                } else {
                    val errMsg = startRes.exceptionOrNull()?.message ?: "握手失败"
                    CastStateHolder.log("连接异常: $errMsg")
                    if (!config.autoReconnect) {
                        CastStateHolder.update {
                            it.copy(state = ConnectionState.ERROR, message = errMsg)
                        }
                        break
                    }
                    CastStateHolder.update {
                        it.copy(
                            state = ConnectionState.RECONNECTING,
                            message = "连接断开，${retryDelayMs / 1000}秒后自动重连..."
                        )
                    }
                    delay(retryDelayMs)
                    retryDelayMs = (retryDelayMs * 2).coerceAtMost(10_000L)
                }
            }
        }
    }

    private fun connectBluetoothSafely() {
        runCatching {
            btConnector?.let { bt ->
                bt.javaClass.methods.firstOrNull {
                    it.name.contains("connect", ignoreCase = true) &&
                        !it.name.contains("disconnect", ignoreCase = true) &&
                        it.parameterCount == 0
                }?.invoke(bt)
            }
        }
    }

    private fun startGpsTracking() {
        runCatching {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, locationListener)
        }
    }

    private fun stopActiveStreamsOnly() {
        sessionJob?.cancel()
        sessionJob = null
        lanServer?.stop()
        lanServer = null
        offscreenEncoder?.stop()
        offscreenEncoder = null
        encoder?.stop()
        encoder = null
        transport.stopSession()
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
    }

    private fun stopCasting() {
        stopActiveStreamsOnly()
        wifiConnector.disconnect()
        runCatching {
            btConnector?.let { bt ->
                bt.javaClass.methods.firstOrNull {
                    (it.name.contains("disconnect", ignoreCase = true) ||
                        it.name.equals("close", ignoreCase = true)) &&
                        it.parameterCount == 0
                }?.invoke(bt)
            }
        }
        runCatching {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.removeUpdates(locationListener)
        }
        CastStateHolder.update {
            it.copy(state = ConnectionState.IDLE, hudHost = "", message = "已停止投屏", fpsActual = 0)
        }
    }

    override fun onDestroy() {
        stopCasting()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "HuskyCast 骑行投屏服务",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("HuskyCast 哈士奇 150 投屏")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        const val CHANNEL_ID = "huskycast_projection"
        const val NOTIFICATION_ID = 15001
        const val ACTION_START = "com.huskycast.app.ACTION_START"
        const val ACTION_START_OFFSCREEN_HUD = "com.huskycast.app.ACTION_START_OFFSCREEN_HUD"
        const val ACTION_START_LAN_BROWSER = "com.huskycast.app.ACTION_START_LAN_BROWSER"
        const val ACTION_STOP = "com.huskycast.app.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
    }
}
