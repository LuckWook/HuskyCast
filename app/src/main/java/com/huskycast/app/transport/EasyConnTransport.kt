package com.huskycast.app.transport

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.model.HuskyConfig
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

interface EasyConnTransport {
    fun startSession(context: Context, config: HuskyConfig): Result<String>
    fun pushAvccOrAnnexBFrame(frameBytes: ByteArray, isKeyFrame: Boolean)
    fun stopSession()
}

private data class DiscoveredHud(
    val name: String,
    val hostIp: String,
    val port: Int,
    val txtMap: Map<String, String>
)

class RidedaemonTransport : EasyConnTransport {

    private var sessionObj: Any? = null
    private var pushMethod: Method? = null
    private var stopMethod: Method? = null
    private var annexBConverter: Method? = null

    private fun unwrap(t: Throwable): Throwable {
        var cur: Throwable = t
        while (cur is InvocationTargetException && cur.targetException != null) {
            cur = cur.targetException
        }
        return cur
    }

    override fun startSession(context: Context, config: HuskyConfig): Result<String> {
        return try {
            val clazz = Class.forName("api.Api")
            annexBConverter = clazz.methods.firstOrNull {
                it.name.equals("buildAnnexBAU", ignoreCase = true) && it.parameterCount == 1
            }

            // 1. Use Android native NsdManager to discover _EasyConn._tcp. (bypasses Go SELinux netlink restriction)
            val hud = discoverViaAndroidNsd(context)
                ?: error("8秒内未通过 NsdManager 发现 _EasyConn._tcp. 仪表服务")

            CastStateHolder.log("NSD发现仪表: ${hud.name} @ ${hud.hostIp}:${hud.port} txt=${hud.txtMap}")

            // 2. Create MobileSession(MobileConfig, MobileCallback)
            val factory = clazz.methods.firstOrNull {
                it.name.equals("newMobileSession", ignoreCase = true)
            } ?: error("未找到 Api.newMobileSession")

            val args = factory.parameterTypes.map { pType ->
                buildArg(clazz, pType, config)
            }.toTypedArray()

            val session = factory.invoke(null, *args) ?: error("newMobileSession 返回 null")
            sessionObj = session
            val sessionClass = session.javaClass

            // 3. Build api.StreamHost and call setECHost(StreamHost)
            val setHost = sessionClass.methods.firstOrNull {
                it.name.equals("setECHost", ignoreCase = true) && it.parameterCount == 1
            } ?: error("未找到 setECHost(StreamHost)")

            val streamHostType = setHost.parameterTypes[0]
            val streamHostObj = buildStreamHost(clazz, streamHostType, hud, config)
            setHost.invoke(session, streamHostObj)
            CastStateHolder.log("已通过 setECHost 绑定 ${hud.hostIp}:${hud.port}")

            // 4. Start EasyConn session (EC init -> PXC :10922 -> Media :10921 / :10920)
            val start = sessionClass.methods.firstOrNull {
                it.name.equals("startSession", ignoreCase = true) && it.parameterCount == 0
            } ?: error("未找到 startSession()")

            CastStateHolder.log("正在启动 EasyConn 握手与推流服务...")
            start.invoke(session)

            pushMethod = sessionClass.methods.firstOrNull {
                it.name.equals("pushFrame", ignoreCase = true) && it.parameterCount == 1
            }
            stopMethod = sessionClass.methods.firstOrNull {
                it.name.equals("stopSession", ignoreCase = true) && it.parameterCount == 0
            }

            CastStateHolder.log("握手成功，推流通道已就绪！")
            Result.success("${hud.hostIp}:${hud.port}")
        } catch (t: Throwable) {
            val real = unwrap(t)
            val detail = "${real.javaClass.simpleName}: ${real.message}"
            CastStateHolder.log("真实错误: $detail")
            Result.failure(RuntimeException(detail, real))
        }
    }

