package com.huskycast.app.transport

import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.ParcelFileDescriptor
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

            // 1. Android 原生 NsdManager 发现仪表
            val dash = discoverDashViaNsd(context, config.expectedPackageName)
            CastStateHolder.log("NSD发现仪表: ${dash.hostName} @ ${dash.ip}:${dash.port}")

            // 2. 加载 hudlib.aar 并创建 MobileConfig
            val apiClass = Class.forName("api.Api")
            val newCfg = apiClass.methods.firstOrNull {
                it.name == "newMobileConfig" && it.parameterCount == 6
            } ?: error("未找到 Api.newMobileConfig(6)")

            // 先用安全默认值构造，再用明确 setter 逐项覆盖所有关键参数
            val mobileConfig = newCfg.invoke(
                null,
                byteArrayOf(),
                10L,
                3L,
                15L,
                5L,
                config.fps.toLong()
            ) ?: error("newMobileConfig 返回 null")

            setConfigLong(mobileConfig, "setPhoneScreenWidth", config.width.toLong())
            setConfigLong(mobileConfig, "setPhoneScreenHeight", config.height.toLong())
            setConfigLong(mobileConfig, "setTargetFPS", config.fps.toLong())
            setConfigLong(mobileConfig, "setDiscoveryTimeoutSec", 10L)
            setConfigLong(mobileConfig, "setDiscoveryTries", 3L)
            setConfigLong(mobileConfig, "setStartupTimeoutSec", 15L)
            setConfigLong(mobileConfig, "setTeardownTimeoutSec", 5L)
            setConfigBool(mobileConfig, "setProactivePxcHeartbeatEnabled", true)
            setConfigBool(mobileConfig, "setPlainVideoFramingAllowed", true)
            setConfigBool(mobileConfig, "setAppStatusNotifyEnabled", true)
            setConfigString(mobileConfig, "setPhoneBrand", Build.BRAND ?: "Android")
            setConfigString(mobileConfig, "setPhoneModel", Build.MODEL ?: "Phone")
            setConfigString(mobileConfig, "setPhoneOsVersion", Build.VERSION.RELEASE ?: "14")
            setConfigString(mobileConfig, "setTimeZoneID", TimeZone.getDefault().id)
            setConfigLong(mobileConfig, "setTimeZoneOffsetSeconds", (TimeZone.getDefault().rawOffset / 1000).toLong())

            CastStateHolder.log("MobileConfig 已配置: ${config.width}x${config.height}@${config.fps}fps, 主动心跳=开")

            // 3. 创建 MobileCallback 代理
            val callbackInterface = Class.forName("api.MobileCallback")
            val callbackProxy = Proxy.newProxyInstance(
                callbackInterface.classLoader,
                arrayOf(callbackInterface)
            ) { _, method, args ->
                val name = method.name
                val detail = args?.joinToString(", ") { it?.toString() ?: "null" } ?: ""
                if (!name.contains("frame", ignoreCase = true)) {
                    CastStateHolder.log("HUD回调 $name($detail)")
                }
                null
            }

            // 4. 创建 MobileSession
            val newSession = apiClass.methods.firstOrNull {
                it.name == "newMobileSession" && it.parameterCount == 2
            } ?: error("未找到 Api.newMobileSession(2)")

            val session = newSession.invoke(null, mobileConfig, callbackProxy)
                ?: error("newMobileSession 返回 null")
            sessionObj = session
            val sessionClass = session.javaClass

            // 5. 绑定 StreamHost(ip, portStr, packageName)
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
            CastStateHolder.log("已绑定主机 ${dash.ip}:${dash.port}")

            // 6. 强制通过仪表 Wi-Fi 网卡建立 TCP 连接并安全移交 fd
            val startWithFd = sessionClass.methods.firstOrNull {
                it.name == "startSessionWithSocketFd" && it.parameterCount == 1
            }

            try {
                if (startWithFd != null) {
                    CastStateHolder.log("通过 Wi-Fi 网卡直连 TCP ${dash.ip}:${dash.port} ...")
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

            CastStateHolder.log("握手成功，开始向哈士奇 150 推流！(push=${pushMethod?.name})")
            "${dash.ip}:${dash.port}"
        }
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
            if (count == 1L || count == 10L || count == 60L) {
                val head = frameBytes.take(10).joinToString(" ") { "%02X".format(it) }
                CastStateHolder.log("已推流第 $count 帧 (size=${frameBytes.size}, key=$isKeyFrame, head=$head)")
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
        val session = sessionObj
        sessionObj = null
        pushMethod = null
        if (session != null) {
            runCatching { stopMethod?.invoke(session) }
        }
        stopMethod = null
    }
}
