package com.huskycast.app.transport

import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.model.HuskyConfig
import java.lang.reflect.Method

interface EasyConnTransport {
    fun startSession(config: HuskyConfig): Result<String>
    fun pushAvccOrAnnexBFrame(frameBytes: ByteArray, isKeyFrame: Boolean)
    fun stopSession()
}

/**
 * Reflection-safe adapter over gomobile-generated hudlib.aar (vincenzobpt/ridedaemon-lib).
 * Keeps Gradle compilation resilient to minor upstream API signature shifts while logging
 * exact available methods for troubleshooting.
 */
class RidedaemonTransport : EasyConnTransport {

    private var sessionObj: Any? = null
    private var pushMethod: Method? = null
    private var stopMethod: Method? = null
    private var apiClass: Class<*>? = null
    private var annexBConverter: Method? = null

    override fun startSession(config: HuskyConfig): Result<String> {
        return runCatching {
            val clazz = Class.forName("api.Api")
            apiClass = clazz
            CastStateHolder.log("hudlib.aar 加载成功，正在探测 MobileSession 接口...")

            annexBConverter = clazz.methods.firstOrNull {
                it.name.equals("buildAnnexBAU", ignoreCase = true) && it.parameterCount == 1
            }

            // Locate factory method creating MobileSession
            val factory = clazz.methods.firstOrNull {
                it.name.contains("newMobileSession", ignoreCase = true) ||
                    it.name.contains("newSession", ignoreCase = true)
            } ?: error(
                "未在 api.Api 中找到 MobileSession 构造函数，可用方法: " +
                    clazz.methods.joinToString { "${it.name}(${it.parameterCount})" }
            )

            val session = when (factory.parameterCount) {
                0 -> factory.invoke(null)
                1 -> factory.invoke(null, config.expectedPackageName)
                else -> error("Unsupported factory signature: ${factory.name}(${factory.parameterCount})")
            } ?: error("MobileSession 创建返回 null")

            sessionObj = session
            val sessionClass = session.javaClass
            CastStateHolder.log(
                "MobileSession 方法列表: " +
                    sessionClass.declaredMethods.joinToString { "${it.name}(${it.parameterCount})" }
            )

            // Step 1: mDNS discovery if exposed
            val discover = sessionClass.methods.firstOrNull {
                it.name.contains("discover", ignoreCase = true)
            }
            var discoveredHost = "EasyConn-HUD"
            if (discover != null) {
                val res = when (discover.parameterCount) {
                    0 -> discover.invoke(session)
                    1 -> discover.invoke(session, 5000L)
                    else -> null
                }
                if (res != null) discoveredHost = res.toString()
                CastStateHolder.log("mDNS 发现结果: $discoveredHost")
            }

            // Step 2: Start streaming session
            val start = sessionClass.methods.firstOrNull {
                it.name.equals("start", ignoreCase = true) ||
                    it.name.contains("startSession", ignoreCase = true)
            }
            if (start != null) {
                when (start.parameterCount) {
                    0 -> start.invoke(session)
                    1 -> start.invoke(session, discoveredHost)
                    2 -> start.invoke(session, config.width.toLong(), config.height.toLong())
                    else -> CastStateHolder.log("跳过未知参数数量的 start 方法: ${start.parameterCount}")
                }
            }

            pushMethod = sessionClass.methods.firstOrNull {
                (it.name.contains("push", ignoreCase = true) ||
                    it.name.contains("send", ignoreCase = true) ||
                    it.name.contains("write", ignoreCase = true)) &&
                    it.parameterTypes.any { p -> p == ByteArray::class.java }
            }

            stopMethod = sessionClass.methods.firstOrNull {
                it.name.equals("stop", ignoreCase = true) ||
                    it.name.equals("close", ignoreCase = true)
            }

            CastStateHolder.log("EasyConn 会话已就绪 (push=${pushMethod?.name})")
            discoveredHost
        }
    }

    override fun pushAvccOrAnnexBFrame(frameBytes: ByteArray, isKeyFrame: Boolean) {
        val session = sessionObj ?: return
        val push = pushMethod ?: return
        val payload = runCatching {
            annexBConverter?.invoke(null, frameBytes) as? ByteArray ?: frameBytes
        }.getOrDefault(frameBytes)

        runCatching {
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
