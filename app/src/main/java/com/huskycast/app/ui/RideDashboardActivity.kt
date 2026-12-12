package com.huskycast.app.ui

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.huskycast.app.core.CastStateHolder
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

    private fun setPocketBlackout(enabled: Boolean) {
        val lp = window.attributes
        lp.screenBrightness = if (enabled) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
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

    @Composable
    private fun CarWithinStyleScreen() {
        val status by CastStateHolder.status.collectAsState()
        var pocketMode by remember { mutableStateOf(false) }
        var showAppGrid by remember { mutableStateOf(false) }
        var clockText by remember { mutableStateOf("00:00") }
        var batteryPct by remember { mutableIntStateOf(getBatteryPercent()) }

        LaunchedEffect(Unit) {
            val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
            while (true) {
                clockText = fmt.format(Date())
                batteryPct = getBatteryPercent()
                delay(5000)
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
                // 1. 左侧 CarPlay / CarWithin 胶囊 Dock 栏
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
                        // 时间 + 电量 + 连接灯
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

                        // 中部 3 枚 CarPlay 风格彩色圆角 App 图标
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

                        // 底部 CarPlay 分屏 / 九宫格切换键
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

                // 2. 右侧主内容区：CarPlay 分屏主页 vs 应用网格
                if (showAppGrid) {
                    CarPlayAppGrid(
                        onEnterPocketMode = {
                            pocketMode = true
                            setPocketBlackout(true)
                        },
                        onBackToSettings = { finish() }
                    )
                } else {
                    CarPlaySplitDashboard(
                        isStreaming = status.state == ConnectionState.STREAMING,
                        fps = status.fpsActual,
                        framesSent = status.framesSent,
                        speedKmh = status.speedKmh,
                        tripKm = status.tripDistanceKm,
                        statusMsg = status.message,
                        onEnterPocketMode = {
                            pocketMode = true
                            setPocketBlackout(true)
                        },
                        onBackToSettings = { finish() }
                    )
                }
            }

            // OLED 纯黑防误触省电遮罩（双击唤醒）
            if (pocketMode) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onDoubleTap = {
                                    pocketMode = false
                                    setPocketBlackout(false)
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "防误触省电模式中 · 双击恢复画面",
                        color = Color(0xFF282828),
                        fontSize = 13.sp
                    )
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
        isStreaming: Boolean,
        fps: Int,
        framesSent: Long,
        speedKmh: Float,
        tripKm: Float,
        statusMsg: String,
        onEnterPocketMode: () -> Unit,
        onBackToSettings: () -> Unit
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 左侧 56%：CarPlay 导航 & 骑行车速主卡片
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xE6141B25)),
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, Color(0xFF233042)),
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
                    // 顶部车型与推流标签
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
                                    .background(if (isStreaming) Color(0xFF00E5A0) else Color(0xFFFFB74D))
                            )
                            Text(
                                text = "SYM HUSKY 150",
                                color = Color(0xFF00E5A0),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Surface(
                            color = Color(0xFF1D2838),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = if (isStreaming) "800×352 · $fps FPS" else "等待连接",
                                color = Color(0xFFB5C3D4),
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    // 中部大字车速 + 里程
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = String.format(Locale.US, "%02.0f", speedKmh),
                            color = Color.White,
                            fontSize = 68.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Column(modifier = Modifier.padding(bottom = 12.dp)) {
                            Text("km/h", color = Color(0xFF8D9BAE), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(
                                text = String.format(Locale.US, "本次 %.1f km", tripKm),
                                color = Color(0xFF00E5A0),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    // 底部 CarPlay 快捷导航胶囊栏
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuickPillButton(
                            label = "高德导航",
                            bgColor = Color(0xFF1976F3),
                            textColor = Color.White,
                            modifier = Modifier.weight(1.2f),
                            onClick = { launchExternalApp("com.autonavi.minimap") }
                        )
                        QuickPillButton(
                            label = "附近加油",
                            bgColor = Color(0xFF1F2B3A),
                            textColor = Color(0xFF00E5A0),
                            modifier = Modifier.weight(1f),
                            onClick = { launchAmapNearbyGas() }
                        )
                        QuickPillButton(
                            label = "百度地图",
                            bgColor = Color(0xFF1F2B3A),
                            textColor = Color.White,
                            modifier = Modifier.weight(1f),
                            onClick = { launchExternalApp("com.baidu.BaiduMap") }
                        )
                    }
                }
            }

            // 右侧 44%：上下双卡（上：仪表状态+防误触 / 下：汽水音乐 Now Playing）
            Column(
                modifier = Modifier
                    .weight(0.44f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 右上卡：投屏链路与快捷防误触
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xE6141B25)),
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, Color(0xFF233042)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.46f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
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
                                text = statusMsg,
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "已推流 $framesSent 帧",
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
                                Icon(Icons.Default.DarkMode, "防误触黑屏", tint = Color(0xFF00E5A0), modifier = Modifier.size(20.dp))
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

                // 右下卡：CarPlay 风格汽水音乐播放卡片
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xE6141B25)),
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, Color(0xFF233042)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.54f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { launchExternalApp("com.luna.music") }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        Brush.linearGradient(
                                            listOf(Color(0xFF00F0A8), Color(0xFF00996D))
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.MusicNote, null, tint = Color(0xFF061611), modifier = Modifier.size(20.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "汽水音乐",
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                                Text(
                                    text = "点击打开 · 蓝牙耳机直出",
                                    color = Color(0xFF8D9BAE),
                                    fontSize = 11.sp,
                                    maxLines = 1
                                )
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
                                Icon(Icons.Default.PlayArrow, "播放暂停", tint = Color(0xFF0A0D12), modifier = Modifier.size(26.dp))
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
                    GridAppTile("防误触黑屏", Icons.Default.DarkMode, Color(0xFF2C3A4E), Color(0xFF182230), Color(0xFF00E5A0)) {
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
