package com.huskycast.app.media

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.view.Surface
import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.model.HuskyConfig
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Encodes the Android screen / single app into H.264 Annex-B Access Units tailored for
 * EasyConn motorcycle TFT decoders (Baseline profile, frequent IDR frames, AUD prefix).
 */
class H264ScreenEncoder(
    private val mediaProjection: MediaProjection,
    private val config: HuskyConfig,
    private val onEncodedFrame: (ByteArray, Boolean) -> Unit
) {
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var workerThread: Thread? = null
    private val running = AtomicBoolean(false)

    private var cachedSpsPps: ByteArray? = null

    fun start(densityDpi: Int) {
        if (!running.compareAndSet(false, true)) return

        val format = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC,
            config.width,
            config.height
        ).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, config.bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, config.fps)
            // EasyConn motorcycle decoders tolerate little reference loss -> frequent IDR frames
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(
                MediaFormat.KEY_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
            )
            setInteger(MediaFormat.KEY_LATENCY, 1)
        }

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = encoder.createInputSurface()
        encoder.start()

        val display = mediaProjection.createVirtualDisplay(
            "HuskyCastDisplay",
            config.width,
            config.height,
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
        CastStateHolder.log("H.264 编码器已启动: ${config.width}x${config.height} @ ${config.fps}fps")
    }

    private fun drainLoop(encoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var frameCounter = 0
        var lastFpsTimestamp = System.currentTimeMillis()
        var totalSent = 0L

        while (running.get()) {
            val outIndex = runCatching { encoder.dequeueOutputBuffer(info, 25_000) }.getOrElse {
                break
            }
            if (outIndex >= 0) {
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
                    } else {
                        val au = buildAnnexBAccessUnit(raw, isKey)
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
            }
        }
    }

    private fun buildAnnexBAccessUnit(rawFrame: ByteArray, isKeyFrame: Boolean): ByteArray {
        val out = ByteArrayOutputStream(rawFrame.size + 64)
        // AUD NAL unit (00 00 00 01 09 F0) expected by EasyConn motorcycle decoders
        out.write(byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x09, 0xF0.toByte()))
        if (isKeyFrame) {
            cachedSpsPps?.let { out.write(it) }
        }
        out.write(rawFrame)
        return out.toByteArray()
    }

    fun stop() {
        running.set(false)
        runCatching { workerThread?.join(500) }
        workerThread = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { inputSurface?.release() }
        inputSurface = null
    }
}
