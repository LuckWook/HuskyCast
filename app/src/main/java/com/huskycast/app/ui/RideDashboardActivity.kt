package com.huskycast.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RoundaboutRight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Straight
import androidx.compose.material.icons.filled.TurnLeft
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material.icons.filled.TurnSlightLeft
import androidx.compose.material.icons.filled.TurnSlightRight
import androidx.compose.material.icons.filled.UTurnLeft
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.core.CastStatus
import com.huskycast.app.core.ConnectionState
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RideDashboardActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterImmersiveMode()

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF00E5A0),
                    background = Color(0xFF090C11),
                    surface = Color(0xFF151C26)
                )
            ) {
                CarWithinStyleScreen()
            }
        }
    }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun setPocketDimMode(enabled: Boolean) {
        val lp = window.attributes
        lp.screenBrightness = if (enabled) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return enabled.contains(packageName)
    }

    private fun openNotificationListenerSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }

    private fun getBatteryPercent(): Int {
        return runCatching {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        }.getOrDefault(100)
    }

    private fun sendMediaKey(keyCode: Int) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun launchExternalApp(packageName: String) {
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } else {
            CastStateHolder.log("未安装应用: $packageName")
        }
    }

    private fun launchAmapNearbyGas() {
        val uri = Uri.parse("androidamap://arroundpoi?sourceApplication=HuskyCast&keywords=加油站&dev=0")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.autonavi.minimap")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }.onFailure {
            launchExternalApp("com.autonavi.minimap")
        }
    }

    private fun launchDialer() {
        runCatching {
            startActivity(
                Intent(Intent.ACTION_DIAL).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }

    private fun turnIconFor(turnType: String): ImageVector = when (turnType) {
        "LEFT" -> Icons.Default.TurnLeft
        "RIGHT" -> Icons.Default.TurnRight
        "SLIGHT_LEFT" -> Icons.Default.TurnSlightLeft
        "SLIGHT_RIGHT" -> Icons.Default.TurnSlightRight
        "UTURN" -> Icons.Default.UTurnLeft
        "ROUNDABOUT" -> Icons.Default.RoundaboutRight
        "ARRIVE" -> Icons.Default.Flag
        else -> Icons.Default.Straight
    }

    @Composable
    private fun CarWithinStyleScreen() {
        val status by CastStateHolder.status.collectAsState()
        var pocketMode by remember { mutableStateOf(false) }
        var showAppGrid by remember { mutableStateOf(false) }
        var clockText by remember { mutableStateOf("00:00") }
        var batteryPct by remember { mutableIntStateOf(getBatteryPercent()) }
        var hasSyncPerm by remember { mutableStateOf(isNotificationListenerEnabled()) }

        LaunchedEffect(Unit) {
            val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
            while (true) {
                clockText = fmt.format(Date())
                batteryPct = getBatteryPercent()
                hasSyncPerm = isNotificationListenerEnabled()
                delay(3000)
            }
        }

        val bgBrush = Brush.linearGradient(
            colors = listOf(Color(0xFF070A0F), Color(0xFF0E1520), Color(0xFF090D14))
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(bgBrush)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 1. 左侧 CarPlay 胶囊 Dock 栏
                Surface(
                    color = Color(0xCC131923),
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, Color(0xFF253142)),
                    modifier = Modifier
                        .width(68.dp)
                        .fillMaxHeight()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = clockText,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (status.state == ConnectionState.STREAMING) {
                                                Color(0xFF00E5A0)
                                            } else Color(0xFFFFB74D)
                                        )
                                )
                                Text(
                                    text = "$batteryPct%",
                                    color = Color(0xFF9BA7B4),
                                    fontSize = 10.sp
                                )
                            }
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CarPlayDockIcon(
                                icon = Icons.Default.Navigation,
                                startColor = Color(0xFF2B95FF),
                                endColor = Color(0xFF1158D6),
                                onClick = { launchExternalApp("com.autonavi.minimap") }
                            )
                            CarPlayDockIcon(
                                icon = Icons.Default.MusicNote,
                                startColor = Color(0xFF00F0A8),
                                endColor = Color(0xFF00996D),
                                iconTint = Color(0xFF061611),
                                onClick = { launchExternalApp("com.luna.music") }
                            )
                            CarPlayDockIcon(
                                icon = Icons.Default.Map,
                                startColor = Color(0xFF42C77A),
                                endColor = Color(0xFF1E874B),
                                onClick = { launchExternalApp("com.baidu.BaiduMap") }
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF1F2A38))
                                .clickable { showAppGrid = !showAppGrid },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (showAppGrid) Icons.Default.Dashboard else Icons.Default.Apps,
                                contentDescription = "切换视图",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }

                // 2. 右侧主内容区
                if (showAppGrid) {
                    CarPlayAppGrid(
                        onEnterPocketMode = {
                            pocketMode = true
                            setPocketDimMode(true)
                        },
                        onBackToSettings = { finish() }
                    )
                } else {
                    CarPlaySplitDashboard(
                        status = status,
                        hasSyncPerm = hasSyncPerm,
                        onRequestSyncPerm = { openNotificationListenerSettings() },
                        onEnterPocketMode = {
                            pocketMode = true
                            setPocketDimMode(true)
                        },
                        onBackToSettings = { finish() }
                    )
                }
            }

            // 透明防误触层：只把手机背光降到 1% 并拦截误触，车机仪表始终高亮显示
            if (pocketMode) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Transparent)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onDoubleTap = {
                                    pocketMode = false
                                    setPocketDimMode(false)
                                }
                            )
                        },
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Surface(
                        color = Color(0xB3000000),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, Color(0xFF00E5A0)),
                        modifier = Modifier.padding(bottom = 8.dp)
                    ) {
                        Text(
                            text = "省电防误触已锁定（仪表保持高亮）· 双击解锁",
                            color = Color(0xFF00E5A0),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun CarPlayDockIcon(
        icon: ImageVector,
        startColor: Color,
        endColor: Color,
        iconTint: Color = Color.White,
        onClick: () -> Unit
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(Brush.linearGradient(listOf(startColor, endColor)))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(24.dp))
        }
    }

    @Composable
    private fun CarPlaySplitDashboard(
        status: CastStatus,
        hasSyncPerm: Boolean,
        onRequestSyncPerm: () -> Unit,
        onEnterPocketMode: () -> Unit,
        onBackToSettings: () -> Unit
    ) {
        val isStreaming = status.state == ConnectionState.STREAMING

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 左侧 56%：高德实时导航 HUD（导航中） / 骑行车速表（空闲时）
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (status.navActive) Color(0xFF0E1D2F) else Color(0xE6141B25)
                ),
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(
                    1.dp,
                    if (status.navActive) Color(0xFF2563EB) else Color(0xFF233042)
                ),
                modifier = Modifier
                    .weight(0.56f)
                    .fillMaxHeight()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // 顶部栏
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (status.navActive) Color(0xFF38BDF8) else Color(0xFF00E5A0))
                            )
                            Text(
                                text = if (status.navActive) "高德实时导航" else "SYM HUSKY 150",
                                color = if (status.navActive) Color(0xFF38BDF8) else Color(0xFF00E5A0),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Surface(
                            color = Color(0xFF1D2838),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = if (status.navActive) {
                                    String.format(Locale.US, "%02.0f km/h · %d FPS", status.speedKmh, status.fpsActual)
                                } else if (isStreaming) {
                                    "800×352 · ${status.fpsActual} FPS"
                                } else {
                                    "等待连接"
                                },
                                color = Color(0xFFB5C3D4),
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    // 中部核心显示区：导航激活时显示大号转向箭头 + 距离路名，否则显示大字时速
                    if (status.navActive) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { launchExternalApp("com.autonavi.minimap") },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(74.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(
                                        Brush.linearGradient(
                                            listOf(Color(0xFF2563EB), Color(0xFF0284C7))
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = turnIconFor(status.navTurnType),
                                    contentDescription = "转向指引",
                                    tint = Color.White,
                                    modifier = Modifier.size(48.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = status.navPrimaryText,
                                    color = Color.White,
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = status.navSecondaryText,
                                    color = Color(0xFF93C5FD),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = String.format(Locale.US, "%02.0f", status.speedKmh),
                                color = Color.White,
                                fontSize = 68.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Column(modifier = Modifier.padding(bottom = 12.dp)) {
                                Text("km/h", color = Color(0xFF8D9BAE), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    text = String.format(Locale.US, "本次 %.1f km", status.tripDistanceKm),
                                    color = Color(0xFF00E5A0),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    // 底部快捷操作
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuickPillButton(
                            label = if (status.navActive) "切到高德地图" else "开启高德导航",
                            bgColor = Color(0xFF1976F3),
                            textColor = Color.White,
                            modifier = Modifier.weight(1.25f),
                            onClick = { launchExternalApp("com.autonavi.minimap") }
                        )
                        QuickPillButton(
                            label = "附近加油",
                            bgColor = Color(0xFF1F2B3A),
                            textColor = Color(0xFF00E5A0),
                            modifier = Modifier.weight(0.95f),
                            onClick = { launchAmapNearbyGas() }
                        )
                        if (!hasSyncPerm) {
                            QuickPillButton(
                                label = "授权同步",
                                bgColor = Color(0xFF332610),
                                textColor = Color(0xFFFFB74D),
                                modifier = Modifier.weight(0.95f),
                                onClick = onRequestSyncPerm
                            )
                        } else {
                            QuickPillButton(
                                label = "百度地图",
                                bgColor = Color(0xFF1F2B3A),
                                textColor = Color.White,
                                modifier = Modifier.weight(0.95f),
                                onClick = { launchExternalApp("com.baidu.BaiduMap") }
                            )
                        }
                    }
                }
            }

            // 右侧 44%：上下双卡
            Column(
                modifier = Modifier
                    .weight(0.44f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 右上卡：投屏链路与超低亮防误触
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xE6141B25)),
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, Color(0xFF233042)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.44f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = if (isStreaming) "仪表投屏中" else "链路状态",
                                color = Color(0xFF8D9BAE),
                                fontSize = 11.sp
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = status.message,
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "已推流 ${status.framesSent} 帧",
                                color = Color(0xFF00E5A0),
                                fontSize = 11.sp
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF1E2A38))
                                    .clickable(onClick = onEnterPocketMode),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.DarkMode, "省电防误触", tint = Color(0xFF00E5A0), modifier = Modifier.size(20.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF1E2A38))
                                    .clickable(onClick = onBackToSettings),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Settings, "返回设置", tint = Color(0xFFB5C3D4), modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }

                // 右下卡：CarPlay 实时专辑封面 + 歌名音乐卡片
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xE6141B25)),
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, Color(0xFF233042)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.56f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            AlbumArtBadge(
                                bitmap = status.mediaArt,
                                onClick = { launchExternalApp("com.luna.music") }
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { launchExternalApp("com.luna.music") }
                            ) {
                                Text(
                                    text = status.mediaTitle,
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = status.mediaArtist,
                                    color = Color(0xFF8D9BAE),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (!hasSyncPerm) {
                                Surface(
                                    color = Color(0xFF1F2B3A),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.clickable(onClick = onRequestSyncPerm)
                                ) {
                                    Text(
                                        text = "授权同步",
                                        color = Color(0xFF00E5A0),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }) {
                                Icon(Icons.Default.SkipPrevious, "上一曲", tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(Color.White)
                                    .clickable { sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (status.isMediaPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = "播放暂停",
                                    tint = Color(0xFF0A0D12),
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            IconButton(onClick = { sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT) }) {
                                Icon(Icons.Default.SkipNext, "下一曲", tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun AlbumArtBadge(bitmap: Bitmap?, onClick: () -> Unit) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "专辑封面",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onClick)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF00F0A8), Color(0xFF00996D))
                        )
                    )
                    .clickable(onClick = onClick),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.MusicNote, null, tint = Color(0xFF061611), modifier = Modifier.size(22.dp))
            }
        }
    }

    @Composable
    private fun QuickPillButton(
        label: String,
        bgColor: Color,
        textColor: Color,
        modifier: Modifier = Modifier,
        onClick: () -> Unit
    ) {
        Box(
            modifier = modifier
                .height(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(bgColor)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = textColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }

    @Composable
    private fun CarPlayAppGrid(
        onEnterPocketMode: () -> Unit,
        onBackToSettings: () -> Unit
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xE6141B25)),
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, Color(0xFF233042)),
            modifier = Modifier.fillMaxSize()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.SpaceEvenly
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceAround
                ) {
                    GridAppTile("高德地图", Icons.Default.Navigation, Color(0xFF2B95FF), Color(0xFF1158D6)) {
                        launchExternalApp("com.autonavi.minimap")
                    }
                    GridAppTile("百度地图", Icons.Default.Map, Color(0xFF42C77A), Color(0xFF1E874B)) {
                        launchExternalApp("com.baidu.BaiduMap")
                    }
                    GridAppTile("汽水音乐", Icons.Default.MusicNote, Color(0xFF00F0A8), Color(0xFF00996D), Color(0xFF061611)) {
                        launchExternalApp("com.luna.music")
                    }
                    GridAppTile("附近加油", Icons.Default.LocalGasStation, Color(0xFFFF9F43), Color(0xFFD66A00)) {
                        launchAmapNearbyGas()
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceAround
                ) {
                    GridAppTile("电话", Icons.Default.Phone, Color(0xFF34C759), Color(0xFF1E8E3E)) {
                        launchDialer()
                    }
                    GridAppTile("网易云", Icons.Default.MusicNote, Color(0xFFFF5252), Color(0xFFC62828)) {
                        launchExternalApp("com.netease.cloudmusic")
                    }
                    GridAppTile("省电防误触", Icons.Default.DarkMode, Color(0xFF2C3A4E), Color(0xFF182230), Color(0xFF00E5A0)) {
                        onEnterPocketMode()
                    }
                    GridAppTile("返回设置", Icons.Default.Settings, Color(0xFF3B4859), Color(0xFF222B38)) {
                        onBackToSettings()
                    }
                }
            }
        }
    }

    @Composable
    private fun GridAppTile(
        label: String,
        icon: ImageVector,
        startColor: Color,
        endColor: Color,
        iconTint: Color = Color.White,
        onClick: () -> Unit
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.clickable(onClick = onClick)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Brush.linearGradient(listOf(startColor, endColor))),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = label, tint = iconTint, modifier = Modifier.size(30.dp))
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = label,
                color = Color(0xFFE2EAF2),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
