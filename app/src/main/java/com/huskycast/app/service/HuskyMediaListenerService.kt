package com.huskycast.app.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import com.huskycast.app.core.CastStateHolder

/**
 * 同步两类实时信息到 CarPlay 骑行分屏桌面：
 * 1. 汽水音乐 / 网易云 / QQ音乐 的歌名、歌手、专辑封面与播放状态
 * 2. 高德地图 / 百度地图 的后台实时导航转向指令、距离、路名与剩余时间
 */
class HuskyMediaListenerService : NotificationListenerService() {

    private var sessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null

    private val navPackages = setOf(
        "com.autonavi.minimap",
        "com.baidu.BaiduMap"
    )

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            updateFromController(activeController)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            updateFromController(activeController)
        }
    }

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            bindBestController(controllers)
        }

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching {
            val mgr = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            sessionManager = mgr
            val cn = ComponentName(this, HuskyMediaListenerService::class.java)
            mgr.addOnActiveSessionsChangedListener(sessionsListener, cn)
            bindBestController(mgr.getActiveSessions(cn))
        }
        // 连接时立刻扫描当前是否已有正在进行的导航通知
        runCatching {
            activeNotifications?.forEach { sbn ->
                if (sbn.packageName in navPackages) {
                    parseNavigationNotification(sbn)
                }
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName in navPackages) {
            parseNavigationNotification(sbn)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName in navPackages) {
            val stillHasNav = runCatching {
                activeNotifications?.any { it.packageName in navPackages && it.key != sbn.key }
            }.getOrDefault(false) ?: false
            if (!stillHasNav) {
                CastStateHolder.update {
                    it.copy(
                        navActive = false,
                        navPrimaryText = "",
                        navSecondaryText = "",
                        navTurnType = "STRAIGHT"
                    )
                }
            }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        cleanup()
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun parseNavigationNotification(sbn: StatusBarNotification) {
        val notif = sbn.notification ?: return
        val texts = mutableListOf<String>()

        val extras = notif.extras
        if (extras != null) {
            listOf(
                Notification.EXTRA_TITLE,
                Notification.EXTRA_TEXT,
                Notification.EXTRA_BIG_TEXT,
                Notification.EXTRA_SUB_TEXT
            ).forEach { key ->
                val v = extras.getCharSequence(key)?.toString()?.trim()
                if (!v.isNullOrBlank() && v !in texts) texts.add(v)
            }
        }

        // 高德/百度常使用自定义 RemoteViews 显示导航转向和剩余里程，尝试解析其中的 TextView
        @Suppress("DEPRECATION")
        val remoteViewsList = listOfNotNull(notif.bigContentView, notif.contentView)
        if (texts.size < 2 && remoteViewsList.isNotEmpty()) {
            val rvTexts = extractTextsFromRemoteViews(sbn.packageName, remoteViewsList.first())
            rvTexts.forEach { t ->
                if (t.isNotBlank() && t !in texts) texts.add(t)
            }
        }

        val ticker = notif.tickerText?.toString()?.trim()
        if (!ticker.isNullOrBlank() && ticker !in texts) {
            texts.add(ticker)
        }

        // 过滤掉无意义的按钮文字
        val filtered = texts.filter { line ->
            line.length >= 2 &&
                !line.equals("退出导航", ignoreCase = true) &&
                !line.equals("结束导航", ignoreCase = true) &&
                !line.equals("静音", ignoreCase = true)
        }
        if (filtered.isEmpty()) return

        val primary = filtered.first()
        val secondary = filtered.drop(1).joinToString(" · ").take(48)
        val combined = filtered.joinToString(" ")
        val turnType = detectTurnType(combined)

        CastStateHolder.update {
            it.copy(
                navActive = true,
                navPrimaryText = primary,
                navSecondaryText = secondary.ifBlank { "高德后台实时导航中" },
                navTurnType = turnType
            )
        }
    }

    private fun extractTextsFromRemoteViews(pkg: String, rv: RemoteViews): List<String> {
        val result = mutableListOf<String>()
        runCatching {
            val remoteCtx = createPackageContext(pkg, Context.CONTEXT_IGNORE_SECURITY)
            val parent = FrameLayout(remoteCtx)
            val inflated = rv.apply(remoteCtx, parent)
            collectTextViews(inflated, result)
        }
        return result
    }

    private fun collectTextViews(view: View, out: MutableList<String>) {
        if (view is TextView) {
            val t = view.text?.toString()?.trim()
            if (!t.isNullOrBlank()) out.add(t)
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectTextViews(view.getChildAt(i), out)
            }
        }
    }

    private fun detectTurnType(text: String): String = when {
        text.contains("掉头") || text.contains("调头") -> "UTURN"
        text.contains("环岛") -> "ROUNDABOUT"
        text.contains("左前方") || text.contains("靠左") -> "SLIGHT_LEFT"
        text.contains("右前方") || text.contains("靠右") -> "SLIGHT_RIGHT"
        text.contains("左转") || text.contains("向左") -> "LEFT"
        text.contains("右转") || text.contains("向右") -> "RIGHT"
        text.contains("到达") || text.contains("目的地") -> "ARRIVE"
        else -> "STRAIGHT"
    }

    private fun bindBestController(controllers: List<MediaController>?) {
        activeController?.let { runCatching { it.unregisterCallback(controllerCallback) } }
        activeController = null

        val list = controllers.orEmpty()
        val chosen = list.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: list.firstOrNull {
            it.packageName == "com.luna.music"
        } ?: list.firstOrNull()

        if (chosen != null) {
            activeController = chosen
            runCatching { chosen.registerCallback(controllerCallback) }
            updateFromController(chosen)
        }
    }

    private fun updateFromController(controller: MediaController?) {
        if (controller == null) return
        val meta = controller.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?.takeIf { it.isNotBlank() } ?: "汽水音乐"
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?.takeIf { it.isNotBlank() }
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM)
            ?.takeIf { it.isNotBlank() }
            ?: "蓝牙耳机播放中"
        val art = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING

        CastStateHolder.update {
            it.copy(
                mediaTitle = title,
                mediaArtist = artist,
                isMediaPlaying = playing,
                mediaArt = art
            )
        }
    }

    private fun cleanup() {
        activeController?.let { runCatching { it.unregisterCallback(controllerCallback) } }
        activeController = null
        sessionManager?.let { runCatching { it.removeOnActiveSessionsChangedListener(sessionsListener) } }
        sessionManager = null
    }
}
