package com.huskycast.app.service

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.huskycast.app.ui.RideDashboardActivity
import kotlin.math.abs

/**
 * 叠在高德地图 App 上方的 CarPlay 风格悬浮汽水音乐控制条：
 * - 实时同步汽水音乐专辑封面、歌名、歌手
 * - 优先走 MediaController 控制，后台休眠时自动发送硬件媒体键静默唤醒播放
 * - 内置「🌙 伪息屏防误触」：手机背光降至 1% + 全屏透明防误触层，车机保持满亮度不黑屏（双击唤醒）
 * - 支持自由拖动位置、一键折叠为小圆球、一键返回 HuskyCast
 */
class FloatingMusicOverlayService : Service() {

    companion object {
        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            runCatching {
                context.startService(Intent(context, FloatingMusicOverlayService::class.java))
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, FloatingMusicOverlayService::class.java))
            }
        }
    }

    private lateinit var windowManager: WindowManager
    private var rootView: View? = null
    private var antiTouchShieldView: View? = null
    private lateinit var layoutParams: WindowManager.LayoutParams

    private var expandedCard: LinearLayout? = null
    private var collapsedBubble: TextView? = null
    private var coverView: ImageView? = null
    private var titleView: TextView? = null
    private var artistView: TextView? = null
    private var playPauseBtn: TextView? = null

    private var activeController: MediaController? = null
    private var isPlaying = false
    private var isCollapsed = false

    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshMediaInfo()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createOverlayView()
        handler.post(refreshRunnable)
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshRunnable)
        disableAntiTouchShield()
        rootView?.let { runCatching { windowManager.removeView(it) } }
        rootView = null
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    private fun roundedBg(fillColor: Int, strokeColor: Int, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun createOverlayView() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // ===== 1. 折叠状态：迷你音乐圆球 =====
        val bubble = TextView(this).apply {
            text = "♫"
            setTextColor(Color.parseColor("#2FE6A6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            background = roundedBg(Color.parseColor("#EB111924"), Color.parseColor("#2FE6A6"), 24)
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            visibility = View.GONE
            setOnClickListener { toggleCollapse(false) }
        }
        collapsedBubble = bubble

        // ===== 2. 展开状态：CarPlay 风格半透明汽水音乐悬浮条 =====
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.parseColor("#E6111924"), Color.parseColor("#2E4057"), 18)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(250), LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        // 上半行：封面 + 歌名/歌手 + 桌面 & 折叠按钮
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val cover = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = roundedBg(Color.parseColor("#1D2A3B"), Color.TRANSPARENT, 10)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(10).toFloat())
                }
            }
            clipToOutline = true
        }
        coverView = cover

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(4)
            }
        }

        val titleTv = TextView(this).apply {
            text = "汽水音乐"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleView = titleTv

        val artistTv = TextView(this).apply {
            text = "点播放后台唤醒"
            setTextColor(Color.parseColor("#9AB0C8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        artistView = artistTv

        textCol.addView(titleTv)
        textCol.addView(artistTv)

        val homeBtn = makeMiniBtn("桌面", Color.parseColor("#4DA3FF")) {
            startActivity(Intent(this, RideDashboardActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            })
            stopSelf()
        }

        val minBtn = makeMiniBtn("—", Color.parseColor("#9AB0C8")) {
            toggleCollapse(true)
        }

        topRow.addView(cover)
        topRow.addView(textCol)
        topRow.addView(homeBtn)
        topRow.addView(minBtn)

        // 下半行：上一曲 / 播放暂停 / 下一曲 / 🌙 伪息屏防误触 / 关闭
        val ctrlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }

        val prevBtn = makeControlBtn("⏮", Color.WHITE, Color.parseColor("#1A2533")) {
            val ctrl = activeController?.transportControls
            if (ctrl != null) ctrl.skipToPrevious()
            else sendBackgroundMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }

        val playBtn = makeControlBtn("▶", Color.parseColor("#0E141C"), Color.WHITE) {
            val ctrl = activeController?.transportControls
            if (ctrl != null) {
                if (isPlaying) ctrl.pause() else ctrl.play()
            } else {
                sendBackgroundMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                Toast.makeText(this, "已后台唤醒播放汽水音乐", Toast.LENGTH_SHORT).show()
            }
        }
        playPauseBtn = playBtn

        val nextBtn = makeControlBtn("⏭", Color.WHITE, Color.parseColor("#1A2533")) {
            val ctrl = activeController?.transportControls
            if (ctrl != null) ctrl.skipToNext()
            else sendBackgroundMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }

        val moonBtn = makeControlBtn("🌙", Color.parseColor("#2FE6A6"), Color.parseColor("#14332A")) {
            enableAntiTouchShield()
        }

        val closeBtn = makeControlBtn("✕", Color.parseColor("#FF7A85"), Color.parseColor("#2A1B22")) {
            stopSelf()
        }

        ctrlRow.addView(prevBtn)
        ctrlRow.addView(playBtn)
        ctrlRow.addView(nextBtn)
        ctrlRow.addView(moonBtn)
        ctrlRow.addView(closeBtn)

        card.addView(topRow)
        card.addView(ctrlRow)
        expandedCard = card

        container.addView(bubble)
        container.addView(card)

        attachDragListener(card)
        attachDragListener(bubble)

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(12)
            y = dp(14)
        }

        rootView = container
        runCatching { windowManager.addView(container, layoutParams) }
    }

    /**
     * 开启全屏透明防误触层 + 手机背光降至 1%：
     * - 手机屏幕极低亮度省电、放口袋完全防误触
     * - 因为未触发系统锁屏，仪表端继续满亮度正常显示高德导航与汽水音乐
     * - 双击屏幕任意位置即可解除
     */
    private fun enableAntiTouchShield() {
        if (antiTouchShieldView != null) return

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                disableAntiTouchShield()
                Toast.makeText(
                    this@FloatingMusicOverlayService,
                    "已退出省电防误触模式",
                    Toast.LENGTH_SHORT
                ).show()
                return true
            }
        })

        val shield = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnTouchListener { _, event ->
                detector.onTouchEvent(event)
                true
            }
        }

        val shieldParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            screenBrightness = 0.01f
        }

        antiTouchShieldView = shield
        runCatching {
            windowManager.addView(shield, shieldParams)
            Toast.makeText(
                this,
                "已开启省电防误触（车机不黑屏，双击屏幕唤醒）",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun disableAntiTouchShield() {
        antiTouchShieldView?.let {
            runCatching { windowManager.removeView(it) }
        }
        antiTouchShieldView = null
    }

    private fun makeMiniBtn(label: String, textColor: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBg(Color.parseColor("#1C2736"), Color.TRANSPARENT, 8)
            setPadding(dp(6), dp(4), dp(6), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
            setOnClickListener { onClick() }
        }
    }

    private fun makeControlBtn(
        symbol: String,
        textColor: Int,
        bgColor: Int,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = symbol
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBg(bgColor, Color.TRANSPARENT, 12)
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun toggleCollapse(collapse: Boolean) {
        isCollapsed = collapse
        expandedCard?.visibility = if (collapse) View.GONE else View.VISIBLE
        collapsedBubble?.visibility = if (collapse) View.VISIBLE else View.GONE
    }

    private fun attachDragListener(target: View) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        target.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (touchX - event.rawX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        moved = true
                        layoutParams.x = (initialX + dx).coerceAtLeast(0)
                        layoutParams.y = (initialY + dy).coerceAtLeast(0)
                        rootView?.let { runCatching { windowManager.updateViewLayout(it, layoutParams) } }
                    }
                    moved
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) v.performClick()
                    moved
                }
                else -> false
            }
        }
    }

    private fun refreshMediaInfo() {
        runCatching {
            val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val component = ComponentName(this, HuskyMediaListenerService::class.java)
            val sessions = manager.getActiveSessions(component)
            if (sessions.isEmpty()) {
                activeController = null
                isPlaying = false
                titleView?.text = "汽水音乐"
                artistView?.text = "点播放后台唤醒"
                playPauseBtn?.text = "▶"
                return
            }

            val preferred = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
                ?: sessions.firstOrNull { it.packageName == "com.luna.music" }
                ?: sessions.first()

            activeController = preferred
            val meta = preferred.metadata
            val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: "正在播放"
            val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: preferred.packageName
            val art = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            isPlaying = preferred.playbackState?.state == PlaybackState.STATE_PLAYING

            titleView?.text = title
            artistView?.text = artist
            playPauseBtn?.text = if (isPlaying) "⏸" else "▶"
            if (art != null) {
                coverView?.setImageBitmap(art)
            }
        }
    }

    private fun sendBackgroundMediaKey(keyCode: Int) {
        runCatching {
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
            val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)

            sendBroadcast(Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                setPackage("com.luna.music")
                putExtra(Intent.EXTRA_KEY_EVENT, down)
            })
            sendBroadcast(Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                setPackage("com.luna.music")
                putExtra(Intent.EXTRA_KEY_EVENT, up)
            })

            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.dispatchMediaKeyEvent(down)
            audioManager.dispatchMediaKeyEvent(up)
        }
    }
}
