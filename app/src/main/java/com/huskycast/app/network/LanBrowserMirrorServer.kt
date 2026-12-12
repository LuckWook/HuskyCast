package com.huskycast.app.network

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.huskycast.app.core.CastStateHolder
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 局域网浏览器实时投屏服务（内置 HTTP + MJPEG 推流），
 * 按哈士奇 150 实测比例 800x352 渲染，方便电脑/平板浏览器直接测试。
 */
class LanBrowserMirrorServer(
    private val mediaProjection: MediaProjection,
    private val width: Int = 800,
    private val height: Int = 352,
    private val port: Int = 8080
) {
    private val running = AtomicBoolean(false)
    private val latestJpeg = AtomicReference<ByteArray?>(null)
    private val frameSeq = AtomicLong(0L)

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var captureThread: HandlerThread? = null
    private var projectionCallback: MediaProjection.Callback? = null

    fun start(densityDpi: Int): String {
        if (!running.compareAndSet(false, true)) {
            return "http://${getLocalIpv4Address()}:$port"
        }

        // Android 14+ 必须在 createVirtualDisplay 前注册回调
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                CastStateHolder.log("局域网投屏：系统已停止屏幕共享")
                stop()
            }
        }
        mediaProjection.registerCallback(callback, Handler(Looper.getMainLooper()))
        projectionCallback = callback

        val ht = HandlerThread("HuskyCast-LanCapture").apply { start() }
        captureThread = ht
        val captureHandler = Handler(ht.looper)

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        var lastCaptureMs = 0L
        var fpsCounter = 0
        var lastFpsTs = System.currentTimeMillis()

        reader.setOnImageAvailableListener({ r ->
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                // 限制约 15fps，兼顾流畅度与手机发热
                if (now - lastCaptureMs < 65L) return@setOnImageAvailableListener
                lastCaptureMs = now

                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * width
                val paddedWidth = width + rowPadding / pixelStride

                val rawBitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                rawBitmap.copyPixelsFromBuffer(buffer)
                val finalBitmap = if (paddedWidth != width) {
                    Bitmap.createBitmap(rawBitmap, 0, 0, width, height).also { rawBitmap.recycle() }
                } else {
                    rawBitmap
                }

                val baos = ByteArrayOutputStream(32 * 1024)
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                finalBitmap.recycle()

                latestJpeg.set(baos.toByteArray())
                val total = frameSeq.incrementAndGet()
                fpsCounter++

                if (now - lastFpsTs >= 1000L) {
                    val fpsNow = fpsCounter
                    fpsCounter = 0
                    lastFpsTs = now
                    CastStateHolder.update {
                        it.copy(fpsActual = fpsNow, framesSent = total)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { image.close() }
            }
        }, captureHandler)

        virtualDisplay = mediaProjection.createVirtualDisplay(
            "HuskyCastLanPreview",
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            captureHandler
        )

        val ss = ServerSocket(port).apply { reuseAddress = true }
        serverSocket = ss

        acceptThread = Thread({
            while (running.get()) {
                val client = try {
                    ss.accept()
                } catch (_: Throwable) {
                    break
                }
                Thread({ handleClient(client) }, "HuskyCast-HttpClient").start()
            }
        }, "HuskyCast-HttpServer").apply { start() }

        val ip = getLocalIpv4Address()
        val url = "http://$ip:$port"
        CastStateHolder.log("局域网浏览器投屏已启动: $url")
        return url
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 10_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val requestLine = reader.readLine() ?: return
            // 读完请求头
            while (true) {
                val line = reader.readLine()
                if (line.isNullOrEmpty()) break
            }

            val path = requestLine.split(" ").getOrNull(1) ?: "/"
            val out = socket.getOutputStream()

            if (path.startsWith("/stream")) {
                val header = (
                    "HTTP/1.1 200 OK\r\n" +
                        "Cache-Control: no-cache, private\r\n" +
                        "Pragma: no-cache\r\n" +
                        "Connection: close\r\n" +
                        "Content-Type: multipart/x-mixed-replace; boundary=huskyframe\r\n\r\n"
                    ).toByteArray(Charsets.UTF_8)
                out.write(header)
                out.flush()

                var lastSentSeq = -1L
                while (running.get() && !socket.isClosed) {
                    val seq = frameSeq.get()
                    val jpeg = latestJpeg.get()
                    if (jpeg != null && seq != lastSentSeq) {
                        lastSentSeq = seq
                        val partHeader = (
                            "--huskyframe\r\n" +
                                "Content-Type: image/jpeg\r\n" +
                                "Content-Length: ${jpeg.size}\r\n\r\n"
                            ).toByteArray(Charsets.UTF_8)
                        out.write(partHeader)
                        out.write(jpeg)
                        out.write("\r\n".toByteArray(Charsets.UTF_8))
                        out.flush()
                    } else {
                        Thread.sleep(25)
                    }
                }
            } else {
                val html = buildViewerHtml().toByteArray(Charsets.UTF_8)
                val header = (
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${html.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.UTF_8)
                out.write(header)
                out.write(html)
                out.flush()
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun buildViewerHtml(): String = """
        <!doctype html>
        <html lang="zh-CN">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1" />
          <title>HuskyCast · 哈士奇 150 局域网投屏预览</title>
          <style>
            * { box-sizing: border-box; margin: 0; padding: 0; }
            body {
              background: #070a0f;
              color: #e6eef8;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
              min-height: 100vh;
              display: flex;
              flex-direction: column;
              align-items: center;
              justify-content: center;
              padding: 16px;
              gap: 14px;
            }
            .bar {
              width: 100%;
              max-width: 960px;
              display: flex;
              align-items: center;
              justify-content: space-between;
            }
            .title { font-size: 16px; font-weight: 700; color: #00e5a0; }
            .sub { font-size: 12px; color: #8b9bb0; margin-left: 8px; }
            button {
              background: #172130;
              color: #00e5a0;
              border: 1px solid #26354a;
              border-radius: 10px;
              padding: 7px 14px;
              font-size: 13px;
              font-weight: 600;
              cursor: pointer;
            }
            button:hover { background: #1e2c40; }
            .bezel {
              width: 100%;
              max-width: 960px;
              aspect-ratio: 800 / 352;
              background: #000;
              border-radius: 20px;
              border: 2px solid #223044;
              overflow: hidden;
              box-shadow: 0 20px 50px rgba(0, 0, 0, 0.65);
              display: flex;
              align-items: center;
              justify-content: center;
            }
            img {
              width: 100%;
              height: 100%;
              object-fit: contain;
              display: block;
            }
          </style>
        </head>
        <body>
          <div class="bar">
            <div>
              <span class="title">HuskyCast 局域网预览</span>
              <span class="sub">SYM Husky 150 · 800×352</span>
            </div>
            <button onclick="toggleFs()">全屏显示</button>
          </div>
          <div class="bezel" id="screen">
            <img src="/stream" alt="HuskyCast Live Stream" />
          </div>
          <script>
            function toggleFs() {
              const el = document.getElementById('screen');
              if (!document.fullscreenElement) el.requestFullscreen?.();
              else document.exitFullscreen?.();
            }
          </script>
        </body>
        </html>
    """.trimIndent()

    private fun getLocalIpv4Address(): String {
        val candidates = mutableListOf<Pair<String, String>>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        candidates.add(nif.name to (addr.hostAddress ?: continue))
                    }
                }
            }
        }
        return candidates.firstOrNull { it.first.startsWith("wlan") }?.second
            ?: candidates.firstOrNull { it.second.startsWith("192.168.") || it.second.startsWith("10.") }?.second
            ?: candidates.firstOrNull()?.second
            ?: "127.0.0.1"
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        projectionCallback?.let { cb ->
            runCatching { mediaProjection.unregisterCallback(cb) }
        }
        projectionCallback = null
    }
}