    @Suppress("DEPRECATION")
    private fun discoverViaAndroidNsd(context: Context): DiscoveredHud? {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        val resultRef = AtomicReference<DiscoveredHud?>(null)
        val latch = CountDownLatch(1)

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                CastStateHolder.log("Android NSD 开始扫描 $regType ...")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                CastStateHolder.log("NSD 扫到服务: ${serviceInfo.serviceName}")
                try {
                    nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            CastStateHolder.log("NSD 解析失败 code=$errorCode")
                        }

                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            val ip = resolved.host?.hostAddress ?: return
                            val port = resolved.port
                            val txt = mutableMapOf<String, String>()
                            resolved.attributes?.forEach { (k, v) ->
                                txt[k] = if (v != null) String(v, Charsets.UTF_8) else ""
                            }
                            if (resultRef.compareAndSet(null, DiscoveredHud(resolved.serviceName, ip, port, txt))) {
                                latch.countDown()
                            }
                        }
                    })
                } catch (e: Throwable) {
                    CastStateHolder.log("NSD resolve 异常: ${e.message}")
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                CastStateHolder.log("NSD 启动失败 code=$errorCode")
                latch.countDown()
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }

        try {
            nsd.discoverServices("_EasyConn._tcp.", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            latch.await(8, TimeUnit.SECONDS)
        } finally {
            try {
                nsd.stopServiceDiscovery(discoveryListener)
            } catch (_: Throwable) {
            }
        }
        return resultRef.get()
    }

    private fun buildStreamHost(
        apiClass: Class<*>,
        streamHostType: Class<*>,
        hud: DiscoveredHud,
        config: HuskyConfig
    ): Any {
        val setters = streamHostType.methods
            .filter { it.name.startsWith("set") && it.parameterCount == 1 }
            .joinToString(",") { "${it.name}(${it.parameterTypes[0].simpleName})" }
        CastStateHolder.log("StreamHost字段: $setters")

        val pkgFromTxt = hud.txtMap.entries.firstOrNull { (k, _) ->
            k.contains("pkg", ignoreCase = true) || k.contains("package", ignoreCase = true) || k.contains("app", ignoreCase = true)
        }?.value?.takeIf { it.isNotBlank() } ?: config.expectedPackageName

        // Try Api factory returning StreamHost first
        val factory = apiClass.methods.firstOrNull { it.returnType == streamHostType }
        val hostObj = if (factory != null) {
            val sig = factory.parameterTypes.joinToString(",") { it.simpleName }
            CastStateHolder.log("使用 ${factory.name}($sig)")
            var strIdx = 0
            val fArgs = factory.parameterTypes.map { t ->
                when (t) {
                    String::class.java -> {
                        val v = when (strIdx) {
                            0 -> hud.hostIp
                            1 -> pkgFromTxt
                            else -> hud.name
                        }
                        strIdx++
                        v
                    }
                    Long::class.javaPrimitiveType, Long::class.java -> hud.port.toLong()
                    Int::class.javaPrimitiveType, Int::class.java -> hud.port
                    else -> null
                }
            }.toTypedArray()
            factory.invoke(null, *fArgs) ?: error("${factory.name} 返回 null")
        } else {
            val ctor = streamHostType.constructors.firstOrNull { it.parameterCount == 0 }
                ?: streamHostType.constructors.firstOrNull { !(it.parameterCount == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType) }
                ?: error("找不到 StreamHost 构造函数")
            if (ctor.parameterCount == 0) {
                ctor.newInstance()
            } else {
                var strIdx = 0
                val cArgs = ctor.parameterTypes.map { t ->
                    when (t) {
                        String::class.java -> {
                            val v = if (strIdx == 0) hud.hostIp else pkgFromTxt
                            strIdx++
                            v
                        }
                        Long::class.javaPrimitiveType, Long::class.java -> hud.port.toLong()
                        Int::class.javaPrimitiveType, Int::class.java -> hud.port
                        else -> null
                    }
                }.toTypedArray()
                ctor.newInstance(*cArgs)
            }
        }

        // Populate setters cleanly regardless of constructor order
        for (m in streamHostType.methods) {
            if (!m.name.startsWith("set") || m.parameterCount != 1) continue
            val p = m.parameterTypes[0]
            try {
                when {
                    (m.name.contains("ip", ignoreCase = true) ||
                        m.name.contains("host", ignoreCase = true) ||
                        m.name.contains("addr", ignoreCase = true)) && p == String::class.java ->
                        m.invoke(hostObj, hud.hostIp)
                    m.name.contains("port", ignoreCase = true) && p == Long::class.javaPrimitiveType ->
                        m.invoke(hostObj, hud.port.toLong())
                    m.name.contains("port", ignoreCase = true) && p == Int::class.javaPrimitiveType ->
                        m.invoke(hostObj, hud.port)
                    (m.name.contains("pkg", ignoreCase = true) ||
                        m.name.contains("package", ignoreCase = true) ||
                        m.name.contains("app", ignoreCase = true)) && p == String::class.java ->
                        m.invoke(hostObj, pkgFromTxt)
                    m.name.contains("name", ignoreCase = true) && p == String::class.java ->
                        m.invoke(hostObj, hud.name)
                }
            } catch (_: Throwable) {
            }
        }
        return hostObj
    }

    private fun buildArg(
        apiClass: Class<*>,
        paramType: Class<*>,
        config: HuskyConfig
    ): Any? {
        if (paramType == String::class.java) return config.expectedPackageName
        if (paramType.isInterface) {
            return Proxy.newProxyInstance(
                paramType.classLoader,
                arrayOf(paramType)
            ) { _, method, args ->
                val name = method.name
                val argSummary = args?.joinToString(", ") { it?.toString() ?: "null" } ?: ""
                if (name != "toString" && name != "hashCode" && name != "equals") {
                    CastStateHolder.log("HUD回调 $name($argSummary)")
                }
                when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        }

        val factory = apiClass.methods.filter { it.returnType == paramType }
            .minByOrNull { it.parameterCount }
            ?: error("找不到 ${paramType.name} 工厂方法")

        var longIdx = 0
        val fArgs = factory.parameterTypes.map { t ->
            when (t) {
                ByteArray::class.java -> ByteArray(0)
                Long::class.javaPrimitiveType, Long::class.java -> {
                    val v = when (longIdx) {
                        0 -> config.fps.toLong()
                        else -> 10L
                    }
                    longIdx++
                    v
                }
                String::class.java -> config.expectedPackageName
                Boolean::class.javaPrimitiveType, Boolean::class.java -> false
                else -> null
            }
        }.toTypedArray()

        val obj = factory.invoke(null, *fArgs) ?: error("${factory.name} 返回 null")
        for (m in obj.javaClass.methods) {
            if (m.parameterCount != 1) continue
            val p = m.parameterTypes[0]
            try {
                when {
                    m.name.equals("setTargetFPS", ignoreCase = true) && p == Long::class.javaPrimitiveType ->
                        m.invoke(obj, config.fps.toLong())
                    m.name.equals("setPhoneScreenWidth", ignoreCase = true) && p == Long::class.javaPrimitiveType ->
                        m.invoke(obj, config.width.toLong())
                    m.name.equals("setPhoneScreenHeight", ignoreCase = true) && p == Long::class.javaPrimitiveType ->
                        m.invoke(obj, config.height.toLong())
                    m.name.equals("setPhoneScreenRotation", ignoreCase = true) && p == Long::class.javaPrimitiveType ->
                        m.invoke(obj, 1L)
                    m.name.equals("setStartupTimeoutSec", ignoreCase = true) && p == Long::class.javaPrimitiveType ->
                        m.invoke(obj, 15L)
                    m.name.equals("setDiscoveryTimeoutSec", ignoreCase = true) && p == Long::class.javaPrimitiveType ->
                        m.invoke(obj, 10L)
                    m.name.equals("setTeardownTimeoutSec", ignoreCase = true) && p == Long::class.javaPrimitiveType ->
                        m.invoke(obj, 5L)
                    m.name.equals("setPhoneBrand", ignoreCase = true) && p == String::class.java ->
                        m.invoke(obj, Build.BRAND)
                    m.name.equals("setPhoneModel", ignoreCase = true) && p == String::class.java ->
                        m.invoke(obj, Build.MODEL)
                    m.name.equals("setPhoneOsVersion", ignoreCase = true) && p == String::class.java ->
                        m.invoke(obj, Build.VERSION.RELEASE)
                }
            } catch (_: Throwable) {
            }
        }
        return obj
    }

    override fun pushAvccOrAnnexBFrame(frameBytes: ByteArray, isKeyFrame: Boolean) {
        val session = sessionObj ?: return
        val push = pushMethod ?: return
        val payload = try {
            annexBConverter?.invoke(null, frameBytes) as? ByteArray ?: frameBytes
        } catch (_: Throwable) {
            frameBytes
        }
        try {
            push.invoke(session, payload)
        } catch (_: Throwable) {
        }
    }

    override fun stopSession() {
        val session = sessionObj
        sessionObj = null
        pushMethod = null
        if (session != null) {
            try {
                stopMethod?.invoke(session)
            } catch (_: Throwable) {
            }
        }
        stopMethod = null
    }
}
