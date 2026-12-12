package com.huskycast.app.ui

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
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
                    background = Color(0xFF080B0E),
                    surface = Color(0xFF141A22)
                )
            ) {
                RideSplitScreen()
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
        lp.screenBrightness =
            if (enabled) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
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

    @Composable
    private fun RideSplitScreen() {
        val status by CastStateHolder.status.collectAsState()
        var pocketMode by remember { mutableStateOf(false) }
        var clockText by remember { mutableStateOf("00:00") }

        LaunchedEffect(Unit) {
            val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
            while (true) {
                clockText = fmt.format(Date())
                delay(5000)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF080B0E))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 1. Left CarPlay-style Dock
                Column(
                    modifier = Modifier
                        .width(72.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF11161D))
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = clockText,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                        Spacer(Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(
                                    if (status.state == ConnectionState.STREAMING) {
                                        Color(0xFF00E5A0)
                                    } else Color(0xFFFFB74D)
                                )
                        )
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        IconButton(onClick = { launchExternalApp("com.autonavi.minimap") }) {
                            Icon(
                                Icons.Default.Navigation,
                                contentDescription = "高德地图",
                                tint = Color(0xFF4FC3F7)
                            )
                        }
                        IconButton(onClick = { launchExternalApp("com.baidu.BaiduMap") }) {
                            Icon(
                                Icons.Default.Map,
                                contentDescription = "百度地图",
                                tint = Color(0xFF81C784)
                            )
                        }
                        IconButton(onClick = { launchExternalApp("com.luna.music") }) {
                            Icon(
                                Icons.Default.MusicNote,
                                contentDescription = "汽水音乐",
                                tint = Color(0xFF00E5A0)
                            )
                        }
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            onClick = {
                                pocketMode = true
                                setPocketBlackout(true)
                            }
                        ) {
                            Icon(
                                Icons.Default.DarkMode,
                                contentDescription = "全黑防误触",
                                tint = Color(0xFF00E5A0)
                            )
                        }
                        IconButton(onClick = { finish() }) {
                            Icon(
                                Icons.Default.Home,
                                contentDescription = "返回设置",
                                tint = Color(0xFF9BA7B4)
                            )
                        }
                    }
                }

                // 2. Center Primary Navigation & Ride Telemetry Card
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF141A22)),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .weight(0.62f)
                        .fillMaxHeight()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "SYM HUSKY 150 · 骑行导航",
                                color = Color(0xFF00E5A0),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${status.fpsActual} FPS",
                                color = Color(0xFF8D9AA8),
                                fontSize = 12.sp
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = String.format(Locale.US, "%02.0f", status.speedKmh),
                                color = Color.White,
                                fontSize = 72.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Column(modifier = Modifier.padding(bottom = 14.dp)) {
                                Text("km/h (GPS)", color = Color(0xFF9BA7B4), fontSize = 14.sp)
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "本次 %.1f km",
                                        status.tripDistanceKm
                                    ),
                                    color = Color(0xFF00E5A0),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Button(
                                onClick = { launchExternalApp("com.autonavi.minimap") },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF00E5A0)
                                ),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            ) {
                                Text(
                                    "启动高德导航",
                                    color = Color(0xFF07130E),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Button(
                                onClick = { launchExternalApp("com.baidu.BaiduMap") },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF233040)
                                ),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                            ) {
                                Text(
                                    "启动百度导航",
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                // 3. Right Column: Media Control + Connection Status
                Column(
                    modifier = Modifier
                        .weight(0.38f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF141A22)),
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(0.55f)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("汽水音乐控制", color = Color(0xFF9BA7B4), fontSize = 13.sp)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = { sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }
                                ) {
                                    Icon(
                                        Icons.Default.SkipPrevious,
                                        "上一曲",
                                        tint = Color.White,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF00E5A0))
                                        .clickable {
                                            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.PlayArrow,
                                        "播放/暂停",
                                        tint = Color(0xFF07130E),
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT) }
                                ) {
                                    Icon(
                                        Icons.Default.SkipNext,
                                        "下一曲",
                                        tint = Color.White,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }
                            }
                        }
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF141A22)),
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(0.45f)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("仪表链路状态", color = Color(0xFF9BA7B4), fontSize = 13.sp)
                            Text(
                                text = status.message,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "已推流 ${status.framesSent} 帧 · 点击左侧月亮进防误触黑屏",
                                color = Color(0xFF6E7B8B),
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }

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
                        color = Color(0xFF2B2B2B),
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}
