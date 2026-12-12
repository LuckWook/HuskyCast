package com.huskycast.app.model

import android.content.Context

data class HuskyConfig(
    val ssid: String = "EASYCONN_5G-1850F2",
    val password: String = "12345678",
    val width: Int = 800,
    val height: Int = 360,
    val fps: Int = 20,
    val bitrateBps: Int = 2_500_000,
    val autoReconnect: Boolean = true,
    val expectedPackageName: String = "net.easyconn.motofun.wws"
)

object HuskyPrefs {
    private const val PREF_NAME = "huskycast_prefs"

    fun load(context: Context): HuskyConfig {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return HuskyConfig(
            ssid = sp.getString("ssid", "EASYCONN_5G-1850F2") ?: "EASYCONN_5G-1850F2",
            password = sp.getString("password", "12345678") ?: "12345678",
            width = sp.getInt("width", 800),
            height = sp.getInt("height", 360),
            fps = sp.getInt("fps", 20),
            bitrateBps = sp.getInt("bitrateBps", 2_500_000),
            autoReconnect = sp.getBoolean("autoReconnect", true),
            expectedPackageName = sp.getString("pkg", "net.easyconn.motofun.wws")
                ?: "net.easyconn.motofun.wws"
        )
    }

    fun save(context: Context, config: HuskyConfig) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString("ssid", config.ssid.trim())
            .putString("password", config.password)
            .putInt("width", config.width)
            .putInt("height", config.height)
            .putInt("fps", config.fps)
            .putInt("bitrateBps", config.bitrateBps)
            .putBoolean("autoReconnect", config.autoReconnect)
            .putString("pkg", config.expectedPackageName.trim())
            .apply()
    }
}
