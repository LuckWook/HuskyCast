package com.huskycast.app.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.ui.RideDashboardActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 汽水音乐冷启动三级唤醒器（适配小米 HyperOS / Android 14+）：
 * 1. 优先尝试无感后台唤醒（显式 MediaButtonReceiver 广播 + MediaBrowserService 绑定），成功则完全不切屏；
 * 2. 若 950ms 内被系统拦截未出声，则自动快闪拉起汽水音乐并补发播放指令；
 * 3. 检测到出声（或超时）后自动切回高德地图或 HuskyCast 仪表盘。
 */
object SodaMusicWakeupHelper {

    const val SODA_PACKAGE = "com.luna.music"
    private const val AMAP_PACKAGE = "com.autonavi.minimap"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isWaking = AtomicBoolean(false)

    fun wakeAndPlaySodaMusic(context: Context, returnToAmap: Boolean) {
        if (!isWaking.compareAndSet(false, true)) {
            CastStateHolder.log("汽水音乐正在唤醒中，忽略重复点击")
            return
        }

        val appContext = context.applicationContext
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        scope.launch {
            try {
                CastStateHolder.log("尝试后台无感唤醒汽水音乐...")

                // 阶段 1：后台无感唤醒尝试
                sendExplicitMediaPlay(appContext)
                tryBindMediaBrowserAndPlay(appContext)
                dispatchGlobalPlayKey(audioManager)

                var silentSuccess = false
                repeat(6) {
                    delay(160)
                    if (audioManager.isMusicActive) {
                        silentSuccess = true
                        return@repeat
                    }
                }

                if (silentSuccess) {
                    CastStateHolder.log("汽水音乐后台无感唤醒成功")
                    return@launch
                }

                // 阶段 2：冷启动兜底 —— 快闪拉起汽水音乐
                val launchIntent = appContext.packageManager.getLaunchIntentForPackage(SODA_PACKAGE)
                if (launchIntent == null) {
                    CastStateHolder.log("未找到汽水音乐，请检查是否已安装且 Manifest 已配置 queries")
                    return@launch
                }

                CastStateHolder.log("后台被系统拦截，执行快闪唤醒汽水音乐...")
                launchIntent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                mainHandler.post {
                    runCatching { appContext.startActivity(launchIntent) }
                        .onFailure { CastStateHolder.log("拉起汽水音乐失败: ${it.message}") }
                }

                // 轮询等待汽水音乐初始化并开始播放（最多 3.6 秒）
                val startTime = SystemClock.elapsedRealtime()
                var nextKickAt = 900L
                while (SystemClock.elapsedRealtime() - startTime < 3600L) {
                    delay(250)
                    val elapsed = SystemClock.elapsedRealtime() - startTime
                    if (audioManager.isMusicActive && elapsed >= 650L) {
                        CastStateHolder.log("检测到汽水音乐已出声（耗时 ${elapsed}ms）")
                        break
                    }
                    if (elapsed >= nextKickAt) {
                        sendExplicitMediaPlay(appContext)
                        dispatchGlobalPlayKey(audioManager)
                        nextKickAt += 650L
                    }
                }

                // 阶段 3：自动切回原界面
                returnToPreviousScreen(appContext, returnToAmap)
            } finally {
                isWaking.set(false)
            }
        }
    }

    private fun sendExplicitMediaPlay(context: Context) {
        val pm = context.packageManager
        val queryIntent = Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(SODA_PACKAGE)
        val receivers = runCatching {
            pm.queryBroadcastReceivers(queryIntent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())

        val now = SystemClock.uptimeMillis()
        if (receivers.isNotEmpty()) {
            for (info in receivers) {
                val component = ComponentName(info.activityInfo.packageName, info.activityInfo.name)
                listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach { action ->
                    val intent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                        this.component = component
                        addFlags(
                            Intent.FLAG_INCLUDE_STOPPED_PACKAGES or
                                Intent.FLAG_RECEIVER_FOREGROUND
                        )
                        putExtra(
                            Intent.EXTRA_KEY_EVENT,
                            KeyEvent(now, now, action, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
                        )
                    }
                    runCatching { context.sendBroadcast(intent) }
                }
            }
        } else {
            listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach { action ->
                val intent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                    setPackage(SODA_PACKAGE)
                    addFlags(
                        Intent.FLAG_INCLUDE_STOPPED_PACKAGES or
                            Intent.FLAG_RECEIVER_FOREGROUND
                    )
                    putExtra(
                        Intent.EXTRA_KEY_EVENT,
                        KeyEvent(now, now, action, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
                    )
                }
                runCatching { context.sendBroadcast(intent) }
            }
        }
    }

    private fun tryBindMediaBrowserAndPlay(context: Context) {
        val pm = context.packageManager
        val queryIntent = Intent("android.media.browse.MediaBrowserService").setPackage(SODA_PACKAGE)
        val services = runCatching {
            pm.queryIntentServices(queryIntent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())

        val serviceInfo = services.firstOrNull()?.serviceInfo ?: return
        val component = ComponentName(serviceInfo.packageName, serviceInfo.name)

        mainHandler.post {
            var browser: MediaBrowser? = null
            val callback = object : MediaBrowser.ConnectionCallback() {
                override fun onConnected() {
                    runCatching {
                        val token = browser?.sessionToken ?: return
                        MediaController(context, token).transportControls.play()
                    }
                    mainHandler.postDelayed({ runCatching { browser?.disconnect() } }, 500L)
                }

                override fun onConnectionFailed() {
                    runCatching { browser?.disconnect() }
                }
            }
            runCatching {
                browser = MediaBrowser(context, component, callback, null)
                browser?.connect()
            }
        }
    }

    private fun dispatchGlobalPlayKey(audioManager: AudioManager) {
        val now = SystemClock.uptimeMillis()
        runCatching {
            audioManager.dispatchMediaKeyEvent(
                KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
            )
            audioManager.dispatchMediaKeyEvent(
                KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0)
            )
        }
    }

    private fun returnToPreviousScreen(context: Context, returnToAmap: Boolean) {
        mainHandler.post {
            val backIntent = if (returnToAmap) {
                context.packageManager.getLaunchIntentForPackage(AMAP_PACKAGE)?.apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                }
            } else {
                null
            } ?: Intent(context, RideDashboardActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }

            runCatching {
                context.startActivity(backIntent)
                CastStateHolder.log("已自动切回${if (returnToAmap) "高德地图" else "仪表盘"}")
            }.onFailure {
                CastStateHolder.log("自动切回失败（请给 HuskyCast 开启后台弹出界面权限）: ${it.message}")
            }
        }
    }
}
