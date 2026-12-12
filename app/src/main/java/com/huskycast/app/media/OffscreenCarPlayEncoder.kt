package com.huskycast.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.BatteryManager
import android.view.Surface
import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.core.CastStatus
import com.huskycast.app.core.ConnectionState
import com.huskycast.app.model.HuskyConfig
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 真·息屏直推渲染编码器：
 * 不依赖 MediaProjection 录屏，直接在离屏 Surface 上以 800x352 绘制 CarPlay 骑行界面
 * （高德实时转向导航 + GPS 车速 + 汽水音乐封面/歌名 + 时钟电量），
 * 手机按物理电源键彻底锁屏息屏放兜里，车机依然全程高亮实时更新。
 */
class OffscreenCarPlayEncoder(
    private val context: Context,
    private val config: HuskyConfig,
    private val onEncodedFrame: (ByteArray, Boolean) -> Unit
) {
    private val encodeWidth = 800
    private val encodeHeight = 352
    private val targetFps = 15
    private val bitrateBps = 1_200_000

    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var renderThread: Thread? = null
    private var drainThread: Thread? = null
    private val running = AtomicBoolean(false)
    private var cachedSpsPps: ByteArray? = null

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    fun start() {
        if (!running.compareAndSet(false, true)) return
        try {
            val encoder = createConfiguredEncoder()
            val surface = encoder.createInputSurface()
            encoder.start()

            codec = encoder
            inputSurface = surface

            drainThread = Thread({ drainLoop(encoder) }, "HuskyCast-OffscreenDrain").apply { start() }
            renderThread = Thread({ renderLoop(surface) }, "HuskyCast-OffscreenRender").apply { start() }
            CastStateHolder.log("真·息屏直推已启动: ${encodeWidth}x${encodeHeight} @ ${targetFps}fps（可按电源键锁屏）")
        } catch (t: Throwable) {
            CastStateHolder.log("息屏直推启动失败: ${t.javaClass.simpleName}: ${t.message}")
            stop()
        }
    }

    private fun createConfiguredEncoder(): MediaCodec {
        val preferred = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC,
            encodeWidth,
            encodeHeight
        ).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            setInteger(MediaFormat.KEY_FRAME_RATE, targetFps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
            setInteger(MediaFormat.KEY_LATENCY, 1)
        }
        val first = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        return try {
            first.configure(preferred, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            first
        } catch (_: Throwable) {
            runCatching { first.release() }
            val fallback = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                encodeWidth,
                encodeHeight
            ).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                setInteger(MediaFormat.KEY_FRAME_RATE, targetFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(fallback, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        }
    }

    private fun renderLoop(surface: Surface) {
        val frameIntervalMs = 1000L / targetFps
        var lastBatCheck = 0L
        var batteryPct = getBatteryPercent()

        while (running.get()) {
            val startMs = System.currentTimeMillis()
            if (startMs - lastBatCheck >= 15_000L) {
                lastBatCheck = startMs
                batteryPct = getBatteryPercent()
            }

            try {
                val canvas = try {
                    surface.lockHardwareCanvas()
                } catch (_: Throwable) {
                    surface.lockCanvas(null)
                }
                if (canvas != null) {
                    try {
                        drawCarPlayHud(canvas, CastStateHolder.status.value, batteryPct)
                    } finally {
                        surface.unlockCanvasAndPost(canvas)
                    }
                }
            } catch (_: Throwable) {
                break
            }

            val elapsed = System.currentTimeMillis() - startMs
            val sleepMs = frameIntervalMs - elapsed
            if (sleepMs > 2L) {
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun drawCarPlayHud(canvas: Canvas, status: CastStatus, batteryPct: Int) {
        val w = encodeWidth.toFloat()
        val h = encodeHeight.toFloat()

        // 1. 深邃渐变底图
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(Color.parseColor("#070A0F"), Color.parseColor("#0F1724"), Color.parseColor("#080C12")),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#141B25") }
        val cardBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.parseColor("#243245")
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        // 2. 左侧 CarPlay 胶囊 Dock (x: 12..88)
        val dockRect = RectF(12f, 12f, 88f, h - 12f)
        canvas.drawRoundRect(dockRect, 22f, 22f, cardFill)
        canvas.drawRoundRect(dockRect, 22f, 22f, cardBorder)

        // 时钟
        textPaint.color = Color.WHITE
        textPaint.textSize = 22f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(timeFormat.format(Date()), dockRect.centerX(), 46f, textPaint)

        // 连接绿灯 + 电量
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (status.state == ConnectionState.STREAMING) Color.parseColor("#00E5A0") else Color.parseColor("#FFB74D")
        }
        canvas.drawCircle(dockRect.centerX() - 18f, 68f, 5f, dotPaint)
        textPaint.color = Color.parseColor("#9BA7B4")
        textPaint.textSize = 14f
        textPaint.typeface = Typeface.DEFAULT
        canvas.drawText("$batteryPct%", dockRect.centerX() + 8f, 73f, textPaint)

        // Dock 装饰图标（高德蓝 / 汽水绿）
        val navIconRect = RectF(26f, 118f, 74f, 166f)
        val navIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(26f, 118f, 74f, 166f, Color.parseColor("#2B95FF"), Color.parseColor("#1158D6"), Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(navIconRect, 14f, 14f, navIconPaint)
        textPaint.color = Color.WHITE
        textPaint.textSize = 18f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText("导", navIconRect.centerX(), navIconRect.centerY() + 7f, textPaint)

        val musIconRect = RectF(26f, 184f, 74f, 232f)
        val musIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(26f, 184f, 74f, 232f, Color.parseColor("#00F0A8"), Color.parseColor("#00996D"), Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(musIconRect, 14f, 14f, musIconPaint)
        textPaint.color = Color.parseColor("#061611")
        canvas.drawText("乐", musIconRect.centerX(), musIconRect.centerY() + 7f, textPaint)

        // 底部息屏标记
        textPaint.color = Color.parseColor("#00E5A0")
        textPaint.textSize = 13f
        canvas.drawText("息屏", dockRect.centerX(), h - 42f, textPaint)
        textPaint.color = Color.parseColor("#7D8DA1")
        canvas.drawText("直推", dockRect.centerX(), h - 24f, textPaint)

        // 3. 中左主卡：高德实时导航 HUD / 车速表 (x: 100..492)
        val mainRect = RectF(100f, 12f, 492f, h - 12f)
        val mainFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (status.navActive) Color.parseColor("#0E1E32") else Color.parseColor("#141B25")
        }
        val mainBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = if (status.navActive) Color.parseColor("#2563EB") else Color.parseColor("#243245")
        }
        canvas.drawRoundRect(mainRect, 24f, 24f, mainFill)
        canvas.drawRoundRect(mainRect, 24f, 24f, mainBorder)

        // 主卡顶部栏
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = if (status.navActive) Color.parseColor("#38BDF8") else Color.parseColor("#00E5A0")
        textPaint.textSize = 18f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText(if (status.navActive) "● 高德实时导航" else "● SYM HUSKY 150", 122f, 46f, textPaint)

        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.color = Color.parseColor("#B5C3D4")
        textPaint.textSize = 16f
        textPaint.typeface = Typeface.DEFAULT
        val topRightTag = if (status.navActive) {
            String.format(Locale.US, "%02.0f km/h", status.speedKmh)
        } else {
            "${status.fpsActual} FPS · 息屏直推"
        }
        canvas.drawText(topRightTag, 470f, 46f, textPaint)

        if (status.navActive) {
            // 绘制大号 CarPlay 转向箭头块
            val arrowBox = RectF(122f, 88f, 224f, 190f)
            val arrowBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(122f, 88f, 224f, 190f, Color.parseColor("#2563EB"), Color.parseColor("#0284C7"), Shader.TileMode.CLAMP)
            }
            canvas.drawRoundRect(arrowBox, 20f, 20f, arrowBg)
            drawTurnArrow(canvas, arrowBox, status.navTurnType)

            // 主导航指令（支持两行自动换行）
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = Color.WHITE
            textPaint.textSize = 30f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            val primary = status.navPrimaryText
            if (primary.length > 9) {
                canvas.drawText(primary.take(9), 242f, 130f, textPaint)
                canvas.drawText(primary.drop(9).take(10), 242f, 170f, textPaint)
            } else {
                canvas.drawText(primary, 242f, 150f, textPaint)
            }

            // 次级信息（剩余里程/时间/路名）
            textPaint.color = Color.parseColor("#93C5FD")
            textPaint.textSize = 19f
            textPaint.typeface = Typeface.DEFAULT
            canvas.drawText(status.navSecondaryText.take(20), 122f, 245f, textPaint)

            // 底部实时 GPS 车速与里程条
            val pillRect = RectF(122f, 274f, 470f, 318f)
            val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#18283D") }
            canvas.drawRoundRect(pillRect, 14f, 14f, pillPaint)
            textPaint.color = Color.parseColor("#00E5A0")
            textPaint.textSize = 18f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(
                String.format(Locale.US, "GPS %02.0f km/h   ·   本次 %.1f km", status.speedKmh, status.tripDistanceKm),
                142f,
                303f,
                textPaint
            )
        } else {
            // 空闲态：超大 GPS 车速表
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = Color.WHITE
            textPaint.textSize = 112f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(String.format(Locale.US, "%02.0f", status.speedKmh), 124f, 210f, textPaint)

            textPaint.color = Color.parseColor("#8D9BAE")
            textPaint.textSize = 22f
            textPaint.typeface = Typeface.DEFAULT
            canvas.drawText("km/h (GPS)", 280f, 165f, textPaint)

            textPaint.color = Color.parseColor("#00E5A0")
            textPaint.textSize = 22f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(String.format(Locale.US, "本次 %.1f km", status.tripDistanceKm), 280f, 205f, textPaint)

            // 底部提示条
            val hintRect = RectF(122f, 272f, 470f, 318f)
            val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1B2534") }
            canvas.drawRoundRect(hintRect, 14f, 14f, hintPaint)
            textPaint.color = Color.parseColor("#9BA7B4")
            textPaint.textSize = 16f
            textPaint.typeface = Typeface.DEFAULT
            canvas.drawText("开启高德导航后，这里将自动显示转向指引", 140f, 301f, textPaint)
        }

        // 4. 右上卡：链路与息屏状态 (x: 504..788, y: 12..148)
        val topRightRect = RectF(504f, 12f, w - 12f, 148f)
        canvas.drawRoundRect(topRightRect, 24f, 24f, cardFill)
        canvas.drawRoundRect(topRightRect, 24f, 24f, cardBorder)

        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = Color.parseColor("#8D9BAE")
        textPaint.textSize = 15f
        textPaint.typeface = Typeface.DEFAULT
        canvas.drawText("真·息屏直推模式", 524f, 44f, textPaint)

        textPaint.color = Color.WHITE
        textPaint.textSize = 20f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText("手机可锁屏放兜里", 524f, 80f, textPaint)

        textPaint.color = Color.parseColor("#00E5A0")
        textPaint.textSize = 16f
        textPaint.typeface = Typeface.DEFAULT
        canvas.drawText("实时 ${status.fpsActual} FPS · 已发 ${status.framesSent} 帧", 524f, 118f, textPaint)

        // 5. 右下卡：汽水音乐实时封面 + 歌名 (x: 504..788, y: 160..340)
        val mediaRect = RectF(504f, 160f, w - 12f, h - 12f)
        canvas.drawRoundRect(mediaRect, 24f, 24f, cardFill)
        canvas.drawRoundRect(mediaRect, 24f, 24f, cardBorder)

        val artRect = RectF(524f, 184f, 594f, 254f)
        val art: Bitmap? = status.mediaArt
        if (art != null && !art.isRecycled) {
            canvas.save()
            val clipPath = Path().apply { addRoundRect(artRect, 14f, 14f, Path.Direction.CW) }
            canvas.clipPath(clipPath)
            canvas.drawBitmap(art, Rect(0, 0, art.width, art.height), artRect, null)
            canvas.restore()
        } else {
            val artBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(524f, 184f, 594f, 254f, Color.parseColor("#00F0A8"), Color.parseColor("#00996D"), Shader.TileMode.CLAMP)
            }
            canvas.drawRoundRect(artRect, 14f, 14f, artBg)
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = Color.parseColor("#061611")
            textPaint.textSize = 30f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText("♪", artRect.centerX(), artRect.centerY() + 10f, textPaint)
        }

        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = Color.WHITE
        textPaint.textSize = 21f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText(status.mediaTitle.take(10), 608f, 214f, textPaint)

        textPaint.color = Color.parseColor("#8D9BAE")
        textPaint.textSize = 15f
        textPaint.typeface = Typeface.DEFAULT
        canvas.drawText(status.mediaArtist.take(14), 608f, 244f, textPaint)

        // 播放状态胶囊
        val playPill = RectF(524f, 278f, 768f, 320f)
        val playBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (status.isMediaPlaying) Color.parseColor("#113329") else Color.parseColor("#1E2836")
        }
        canvas.drawRoundRect(playPill, 14f, 14f, playBg)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = if (status.isMediaPlaying) Color.parseColor("#00E5A0") else Color.parseColor("#9BA7B4")
        textPaint.textSize = 16f
        textPaint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText(
            if (status.isMediaPlaying) "▶ 正在通过蓝牙耳机播放" else "❚❚ 音乐已暂停",
            playPill.centerX(),
            playPill.centerY() + 6f,
            textPaint
        )
    }

    private fun drawTurnArrow(canvas: Canvas, box: RectF, turnType: String) {
        val cx = box.centerX()
        val cy = box.centerY()
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 9f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path()
        when (turnType) {
            "LEFT" -> {
                path.moveTo(cx + 12f, cy + 28f)
                path.lineTo(cx + 12f, cy - 8f)
                path.lineTo(cx - 22f, cy - 8f)
                canvas.drawPath(path, p)
                canvas.drawLine(cx - 22f, cy - 8f, cx - 8f, cy - 22f, p)
                canvas.drawLine(cx - 22f, cy - 8f, cx - 8f, cy + 6f, p)
            }
            "RIGHT" -> {
                path.moveTo(cx - 12f, cy + 28f)
                path.lineTo(cx - 12f, cy - 8f)
                path.lineTo(cx + 22f, cy - 8f)
                canvas.drawPath(path, p)
                canvas.drawLine(cx + 22f, cy - 8f, cx + 8f, cy - 22f, p)
                canvas.drawLine(cx + 22f, cy - 8f, cx + 8f, cy + 6f, p)
            }
            "UTURN" -> {
                path.moveTo(cx + 16f, cy + 26f)
                path.lineTo(cx + 16f, cy - 6f)
                path.arcTo(RectF(cx - 16f, cy - 26f, cx + 16f, cy + 6f), 0f, -180f, false)
                path.lineTo(cx - 16f, cy + 22f)
                canvas.drawPath(path, p)
                canvas.drawLine(cx - 16f, cy + 22f, cx - 28f, cy + 10f, p)
                canvas.drawLine(cx - 16f, cy + 22f, cx - 4f, cy + 10f, p)
            }
            "SLIGHT_LEFT" -> {
                canvas.drawLine(cx + 10f, cy + 28f, cx - 14f, cy - 22f, p)
                canvas.drawLine(cx - 14f, cy - 22f, cx - 18f, cy - 4f, p)
                canvas.drawLine(cx - 14f, cy - 22f, cx + 4f, cy - 16f, p)
            }
            "SLIGHT_RIGHT" -> {
                canvas.drawLine(cx - 10f, cy + 28f, cx + 14f, cy - 22f, p)
                canvas.drawLine(cx + 14f, cy - 22f, cx + 18f, cy - 4f, p)
                canvas.drawLine(cx + 14f, cy - 22f, cx - 4f, cy - 16f, p)
            }
            else -> {
                // STRAIGHT / ROUNDABOUT / ARRIVE
                canvas.drawLine(cx, cy + 28f, cx, cy - 24f, p)
                canvas.drawLine(cx, cy - 24f, cx - 16f, cy - 8f, p)
                canvas.drawLine(cx, cy - 24f, cx + 16f, cy - 8f, p)
            }
        }
    }

    private fun drainLoop(encoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var frameCounter = 0
        var lastFpsTs = System.currentTimeMillis()
        var totalSent = 0L

        while (running.get()) {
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
                        } else {
                            val frame = buildCleanAnnexB(raw, isKey)
                            onEncodedFrame(frame, isKey)
                            frameCounter++
                            totalSent++

                            val now = System.currentTimeMillis()
                            if (now - lastFpsTs >= 1000L) {
                                val fpsNow = frameCounter
                                frameCounter = 0
                                lastFpsTs = now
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
        if (!isKeyFrame) return rawFrame
        val spsPps = cachedSpsPps ?: return rawFrame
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

    private fun getBatteryPercent(): Int {
        return runCatching {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        }.getOrDefault(100)
    }

    fun stop() {
        running.set(false)
        val rt = renderThread
        renderThread = null
        if (rt != null && rt != Thread.currentThread()) runCatching { rt.join(400) }
        val dt = drainThread
        drainThread = null
        if (dt != null && dt != Thread.currentThread()) runCatching { dt.join(400) }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { inputSurface?.release() }
        inputSurface = null
    }
}
