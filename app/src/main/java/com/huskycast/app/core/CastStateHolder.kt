package com.huskycast.app.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    fun update(transform: (CastStatus) -> CastStatus) {
        _status.value = transform(_status.value)
    }

    fun log(line: String) {
        _status.value = _status.value.let { cur ->
            val updated = (cur.recentLogs + line).takeLast(40)
            cur.copy(recentLogs = updated)
        }
    }
}
