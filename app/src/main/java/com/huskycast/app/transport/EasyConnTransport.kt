package com.huskycast.app.transport

import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.model.HuskyConfig
import java.lang.reflect.InvocationTargetException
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

    private fun unwrap(t: Throwable): Throwable {
        var cur: Throwable = t
        while (cur is InvocationTargetException && cur.targetException != null) {
            cur = cur.targetException
        }
        return cur
    }

    override fun startSession(config: HuskyConfig): Result<String> {
        return try {
            val clazz = Class.forName("api.Api")
            annexBConverter = clazz.methods.firstOrNull {
                it.name.equals("buildAnnexBAU", ignoreCase = true) && it.parameterCount == 1
            }

            val factory = clazz.methods.firstOrNull {
                it.name.equals("newMobileSession", ignoreCase = true)
            } ?: error("未找到 Api.newMobileSession")

            val discoveredFromCallback = AtomicReference<Any?>(null)

            val args = factory.parameterTypes.map { pType ->
                buildArg(clazz, pType, config, discoveredFromCallback)
            }.toTypedArray()

            val session = factory.invoke(null, *args) ?: error("newMobileSession 返回 null")
            sessionObj = session
            val sessionClass = session.javaClass

            val sMethods = sessionClass.declaredMethods
                .filter { !it.name.startsWith("access$") && it.name != "incRefnum" }
                .joinToString(", ") { m ->
                    val ps = m.parameterTypes.joinToString("/") { it.simpleName }
                    "${m.name}($ps)"
                }
            CastStateHolder.log("Session方法: $sMethods")

            // 1. discoverHost()
            val discover = sessionClass.methods.firstOrNull {
                it.name.equals("discoverHost", ignoreCase = true) ||
                    it.name.contains("discover", ignoreCase = true)
            }
            var hostObj: Any? = null
            if (discover != null) {
                CastStateHolder.log("调用 ${discover.name}(${discover.parameterCount})...")
                hostObj = when (discover.parameterCount) {
                    0 -> discover.invoke(session)
                    1 -> discover.invoke(session, 8000L)
                    else -> null
                }
                CastStateHolder.log("发现结果: $hostObj")
            }
            if (hostObj == null) {
                hostObj = discoveredFromCallback.get()
            }

            // 2. setECHost(host)
            val setHost = sessionClass.methods.firstOrNull {
                it.name.equals("setECHost", ignoreCase = true)
            }
            if (setHost != null && hostObj != null && setHost.parameterCount == 1) {
                if (setHost.parameterTypes[0].isAssignableFrom(hostObj.javaClass)) {
                    setHost.invoke(session, hostObj)
                    CastStateHolder.log("已绑定主机: $hostObj")
                }
            }

            // 3. startSession()
            val start = sessionClass.methods.firstOrNull {
                it.name.equals("startSession", ignoreCase = true) ||
                    it.name.equals("start", ignoreCase = true)
            }
            if (start != null) {
                CastStateHolder.log("启动会话 ${start.name}...")
                when (start.parameterCount) {
                    0 -> start.invoke(session)
                    1 -> if (hostObj != null && start.parameterTypes[0].isAssignableFrom(hostObj.javaClass)) {
                        start.invoke(session, hostObj)
                    }
                    else -> CastStateHolder.log("start 参数数量: ${start.parameterCount}")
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

            CastStateHolder.log("推流通道就绪 (push=${pushMethod?.name})")
            Result.success(hostObj?.toString() ?: "EASYCONN_5G")
        } catch (t: Throwable) {
            val real = unwrap(t)
            val detail = "${real.javaClass.simpleName}:${real.message}"
            CastStateHolder.log("真实错误: $detail")
            Result.failure(RuntimeException(detail, real))
        }
    }

    private fun buildArg(
        apiClass: Class<*>,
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
                if (name != "toString" && name != "hashCode" && name != "equals") {
                    CastStateHolder.log("回调 $name($argSummary)")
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

        val getters = paramType.declaredMethods
            .filter { it.name.startsWith("get") && it.parameterCount == 0 }
            .joinToString(",") { it.name.removePrefix("get") }
        CastStateHolder.log("Config字段: $getters")

        val factoryMethods = apiClass.methods.filter { it.returnType == paramType }
        if (factoryMethods.isNotEmpty()) {
            val chosen = factoryMethods.minByOrNull { it.parameterCount }!!
            val fArgs = mapParams(chosen.parameterTypes, config)
            val obj = chosen.invoke(null, *fArgs)
            if (obj != null) {
                populateConfigSetters(obj, config)
                return obj
            }
        }

        val ctors = paramType.constructors.toList()
        val chosenCtor = ctors.firstOrNull { it.parameterCount == 0 }
            ?: ctors.firstOrNull { !(it.parameterCount == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType) }
            ?: ctors.firstOrNull()
            ?: error("找不到 ${paramType.name} 构造函数")

        val cArgs = mapParams(chosenCtor.parameterTypes, config)
        val obj = chosenCtor.newInstance(*cArgs)
        populateConfigSetters(obj, config)
        return obj
    }

    private fun mapParams(types: Array<Class<*>>, config: HuskyConfig): Array<Any?> {
        var longIdx = 0
        return types.map { t ->
            when (t) {
                String::class.java -> config.expectedPackageName
                Boolean::class.javaPrimitiveType, Boolean::class.java -> false
                Long::class.javaPrimitiveType, Long::class.java -> {
                    val v = when (longIdx) {
                        0 -> config.fps.toLong()
                        1 -> 5000L
                        2 -> 5000L
                        3 -> 5000L
                        else -> 5000L
                    }
                    longIdx++
                    v
                }
                Int::class.javaPrimitiveType, Int::class.java -> config.fps
                ByteArray::class.java -> ByteArray(0)
                else -> null
            }
        }.toTypedArray()
    }

    private fun populateConfigSetters(obj: Any, config: HuskyConfig) {
        for (m in obj.javaClass.methods) {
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
