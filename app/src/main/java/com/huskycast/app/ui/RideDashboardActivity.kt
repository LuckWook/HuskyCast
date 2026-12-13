package com.huskycast.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.huskycast.app.MainActivity
import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.core.ConnectionState
import com.huskycast.app.service.FloatingMusicOverlayService
import com.huskycast.app.service.HuskyMediaListenerService
import com.huskycast.app.service.SodaMusicWakeupHelper
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class ActiveMediaUi(
    val title: String = "未在播放音乐",
    val artist: String = "点击播放键唤醒汽水音乐",
    val isPlaying: Boolean = false,
    val artwork: Bitmap? = null,
    val controller: MediaController? = null,
    val needsPermission: Boolean = false
)

class RideDashboardActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            RideDashboardScreen(
                onSetLowBrightness = { low ->
                    runCatching {
                        val lp = window.attributes
                        lp.screenBrightness =
                            if (low) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                        window.attributes = lp
                    }
                },
                onOpenMainSettings = {
                    startActivity(Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    })
                }
            )
        }

        window.decorView.post {
            runCatching { hideSystemBars() }
        }
    }

    override fun onResume() {
        super.onResume()
        // 回到 HuskyCast 骑行桌面时自动隐藏悬浮音乐条，避免与右侧卡片重复
        FloatingMusicOverlayService.stop(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            runCatching { hideSystemBars() }
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

@Composable
private fun RideDashboardScreen(
    onSetLowBrightness: (Boolean) -> Unit,
    onOpenMainSettings: () -> Unit
) {
    val context = LocalContext.current
    val status by CastStateHolder.status.collectAsState()

    var showAppGrid by remember { mutableStateOf(false) }
    var antiTouchNightMode by remember { mutableStateOf(false) }
    var clockText by remember { mutableStateOf(currentClock()) }
    var batteryPct by remember { mutableStateOf(readBatteryPercent(context)) }
    var mediaUi by remember { mutableStateOf(ActiveMediaUi()) }

    LaunchedEffect(Unit) {
        while (true) {
            clockText = currentClock()
            batteryPct = readBatteryPercent(context)
            mediaUi = readActiveMedia(context)
            delay(1000L)
        }
    }

    LaunchedEffect(antiTouchNightMode) {
        onSetLowBrightness(antiTouchNightMode)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0A0F16), Color(0xFF0F1722))
                )
            )
            .padding(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // ===== 1. 左侧 CarPlay 风格玻璃 Dock =====
            Column(
                modifier = Modifier
                    .width(72.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xFF111924))
                    .border(1.dp, Color(0xFF233042), RoundedCornerShape(22.dp))
                    .padding(vertical = 12.dp, horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = clockText,
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    if (status.state == ConnectionState.STREAMING) Color(0xFF2FE6A6)
                                    else Color(0xFF4DA3FF)
                                )
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "$batteryPct%",
                            color = Color(0xFF9FB0C4),
                            fontSize = 11.sp
                        )
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 蓝色图标：一键启动高德 App 完整版 + 悬浮汽水音乐条
                    DockAppIcon(
                        icon = Icons.Rounded.Navigation,
                        bgColor = Color(0xFF1A7BFF),
                        onClick = { launchFullAmapWithMusicOverlay(context) }
                    )
                    DockAppIcon(
                        icon = Icons.Rounded.MusicNote,
                        bgColor = Color(0xFF00C985),
                        onClick = { launchExternalApp(context, "com.luna.music", "汽水音乐") }
                    )
                    DockAppIcon(
                        icon = Icons.Rounded.Map,
                        bgColor = Color(0xFF25B35D),
                        onClick = { launchExternalApp(context, "com.baidu.BaiduMap", "百度地图") }
                    )
                }

                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (showAppGrid) Color(0xFF25374D) else Color(0xFF1A2432))
                        .clickable { showAppGrid = !showAppGrid },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (showAppGrid) Icons.Rounded.Home else Icons.Rounded.Apps,
                        contentDescription = "应用列表",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            // ===== 2. 主内容区 =====
            if (showAppGrid) {
                CarPlayAppGrid(
                    onBackToSplit = { showAppGrid = false },
                    onOpenSettings = onOpenMainSettings,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            } else {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 左侧 56%：内嵌高德 3D 地图 + 实时导航
                    EmbeddedAmapPanel(
                        speedKmh = status.speedKmh,
                        tripDistanceKm = status.tripDistanceKm,
                        fpsActual = status.fpsActual,
                        modifier = Modifier
                            .weight(0.56f)
                            .fillMaxHeight()
                            .border(1.dp, Color(0xFF233042), RoundedCornerShape(22.dp))
                    )

                    // 右侧 44%：投屏状态 + 汽水音乐
                    Column(
                        modifier = Modifier
                            .weight(0.44f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(0.42f)
                                .clip(RoundedCornerShape(22.dp))
                                .background(Color(0xFF111924))
                                .border(1.dp, Color(0xFF233042), RoundedCornerShape(22.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (status.state == ConnectionState.STREAMING) "仪表投屏中" else "骑行桌面就绪",
                                    color = Color(0xFF8EA1B8),
                                    fontSize = 12.sp
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = status.message.ifBlank { "SYM HUSKY 150" },
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "已推流 ${status.framesSent} 帧",
                                    color = Color(0xFF2FE6A6),
                                    fontSize = 12.sp
                                )
                            }

                            Spacer(Modifier.width(6.dp))

                            // 一键启动高德完整版（带红绿灯读秒 + 悬浮音乐条）
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF1A7BFF))
                                    .clickable { launchFullAmapWithMusicOverlay(context) }
                                    .padding(horizontal = 10.dp, vertical = 11.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "高德",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(Modifier.width(6.dp))

                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (antiTouchNightMode) Color(0xFF143C2F) else Color(0xFF1D2836))
                                    .clickable {
                                        antiTouchNightMode = !antiTouchNightMode
                                        if (antiTouchNightMode) {
                                            Toast.makeText(
                                                context,
                                                "已开启防误触省电模式（双击屏幕退出）",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NightsStay,
                                    contentDescription = "省电防误触",
                                    tint = Color(0xFF2FE6A6),
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            Spacer(Modifier.width(6.dp))

                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF1D2836))
                                    .clickable { onOpenMainSettings() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = "控制台",
                                    tint = Color(0xFFC9D6E5),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // 右下：汽水音乐实时封面 + 三级冷启动唤醒控制卡片
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(0.58f)
                                .clip(RoundedCornerShape(22.dp))
                                .background(Color(0xFF111924))
                                .border(1.dp, Color(0xFF233042), RoundedCornerShape(22.dp))
                                .clickable(enabled = mediaUi.needsPermission) {
                                    openNotificationListenerSettings(context)
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xFF1C2736)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val bmp = mediaUi.artwork
                                    if (bmp != null) {
                                        Image(
                                            bitmap = bmp.asImageBitmap(),
                                            contentDescription = "专辑封面",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.MusicNote,
                                            contentDescription = null,
                                            tint = if (mediaUi.needsPermission) Color(0xFFFFD166) else Color(0xFF2FE6A6),
                                            modifier = Modifier.size(28.dp)
                                        )
                                    }
                                }

                                Spacer(Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = mediaUi.title,
                                        color = if (mediaUi.needsPermission) Color(0xFFFFD166) else Color.White,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = mediaUi.artist,
                                        color = Color(0xFF93A6BC),
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            if (mediaUi.needsPermission) {
                                                openNotificationListenerSettings(context)
                                            } else {
                                                val ctrl = mediaUi.controller?.transportControls
                                                if (ctrl != null) {
                                                    ctrl.skipToPrevious()
                                                } else {
                                                    Toast.makeText(
                                                        context,
                                                        "正在唤醒汽水音乐...",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                    SodaMusicWakeupHelper.wakeAndPlaySodaMusic(
                                                        context = context,
                                                        returnToAmap = false
                                                    )
                                                }
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SkipPrevious,
                                        contentDescription = "上一首",
                                        tint = Color.White,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(Color.White)
                                        .clickable {
                                            if (mediaUi.needsPermission) {
                                                openNotificationListenerSettings(context)
                                            } else {
                                                val ctrl = mediaUi.controller?.transportControls
                                                if (ctrl != null) {
                                                    if (mediaUi.isPlaying) ctrl.pause() else ctrl.play()
                                                } else {
                                                    Toast.makeText(
                                                        context,
                                                        "正在唤醒汽水音乐...",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                    SodaMusicWakeupHelper.wakeAndPlaySodaMusic(
                                                        context = context,
                                                        returnToAmap = false
                                                    )
                                                }
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (mediaUi.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = "播放/暂停",
                                        tint = Color(0xFF0E141C),
                                        modifier = Modifier.size(30.dp)
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            if (mediaUi.needsPermission) {
                                                openNotificationListenerSettings(context)
                                            } else {
                                                val ctrl = mediaUi.controller?.transportControls
                                                if (ctrl != null) {
                                                    ctrl.skipToNext()
                                                } else {
                                                    Toast.makeText(
                                                        context,
                                                        "正在唤醒汽水音乐...",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                    SodaMusicWakeupHelper.wakeAndPlaySodaMusic(
                                                        context = context,
                                                        returnToAmap = false
                                                    )
                                                }
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SkipNext,
                                        contentDescription = "下一首",
                                        tint = Color.White,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (antiTouchNightMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Transparent)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onDoubleTap = { antiTouchNightMode = false }
                        )
                    }
            )
        }
    }
}

private fun launchFullAmapWithMusicOverlay(context: Context) {
    if (!Settings.canDrawOverlays(context)) {
        Toast.makeText(
            context,
            "请先开启 HuskyCast「悬浮窗」权限，再点一次即可进入高德完整导航",
            Toast.LENGTH_LONG
        ).show()
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
        }
        return
    }

    FloatingMusicOverlayService.start(context)
    launchExternalApp(context, "com.autonavi.minimap", "高德地图")
}

@Composable
private fun DockAppIcon(
    icon: ImageVector,
    bgColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(46.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bgColor)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(24.dp)
        )
    }
}

@Composable
private fun CarPlayAppGrid(
    onBackToSplit: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val items = listOf(
        Triple("高德完整版", Icons.Rounded.Navigation, Color(0xFF1A7BFF)) to {
            launchFullAmapWithMusicOverlay(context)
        },
        Triple("汽水音乐", Icons.Rounded.MusicNote, Color(0xFF00C985)) to {
            launchExternalApp(context, "com.luna.music", "汽水音乐")
        },
        Triple("内嵌分屏", Icons.Rounded.Explore, Color(0xFF2196F3)) to { onBackToSplit() },
        Triple("百度地图", Icons.Rounded.Map, Color(0xFF25B35D)) to {
            launchExternalApp(context, "com.baidu.BaiduMap", "百度地图")
        },
        Triple("网易云音乐", Icons.Rounded.Headphones, Color(0xFFE53935)) to {
            launchExternalApp(context, "com.netease.cloudmusic", "网易云音乐")
        },
        Triple("QQ音乐", Icons.Rounded.LibraryMusic, Color(0xFF1DB954)) to {
            launchExternalApp(context, "com.tencent.qqmusic", "QQ音乐")
        },
        Triple("投屏控制台", Icons.Rounded.Settings, Color(0xFF546E7A)) to { onOpenSettings() },
        Triple("返回分屏", Icons.Rounded.Home, Color(0xFF3949AB)) to { onBackToSplit() }
    )

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xFF111924))
            .border(1.dp, Color(0xFF233042), RoundedCornerShape(22.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.SpaceEvenly
    ) {
        items.chunked(4).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                rowItems.forEach { (meta, action) ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.clickable(onClick = action)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(62.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(meta.third),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = meta.second,
                                contentDescription = meta.first,
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = meta.first,
                            color = Color(0xFFDDE7F3),
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }
}

private fun currentClock(): String {
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
}

private fun readBatteryPercent(context: Context): Int {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    return if (level >= 0 && scale > 0) (level * 100) / scale else 100
}

private fun isNotificationListenerEnabled(context: Context): Boolean {
    val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
    return !flat.isNullOrEmpty() && flat.contains(context.packageName)
}

private fun openNotificationListenerSettings(context: Context) {
    runCatching {
        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }.onFailure {
        Toast.makeText(context, "请在系统设置中开启 HuskyCast 通知使用权", Toast.LENGTH_LONG).show()
    }
}

private fun readActiveMedia(context: Context): ActiveMediaUi {
    if (!isNotificationListenerEnabled(context)) {
        return ActiveMediaUi(
            title = "点此开启通知使用权",
            artist = "重装后需重新授权以同步汽水音乐",
            needsPermission = true
        )
    }
    return runCatching {
        val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val component = ComponentName(context, HuskyMediaListenerService::class.java)
        val sessions = manager.getActiveSessions(component)
        if (sessions.isEmpty()) return ActiveMediaUi()

        val preferred = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: sessions.firstOrNull { it.packageName == "com.luna.music" }
            ?: sessions.first()

        val meta = preferred.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: "正在播放"
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: preferred.packageName
        val art = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val playing = preferred.playbackState?.state == PlaybackState.STATE_PLAYING

        ActiveMediaUi(
            title = title,
            artist = artist,
            isPlaying = playing,
            artwork = art,
            controller = preferred
        )
    }.getOrDefault(ActiveMediaUi())
}

private fun launchExternalApp(context: Context, packageName: String, label: String) {
    val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
    if (launchIntent != null) {
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
    } else {
        Toast.makeText(context, "未安装 $label", Toast.LENGTH_SHORT).show()
    }
}
