package com.huskycast.app.transport

import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.model.HuskyConfig
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicReference

interface EasyConnTransport {
    fun startSession(config: HuskyConfig): Result<String>
    fun pushAvccOrAnnexBFrame(frameBytes: ByteArray, isKeyFrame: Boolean)
    fun stopSession()
}

class RidedaemonTransport : EasyConnTransport {

    private var sessionObj: Any? = null
    private var pushMethod: Method? = null
    private var stopMethod: Method? = null
    private var annexBConverter: Method? = null

    override fun startSession(config: HuskyConfig): Result<String> {
        return runCatching {
            val clazz = Class.forName("api.Api")
            CastStateHolder.log("hudlib.aar 加载成功，准备创建 MobileSession...")

            annexBConverter = clazz.methods.firstOrNull {
                it.name.equals("buildAnnexBAU", ignoreCase = true) && it.parameterCount == 1
            }

            val factory = clazz.methods.firstOrNull {
                it.name.equals("newMobileSession", ignoreCase = true)
            } ?: error("未找到 Api.newMobileSession")

            val discoveredFromCallback = AtomicReference<Any?>(null)

            val session = when (factory.parameterCount) {
                0 -> factory.invoke(null)
                1 -> factory.invoke(null, buildArg(factory.parameterTypes[0], config, discoveredFromCallback))
                2 -> factory.invoke(
                    null,
                    buildArg(factory.parameterTypes[0], config, discoveredFromCallback),
                    buildArg(factory.parameterTypes[1], config, discoveredFromCallback)
                )
                else -> error("Unsupported factory signature: ${factory.name}(${factory.parameterCount})")
            } ?: error("newMobileSession 返回 null")

            sessionObj = session
            val sessionClass = session.javaClass

            // 1. discoverHost()
            val discover = sessionClass.methods.firstOrNull {
                it.name.equals("discoverHost", ignoreCase = true) ||
                    it.name.contains("discover", ignoreCase = true)
            }
            var hostObj: Any? = null
            if (discover != null) {
                CastStateHolder.log("正在通过 mDNS 发现哈士奇 150 仪表...")
                hostObj = when (discover.parameterCount) {
                    0 -> discover.invoke(session)
                    1 -> discover.invoke(session, 5000L)
                    else -> null
                }
            }
            if (hostObj == null) {
                hostObj = discoveredFromCallback.get()
            }

            // 2. setECHost(host) if host was returned
            val setHost = sessionClass.methods.firstOrNull {
                it.name.equals("setECHost", ignoreCase = true)
            }
            if (setHost != null && hostObj != null && setHost.parameterCount == 1) {
                if (setHost.parameterTypes[0].isAssignableFrom(hostObj.javaClass)) {
                    setHost.invoke(session, hostObj)
                    CastStateHolder.log("已绑定仪表主机: $hostObj")
                }
            }

            // 3. startSession()
            val start = sessionClass.methods.firstOrNull {
                it.name.equals("startSession", ignoreCase = true) ||
                    it.name.equals("start", ignoreCase = true)
            }
            if (start != null) {
                CastStateHolder.log("正在启动 EasyConn 握手会话...")
                when (start.parameterCount) {
                    0 -> start.invoke(session)
                    1 -> if (hostObj != null && start.parameterTypes[0].isAssignableFrom(hostObj.javaClass)) {
                        start.invoke(session, hostObj)
                    }
                    else -> CastStateHolder.log("start 参数数量不匹配: ${start.parameterCount}")
                }
            }

            // 4. Bind pushFrame & stopSession
            pushMethod = sessionClass.methods.firstOrNull {
                (it.name.equals("pushFrame", ignoreCase = true) ||
                    it.name.contains("push", ignoreCase = true)) &&
                    it.parameterTypes.any { p -> p == ByteArray::class.java }
            }

            stopMethod = sessionClass.methods.firstOrNull {
                it.name.equals("stopSession", ignoreCase = true) ||
                    it.name.equals("stop", ignoreCase = true) ||
                    it.name.equals("close", ignoreCase = true)
            }

            CastStateHolder.log("EasyConn 推流通道已就绪 (push=${pushMethod?.name})")
            hostObj?.toString() ?: "EASYCONN_5G"
        }
    }

    private fun buildArg(
        paramType: Class<*>,
        config: HuskyConfig,
        discoveredRef: AtomicReference<Any?>
    ): Any? {
        if (paramType == String::class.java) return config.expectedPackageName
        if (paramType.isInterface) {
            return Proxy.newProxyInstance(
                paramType.classLoader,
                arrayOf(paramType)
            ) { _, method, args ->
                val name = method.name
                val argSummary = args?.joinToString(", ") { it?.toString() ?: "null" } ?: ""
                if (!name.equals("toString") && !name.equals("hashCode") && !name.equals("equals")) {
                    CastStateHolder.log("HUD回调 $name($argSummary)")
                    if (name.contains("host", ignoreCase = true) && args != null && args.isNotEmpty()) {
                        discoveredRef.set(args[0])
                    }
                }
                when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        }
        // Instantiate Go config struct via default constructor and populate known setters if present
        val obj = paramType.getDeclaredConstructor().newInstance()
        for (m in paramType.methods) {
            if (m.parameterCount != 1) continue
            val p = m.parameterTypes[0]
            try {
                when {
                    m.name.equals("setFPS", ignoreCase = true) && p == Long::class.javaPrimitiveType ->
                        m.invoke(obj, config.fps.toLong())
                    m.name.equals("setWidth", ignoreCase = true) && p == Long::class.javaPrimitiveType ->
                        m.invoke(obj, config.width.toLong())
                    m.name.equals("setHeight", ignoreCase = true) && p == Long::class.javaPrimitiveType ->
                        m.invoke(obj, config.height.toLong())
                    m.name.contains("package", ignoreCase = true) && p == String::class.java ->
                        m.invoke(obj, config.expectedPackageName)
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
            when (push.parameterCount) {
                1 -> push.invoke(session, payload)
                2 -> {
                    val second = push.parameterTypes[1]
                    when (second) {
                        Boolean::class.javaPrimitiveType, Boolean::class.java ->
                            push.invoke(session, payload, isKeyFrame)
                        Long::class.javaPrimitiveType, Long::class.java ->
                            push.invoke(session, payload, System.nanoTime())
                        else -> push.invoke(session, payload, 0)
                    }
                }
            }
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
