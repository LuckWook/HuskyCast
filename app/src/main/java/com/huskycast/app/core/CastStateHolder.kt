package com.huskycast.app.core

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

enum class ConnectionState {
    IDLE,
    CONNECTING_WIFI,
    DISCOVERING_HUD,
    STREAMING,
    RECONNECTING,
    ERROR
}

data class CastStatus(
    val state: ConnectionState = ConnectionState.IDLE,
    val message: String = "未连接仪表",
    val fpsActual: Int = 0,
    val framesSent: Long = 0,
    val speedKmh: Float = 0f,
    val tripDistanceKm: Float = 0f,
    val hudHost: String = "",
    // 实时导航信息（同步自后台高德/百度导航）
    val navActive: Boolean = false,
    val navPrimaryText: String = "",
    val navSecondaryText: String = "",
    val navTurnType: String = "STRAIGHT",
    // 实时音乐信息（同步自汽水音乐/网易云等）
    val mediaTitle: String = "汽水音乐",
    val mediaArtist: String = "点击右上角授权同步",
    val isMediaPlaying: Boolean = false,
    val mediaArt: Bitmap? = null,
    val recentLogs: List<String> = emptyList()
)

object CastStateHolder {
    private val _status = MutableStateFlow(CastStatus())
    val status: StateFlow<CastStatus> = _status.asStateFlow()

    private val initialized = AtomicBoolean(false)
    private val fileLock = Any()
    private var logFile: File? = null

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val file = File(context.applicationContext.filesDir, "huskycast_blackbox.log")
        logFile = file

        synchronized(fileLock) {
            if (file.exists()) {
                val saved = runCatching { file.readLines(Charsets.UTF_8) }
                    .getOrDefault(emptyList())
                    .takeLast(40)
                if (saved.isNotEmpty()) {
                    _status.value = _status.value.copy(recentLogs = saved)
                }
            }
        }

        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val stackLines = sw.toString().lines().take(12).joinToString("\n")
                appendToDisk("【CRASH 闪退】线程=${thread.name}: ${throwable.javaClass.simpleName}: ${throwable.message}\n$stackLines")
            } catch (_: Throwable) {
            }
            prevHandler?.uncaughtException(thread, throwable)
        }
    }

    fun update(transform: (CastStatus) -> CastStatus) {
        _status.value = transform(_status.value)
    }

    fun log(line: String) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val formatted = "[$ts] $line"
        appendToDisk(formatted)
        _status.value = _status.value.let { cur ->
            val updated = (cur.recentLogs + formatted).takeLast(40)
            cur.copy(recentLogs = updated)
        }
    }

    fun clearLogs() {
        synchronized(fileLock) {
            runCatching { logFile?.delete() }
        }
        _status.value = _status.value.copy(recentLogs = emptyList())
    }

    private fun appendToDisk(text: String) {
        val file = logFile ?: return
        synchronized(fileLock) {
            runCatching {
                FileOutputStream(file, true).use { fos ->
                    fos.write((text + "\n").toByteArray(Charsets.UTF_8))
                    fos.flush()
                    fos.fd.sync()
                }
                if (file.length() > 32 * 1024) {
                    val tail = file.readLines(Charsets.UTF_8).takeLast(60)
                    file.writeText(tail.joinToString("\n") + "\n", Charsets.UTF_8)
                }
            }
        }
    }
}
