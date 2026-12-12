package com.huskycast.app.transport

import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.model.HuskyConfig
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

interface EasyConnTransport {
    fun startSession(context: Context, wifiNetwork: Network?, config: HuskyConfig): Result<String>
    fun pushAvccOrAnnexBFrame(frameBytes: ByteArray, isKeyFrame: Boolean)
    fun stopSession()
}

private data class DiscoveredDash(
    val ip: String,
    val port: Int,
    val packageName: String,
    val hostName: String
)

class RidedaemonTransport : EasyConnTransport {

    private var sessionObj: Any? = null
    private var pushMethod: Method? = null
    private var stopMethod: Method? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val pushedFrames = AtomicLong(0L)
    private val pushErrors = AtomicInteger(0)

    override fun startSession(
        context: Context,
        wifiNetwork: Network?,
        config: HuskyConfig
    ): Result<String> {
        return runCatching {
            stopSession()
            pushedFrames.set(0L)
            pushErrors.set(0)
            acquireBackgroundLocks(context)

            val dash = discoverDashViaNsd(context, config.expectedPackageName)
            CastStateHolder.log("NSD发现仪表: ${dash.hostName} @ ${dash.ip}:${dash.port}")

            val apiClass = Class.forName("api.Api")
            val newCfg = apiClass.methods.firstOrNull {
                it.name == "newMobileConfig" && it.parameterCount == 6
            } ?: error("未找到 Api.newMobileConfig(6)")

            val mobileConfig = newCfg.invoke(
                null,
                byteArrayOf(),
                10L,
                3L,
                15L,
                5L,
                config.fps.toLong()
            ) ?: error("newMobileConfig 返回 null")

            setConfigLong(mobileConfig, "setPhoneScreenWidth", 800L)
            setConfigLong(mobileConfig, "setPhoneScreenHeight", 352L)
            setConfigLong(mobileConfig, "setTargetFPS", config.fps.toLong())
            setConfigLong(mobileConfig, "setDiscoveryTimeoutSec", 10L)
            setConfigLong(mobileConfig, "setDiscoveryTries", 3L)
            setConfigLong(mobileConfig, "setStartupTimeoutSec", 15L)
            setConfigLong(mobileConfig, "setTeardownTimeoutSec", 5L)
            // 关闭主动心跳探测，防止哈士奇仪表不回复探测包而被误判超时断开
            setConfigBool(mobileConfig, "setProactivePxcHeartbeatEnabled", false)
            setConfigBool(mobileConfig, "setAppStatusNotifyEnabled", true)
            setConfigString(mobileConfig, "setPhoneBrand", Build.BRAND ?: "Android")
            setConfigString(mobileConfig, "setPhoneModel", Build.MODEL ?: "Phone")
            setConfigString(mobileConfig, "setPhoneOsVersion", Build.VERSION.RELEASE ?: "14")
            setConfigString(mobileConfig, "setTimeZoneID", TimeZone.getDefault().id)
            setConfigLong(mobileConfig, "setTimeZoneOffsetSeconds", (TimeZone.getDefault().rawOffset / 1000).toLong())

            CastStateHolder.log("MobileConfig 已配置: 800x352@${config.fps}fps (已开启后台保活锁)")

            val callbackInterface = Class.forName("api.MobileCallback")
            val callbackProxy = Proxy.newProxyInstance(
                callbackInterface.classLoader,
                arrayOf(callbackInterface)
            ) { _, method, args ->
                val name = method.name
                if (!name.contains("frame", ignoreCase = true) && name != "onEvent") {
                    val detail = args?.joinToString(", ") { it?.toString() ?: "null" } ?: ""
                    CastStateHolder.log("HUD回调 $name($detail)")
                }
                null
            }

            val newSession = apiClass.methods.firstOrNull {
                it.name == "newMobileSession" && it.parameterCount == 2
            } ?: error("未找到 Api.newMobileSession(2)")

            val session = newSession.invoke(null, mobileConfig, callbackProxy)
                ?: error("newMobileSession 返回 null")
            sessionObj = session
            val sessionClass = session.javaClass

            val newStreamHost = apiClass.methods.firstOrNull {
                it.name == "newStreamHost" && it.parameterCount == 3
            } ?: error("未找到 Api.newStreamHost(3)")

            val streamHost = newStreamHost.invoke(
                null,
                dash.ip,
                dash.port.toString(),
                dash.packageName
            ) ?: error("newStreamHost 返回 null")

            sessionClass.methods.firstOrNull {
                it.name == "setECHost" && it.parameterCount == 1
            }?.invoke(session, streamHost)

            val startWithFd = sessionClass.methods.firstOrNull {
                it.name == "startSessionWithSocketFd" && it.parameterCount == 1
            }

            try {
                if (startWithFd != null) {
                    val socketFactory = wifiNetwork?.socketFactory ?: SocketFactory.getDefault()
                    val sock = socketFactory.createSocket()
                    sock.tcpNoDelay = true
                    sock.connect(InetSocketAddress(dash.ip, dash.port), 5000)

                    val pfd = ParcelFileDescriptor.fromSocket(sock)
                    val dupPfd = pfd.dup()
                    val detachedFd = dupPfd.detachFd().toLong()
                    runCatching { sock.close() }

                    CastStateHolder.log("TCP 直连成功 (fd=$detachedFd), 启动 EasyConn 握手...")
                    startWithFd.invoke(session, detachedFd)
                } else {
                    val startPlain = sessionClass.methods.firstOrNull {
                        it.name == "startSession" && it.parameterCount == 0
                    } ?: error("未找到 startSession / startSessionWithSocketFd")
                    startPlain.invoke(session)
                }
            } catch (e: InvocationTargetException) {
                val root = e.targetException ?: e
                CastStateHolder.log("真实错误: ${root.message}")
                throw root
            }

            pushMethod = sessionClass.methods.firstOrNull {
                it.name == "pushFrame" && it.parameterCount == 1
            }
            stopMethod = sessionClass.methods.firstOrNull {
                it.name == "stopSession" && it.parameterCount == 0
            }

            CastStateHolder.log("握手成功，开始向哈士奇 150 稳定推流！")
            "${dash.ip}:${dash.port}"
        }
    }

