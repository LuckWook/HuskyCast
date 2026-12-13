package com.huskycast.app.service

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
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
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.ui.RideDashboardActivity
import kotlin.math.abs

/**
 * 方案1：叠加在完整版高德地图上的 CarPlay 风格汽水音乐悬浮条 + 🌙 1%背光防误触护盾。
 */
class FloatingMusicOverlayService : Service() {

    companion object {
        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) {
                CastStateHolder.log("缺少悬浮窗权限，无法启动音乐悬浮条")
                return
            }
            val intent = Intent(context, FloatingMusicOverlayService::class.java)
            runCatching { context.startService(intent) }
                .onFailure { CastStateHolder.log("启动悬浮条失败: ${it.message}") }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, FloatingMusicOverlayService::class.java)) }
        }
    }

    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var shieldView: View? = null

    private var coverView: ImageView? = null
    private var titleView: TextView? = null
    private var artistView: TextView? = null
    private var playPauseBtn: TextView? = null
    private var expandedRow: LinearLayout? = null
    private var collapsedBtn: TextView? = null

    private var isCollapsed = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastShieldTapTime = 0L

    private val syncRunnable = object : Runnable {
        override fun run() {
            refreshMediaUi()
            mainHandler.postDelayed(this, 800L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        createOverlayView()
        mainHandler.post(syncRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(syncRunnable)
        removeShield()
        overlayView?.let { runCatching { windowManager.removeView(it) } }
        overlayView = null
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    private fun createOverlayView() {
        val root = FrameLayout(this)

        // 展开态主卡片
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E611161D"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
        }
        expandedRow = bar

        // 封面
        val cover = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                marginEnd = dp(8)
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF1F2A36"))
                cornerRadius = dp(8).toFloat()
            }
            clipToOutline = true
        }
        coverView = cover
        bar.addView(cover)

        // 歌名 + 歌手
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(dp(135), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
        }
        val title = TextView(this).apply {
            text = "汽水音乐"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val artist = TextView(this).apply {
            text = "点击 ▶ 唤醒播放"
            setTextColor(Color.parseColor("#9BA7B4"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleView = title
        artistView = artist
        textCol.addView(title)
        textCol.addView(artist)
        bar.addView(textCol)

        // 控制按钮
        bar.addView(makeActionButton("⏮", Color.WHITE) { handleSkipPrevious() })
        val playBtn = makeActionButton("▶", Color.parseColor("#00E5A0")) { handlePlayPause() }
        playPauseBtn = playBtn
        bar.addView(playBtn)
        bar.addView(makeActionButton("⏭", Color.WHITE) { handleSkipNext() })
        bar.addView(makeActionButton("🌙", Color.parseColor("#FFD54F")) { showShield() })
        bar.addView(makeActionButton("−", Color.parseColor("#9BA7B4")) { setCollapsed(true) })
        bar.addView(makeActionButton("⌂", Color.parseColor("#4FC3F7")) { returnToDashboard() })

        // 折叠态小圆球
        val collapsed = TextView(this).apply {
            text = "🎵"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(44))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E611161D"))
                setStroke(dp(1), Color.parseColor("#6600E5A0"))
            }
            visibility = View.GONE
            setOnClickListener { setCollapsed(false) }
        }
        collapsedBtn = collapsed

        root.addView(bar)
        root.addView(collapsed)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(14)
            y = dp(14)
        }
        overlayParams = params
        overlayView = root

        attachDragListener(root, params)
        attachDragListener(collapsed, params)

        runCatching { windowManager.addView(root, params) }
            .onFailure { CastStateHolder.log("添加悬浮窗失败: ${it.message}") }
    }

    private fun makeActionButton(label: String, color: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                marginStart = dp(2)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun setCollapsed(collapsed: Boolean) {
        isCollapsed = collapsed
        expandedRow?.visibility = if (collapsed) View.GONE else View.VISIBLE
        collapsedBtn?.visibility = if (collapsed) View.VISIBLE else View.GONE
    }

    private fun attachDragListener(target: View, params: WindowManager.LayoutParams) {
        var initialX = 0
        var initialY = 0
        var downX = 0f
        var downY = 0f
        var moved = false

        target.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    downX = event.rawX
                    downY = event.rawY
                    moved = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        moved = true
                        params.x = initialX - dx
                        params.y = initialY + dy
                        overlayView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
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

    private fun getActiveController(): MediaController? {
        return runCatching {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val listener = ComponentName(this, HuskyMediaListenerService::class.java)
            val list = msm.getActiveSessions(listener)
            list.firstOrNull { it.packageName == SodaMusicWakeupHelper.SODA_PACKAGE }
                ?: list.firstOrNull()
        }.getOrNull()
    }

    private fun refreshMediaUi() {
        val controller = getActiveController()
        if (controller == null) {
            playPauseBtn?.text = "▶"
            return
        }
        val meta = controller.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
        val art: Bitmap? = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)

        if (!title.isNullOrBlank()) titleView?.text = title
        if (!artist.isNullOrBlank()) artistView?.text = artist
        if (art != null) coverView?.setImageBitmap(art)

        val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
        playPauseBtn?.text = if (playing) "⏸" else "▶"
    }

    private fun handlePlayPause() {
        val controller = getActiveController()
        if (controller != null) {
            val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
            if (playing) {
                controller.transportControls.pause()
            } else {
                controller.transportControls.play()
            }
            mainHandler.postDelayed({ refreshMediaUi() }, 300L)
        } else {
            titleView?.text = "正在唤醒汽水音乐..."
            artistView?.text = "请稍候"
            SodaMusicWakeupHelper.wakeAndPlaySodaMusic(this, returnToAmap = true)
        }
    }

    private fun handleSkipNext() {
        val controller = getActiveController()
        if (controller != null) {
            controller.transportControls.skipToNext()
        } else {
            SodaMusicWakeupHelper.wakeAndPlaySodaMusic(this, returnToAmap = true)
        }
    }

    private fun handleSkipPrevious() {
        val controller = getActiveController()
        if (controller != null) {
            controller.transportControls.skipToPrevious()
        } else {
            SodaMusicWakeupHelper.wakeAndPlaySodaMusic(this, returnToAmap = true)
        }
    }

    private fun showShield() {
        if (shieldView != null) return
        val shield = FrameLayout(this).apply {
            // 透明背景：仪表端投屏画面依然清晰高亮，同时手机端背光压到 1% 并拦截口袋误触
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                val now = SystemClock.elapsedRealtime()
                if (now - lastShieldTapTime < 450L) {
                    removeShield()
                }
                lastShieldTapTime = now
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            screenBrightness = 0.01f
        }
        shieldView = shield
        runCatching {
            windowManager.addView(shield, params)
            CastStateHolder.log("已开启 1% 背光防误触模式（双击屏幕退出）")
        }.onFailure {
            shieldView = null
            CastStateHolder.log("开启防误触护盾失败: ${it.message}")
        }
    }

    private fun removeShield() {
        shieldView?.let { runCatching { windowManager.removeView(it) } }
        shieldView = null
    }

    private fun returnToDashboard() {
        removeShield()
        val intent = Intent(this, RideDashboardActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        runCatching { startActivity(intent) }
        stopSelf()
    }
}
