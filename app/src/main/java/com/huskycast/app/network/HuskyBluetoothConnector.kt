package com.huskycast.app.network

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.huskycast.app.core.CastStateHolder

/**
 * Connects to the 2022 SYM Husky 150 BLE/Classic EasyConn Bluetooth endpoints
 * alongside the 5GHz Wi-Fi projection channel without hijacking helmet A2DP audio.
 */
class HuskyBluetoothConnector(private val context: Context) {

    private var activeGatt: BluetoothGatt? = null

    @SuppressLint("MissingPermission")
    fun connectDashboard(
        classicName: String = "Easyconn-0215",
        bleMac: String = "57:8C:4D:DD:B9:87"
    ) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            CastStateHolder.log("蓝牙: 未授予蓝牙连接权限，跳过蓝牙联动")
            return
        }

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter = btManager?.adapter ?: return
        if (!adapter.isEnabled) {
            CastStateHolder.log("蓝牙: 手机蓝牙未开启，仅走 Wi-Fi 投屏")
            return
        }

        // 1. Check paired classic EasyConn device
        try {
            val paired = adapter.bondedDevices?.firstOrNull {
                it.name?.equals(classicName, ignoreCase = true) == true ||
                    it.name?.startsWith("Easyconn", ignoreCase = true) == true
            }
            if (paired != null) {
                CastStateHolder.log("蓝牙: 已检测到配对仪表 ${paired.name}")
            } else {
                CastStateHolder.log("蓝牙: 尚未在系统设置配对 $classicName（可稍后手动配对一次）")
            }
        } catch (_: Throwable) {
        }

        // 2. Auto-connect BLE GATT (Easyconn_LE-B987) with autoConnect=true
        try {
            disconnect()
            val bleDevice = adapter.getRemoteDevice(bleMac)
            CastStateHolder.log("蓝牙: 正在连接 BLE 仪表 ($bleMac)...")
            activeGatt = bleDevice.connectGatt(
                context,
                true,
                object : BluetoothGattCallback() {
                    override fun onConnectionStateChange(
                        gatt: BluetoothGatt,
                        status: Int,
                        newState: Int
                    ) {
                        when (newState) {
                            BluetoothProfile.STATE_CONNECTED ->
                                CastStateHolder.log("蓝牙: BLE 仪表已连接")
                            BluetoothProfile.STATE_DISCONNECTED ->
                                CastStateHolder.log("蓝牙: BLE 仪表已断开 (status=$status)")
                        }
                    }
                },
                BluetoothDevice.TRANSPORT_LE
            )
        } catch (e: Throwable) {
            CastStateHolder.log("蓝牙: BLE 连接异常 ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        try {
            activeGatt?.disconnect()
            activeGatt?.close()
        } catch (_: Throwable) {
        }
        activeGatt = null
    }
}
