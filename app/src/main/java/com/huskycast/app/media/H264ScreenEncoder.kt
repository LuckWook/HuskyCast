package com.huskycast.app.media

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.model.HuskyConfig
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

class H264ScreenEncoder(
    private val mediaProjection: MediaProjection,
    private val config: HuskyConfig,
    private val onEncodedFrame: (ByteArray, Boolean) -> Unit
) {
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var workerThread: Thread? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private val running = AtomicBoolean(false)

    private var cachedSpsPps: ByteArray? = null

    // 5 寸摩托车 TFT 仪表标准 16 像素对齐分辨率 (800x480)
    private val encodeWidth = 800
    private val encodeHeight = 480

    fun start(densityDpi: Int) {
        if (!running.compareAndSet(false, true)) return

        try {
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    CastStateHolder.log("系统已停止屏幕共享")
                    stop()
                }
            }
            mediaProjection.registerCallback(callback, Handler(Looper.getMainLooper()))
            projectionCallback = callback

            val encoder = createConfiguredEncoder()
            val surface = encoder.createInputSurface()
            encoder.start()

            val display = mediaProjection.createVirtualDisplay(
                "HuskyCastDisplay",
                encodeWidth,
                encodeHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                null
            )

            codec = encoder
            inputSurface = surface
            virtualDisplay = display

            workerThread = Thread({ drainLoop(encoder) }, "HuskyCast-H264").apply { start() }
            CastStateHolder.log("H.264 编码器已启动: ${encodeWidth}x${encodeHeight} @ ${config.fps}fps")
        } catch (t: Throwable) {
            CastStateHolder.log("H.264 编码器启动失败: ${t.javaClass.simpleName}: ${t.message}")
            stop()
        }
    }

    private fun createConfiguredEncoder(): MediaCodec {
        val preferredFormat = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC,
            encodeWidth,
            encodeHeight
        ).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, config.bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, config.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
            setInteger(
                MediaFormat.KEY_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
            )
            setInteger(
                MediaFormat.KEY_LEVEL,
                MediaCodecInfo.CodecProfileLevel.AVCLevel31
            )
            setInteger(MediaFormat.KEY_LATENCY, 1)
        }

        val first = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        return try {
            first.configure(preferredFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            first
        } catch (e: Throwable) {
            runCatching { first.release() }
            CastStateHolder.log("编码器回退基础配置: ${e.message}")
            val fallbackFormat = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                encodeWidth,
                encodeHeight
            ).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, config.bitrateBps)
                setInteger(MediaFormat.KEY_FRAME_RATE, config.fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
            }
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        }
    }

    private fun drainLoop(encoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var frameCounter = 0
        var lastFpsTimestamp = System.currentTimeMillis()
        var lastSyncRequest = 0L
        var totalSent = 0L

        while (running.get()) {
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastSyncRequest >= 1500L) {
                lastSyncRequest = nowMs
                runCatching {
                    val params = Bundle().apply {
                        putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                    }
                    encoder.setParameters(params)
                }
            }

            val outIndex = try {
                encoder.dequeueOutputBuffer(info, 25_000)
            } catch (_: Throwable) {
                break
            }

            if (outIndex >= 0) {
                try {
                    val buffer = encoder.getOutputBuffer(outIndex)
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val raw = ByteArray(info.size)
                        buffer.get(raw)

                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0

                        if (isConfig) {
                            cachedSpsPps = raw
                            // 同时把 SPS/PPS 单独记录一次，方便核对
                            val head = raw.take(16).joinToString(" ") { "%02X".format(it) }
                            CastStateHolder.log("编码器输出 SPS/PPS (size=${raw.size}, head=$head)")
                        } else {
                            val au = buildCleanAnnexB(raw, isKey)
                            onEncodedFrame(au, isKey)
                            frameCounter++
                            totalSent++

                            val now = System.currentTimeMillis()
                            if (now - lastFpsTimestamp >= 1000) {
                                val fpsNow = frameCounter
                                frameCounter = 0
                                lastFpsTimestamp = now
                                CastStateHolder.update {
                                    it.copy(fpsActual = fpsNow, framesSent = totalSent)
                                }
                            }
                        }
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                } catch (_: Throwable) {
                    break
                }
            }
        }
    }

    private fun buildCleanAnnexB(rawFrame: ByteArray, isKeyFrame: Boolean): ByteArray {
        // 不再手动叠加 09 F0 AUD，直接交给 ridedaemon-lib 封装标准 Annex-B 帧
        if (!isKeyFrame) return rawFrame
        val spsPps = cachedSpsPps ?: return rawFrame
        // 如果编码器本身已在关键帧里带了 SPS(0x67)，就不重复拼
        if (rawFrame.size >= 5 &&
            rawFrame[0] == 0.toByte() && rawFrame[1] == 0.toByte() &&
            rawFrame[2] == 0.toByte() && rawFrame[3] == 1.toByte() &&
            (rawFrame[4].toInt() and 0x1F) == 7
        ) {
            return rawFrame
        }
        val out = ByteArrayOutputStream(spsPps.size + rawFrame.size)
        out.write(spsPps)
        out.write(rawFrame)
        return out.toByteArray()
    }

    fun stop() {
        running.set(false)
        val thread = workerThread
        workerThread = null
        if (thread != null && thread != Thread.currentThread()) {
            runCatching { thread.join(500) }
        }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { inputSurface?.release() }
        inputSurface = null
        projectionCallback?.let { cb ->
            runCatching { mediaProjection.unregisterCallback(cb) }
        }
        projectionCallback = null
    }
}
