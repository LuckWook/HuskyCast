package com.huskycast.app.service

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import com.huskycast.app.core.CastStateHolder

/**
 * 监听系统正在播放的媒体会话（汽水音乐、网易云、QQ音乐等），
 * 实时同步歌名、歌手和播放状态到 CarPlay 骑行桌面卡片。
 */
class HuskyMediaListenerService : NotificationListenerService() {

    private var sessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null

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
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        cleanup()
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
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
        val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING

        CastStateHolder.update {
            it.copy(
                mediaTitle = title,
                mediaArtist = artist,
                isMediaPlaying = playing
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
