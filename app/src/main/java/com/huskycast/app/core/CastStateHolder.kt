package com.huskycast.app.core

import android.content.Context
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

        // 启动时恢复上次闪退前保存的黑匣子日志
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

        // 安装全局未捕获异常拦截器，闪退前强制落盘堆栈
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
                // 控制日志文件体积，仅保留最新 80 行
                if (file.length() > 32 * 1024) {
                    val tail = file.readLines(Charsets.UTF_8).takeLast(60)
                    file.writeText(tail.joinToString("\n") + "\n", Charsets.UTF_8)
                }
            }
        }
    }
}