    private fun acquireBackgroundLocks(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HuskyCast::StreamWakeLock").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L)
            }
        }
        runCatching {
            val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "HuskyCast::WifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseBackgroundLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    private fun setConfigLong(target: Any, methodName: String, value: Long) {
        runCatching {
            target.javaClass.getMethod(methodName, Long::class.javaPrimitiveType).invoke(target, value)
        }
    }

    private fun setConfigBool(target: Any, methodName: String, value: Boolean) {
        runCatching {
            target.javaClass.getMethod(methodName, Boolean::class.javaPrimitiveType).invoke(target, value)
        }
    }

    private fun setConfigString(target: Any, methodName: String, value: String) {
        runCatching {
            target.javaClass.getMethod(methodName, String::class.java).invoke(target, value)
        }
    }

    private fun discoverDashViaNsd(context: Context, fallbackPkg: String): DiscoveredDash {
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        val latch = CountDownLatch(1)
        var resolvedDash: DiscoveredDash? = null

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                CastStateHolder.log("Android NSD 开始扫描 $regType ...")
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                try {
                    @Suppress("DEPRECATION")
                    nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}

                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            val ip = serviceInfo.host?.hostAddress ?: "192.168.49.1"
                            val port = if (serviceInfo.port > 0) serviceInfo.port else 10930
                            val attrs = serviceInfo.attributes ?: emptyMap()
                            val txtMap = attrs.mapValues { (_, v) ->
                                v?.toString(Charsets.UTF_8) ?: ""
                            }
                            val pkg = txtMap["packagename"]?.takeIf { it.isNotBlank() } ?: fallbackPkg
                            resolvedDash = DiscoveredDash(
                                ip = ip,
                                port = port,
                                packageName = pkg,
                                hostName = serviceInfo.serviceName ?: "EasyConn"
                            )
                            latch.countDown()
                        }
                    })
                } catch (_: Throwable) {
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                latch.countDown()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }

        try {
            nsdManager.discoverServices("_EasyConn._tcp.", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            latch.await(4, TimeUnit.SECONDS)
        } finally {
            runCatching { nsdManager.stopServiceDiscovery(discoveryListener) }
        }

        return resolvedDash ?: DiscoveredDash(
            ip = "192.168.49.1",
            port = 10930,
            packageName = fallbackPkg,
            hostName = "EasyConn-Fallback"
        )
    }

    override fun pushAvccOrAnnexBFrame(frameBytes: ByteArray, isKeyFrame: Boolean) {
        val session = sessionObj ?: return
        val push = pushMethod ?: return
        try {
            push.invoke(session, frameBytes)
            val count = pushedFrames.incrementAndGet()
            if (count == 1L || count == 60L) {
                CastStateHolder.log("已稳定推流 $count 帧 (size=${frameBytes.size}, key=$isKeyFrame)")
            }
        } catch (e: InvocationTargetException) {
            if (pushErrors.incrementAndGet() <= 3) {
                CastStateHolder.log("pushFrame 报错: ${e.targetException?.message ?: e.message}")
            }
        } catch (t: Throwable) {
            if (pushErrors.incrementAndGet() <= 3) {
                CastStateHolder.log("pushFrame 异常: ${t.message}")
            }
        }
    }

    override fun stopSession() {
        releaseBackgroundLocks()
        val session = sessionObj
        sessionObj = null
        pushMethod = null
        if (session != null) {
            runCatching { stopMethod?.invoke(session) }
        }
        stopMethod = null
    }
}
