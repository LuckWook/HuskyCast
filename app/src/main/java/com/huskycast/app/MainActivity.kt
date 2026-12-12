package com.huskycast.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huskycast.app.core.CastStateHolder
import com.huskycast.app.core.ConnectionState
import com.huskycast.app.model.HuskyPrefs
import com.huskycast.app.service.ProjectionForegroundService
import com.huskycast.app.ui.RideDashboardActivity

class MainActivity : ComponentActivity() {

    private var openDashboardAfterGrant = true
    private var pendingLanBrowserMode = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* Permissions handled gracefully */ }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val action = if (pendingLanBrowserMode) {
                CastStateHolder.log("=== 启动局域网浏览器投屏 ===")
                ProjectionForegroundService.ACTION_START_LAN_BROWSER
            } else {
                CastStateHolder.log("=== 开始新一轮哈士奇 150 录屏投屏 ===")
                ProjectionForegroundService.ACTION_START
            }
            val svcIntent = Intent(this, ProjectionForegroundService::class.java).apply {
                this.action = action
                putExtra(ProjectionForegroundService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ProjectionForegroundService.EXTRA_RESULT_DATA, result.data)
            }
            startForegroundService(svcIntent)
            if (openDashboardAfterGrant && !pendingLanBrowserMode) {
                startActivity(Intent(this, RideDashboardActivity::class.java))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CastStateHolder.init(applicationContext)
        requestRuntimePermissions()

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF00E5A0),
                    background = Color(0xFF0B0E11),
                    surface = Color(0xFF151A21)
                )
            ) {
                HomeScreen(
                    onStartOffscreenHud = {
                        CastStateHolder.log("=== 启动真·息屏直推模式 ===")
                        val svcIntent = Intent(this, ProjectionForegroundService::class.java).apply {
                            action = ProjectionForegroundService.ACTION_START_OFFSCREEN_HUD
                        }
                        startForegroundService(svcIntent)
                    },
                    onStartSplitDashboard = {
                        pendingLanBrowserMode = false
                        openDashboardAfterGrant = true
                        launchScreenCapture(singleAppChoice = false)
                    },
                    onStartSingleAppMirror = {
                        pendingLanBrowserMode = false
                        openDashboardAfterGrant = false
                        launchScreenCapture(singleAppChoice = true)
                    },
                    onStartLanBrowserMirror = {
                        pendingLanBrowserMode = true
                        openDashboardAfterGrant = false
                        launchScreenCapture(singleAppChoice = false)
                    },
                    onOpenDashboardOnly = {
                        startActivity(Intent(this, RideDashboardActivity::class.java))
                    },
                    onStopCast = {
                        startService(
                            Intent(this, ProjectionForegroundService::class.java).apply {
                                action = ProjectionForegroundService.ACTION_STOP
                            }
                        )
                    }
                )
            }
        }
    }

    private fun requestRuntimePermissions() {
        val perms = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun launchScreenCapture(singleAppChoice: Boolean) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val cfg = if (singleAppChoice) {
                MediaProjectionConfig.createConfigForUserChoice()
            } else {
                MediaProjectionConfig.createConfigForDefaultDisplay()
            }
            mpm.createScreenCaptureIntent(cfg)
        } else {
            mpm.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }

    @Composable
    private fun HomeScreen(
        onStartOffscreenHud: () -> Unit,
        onStartSplitDashboard: () -> Unit,
        onStartSingleAppMirror: () -> Unit,
        onStartLanBrowserMirror: () -> Unit,
        onOpenDashboardOnly: () -> Unit,
        onStopCast: () -> Unit
    ) {
        val status by CastStateHolder.status.collectAsState()
        var config by remember { mutableStateOf(HuskyPrefs.load(this)) }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0B0E11))
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "HuskyCast",
                color = Color(0xFF00E5A0),
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "22 款三阳哈士奇 150 专用 · 类 CarWithin 骑行分屏投屏",
                color = Color(0xFF9BA7B4),
                fontSize = 13.sp
            )

            // Status card
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151A21)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "当前状态：${status.message}",
                        color = if (status.state == ConnectionState.STREAMING) {
                            Color(0xFF00E5A0)
                        } else Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp
                    )
                    if (status.state == ConnectionState.STREAMING) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "实时帧率 ${status.fpsActual} fps · 已发送 ${status.framesSent} 帧",
                            color = Color(0xFF9BA7B4),
                            fontSize = 12.sp
                        )
                    }
                }
            }

            // 推荐模式：真·息屏直推（无需录屏权限，按电源键锁屏放兜里依然全程亮屏导航+歌名）
            Button(
                onClick = {
                    HuskyPrefs.save(this@MainActivity, config)
                    onStartOffscreenHud()
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5A0)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
            ) {
                Text(
                    "真·息屏直推仪表 (可锁屏放兜里)",
                    color = Color(0xFF07130E),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }

            // 录屏模式（可看完整高德 3D 地图画面）
            Button(
                onClick = {
                    HuskyPrefs.save(this@MainActivity, config)
                    onStartSplitDashboard()
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1D3557)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text(
                    "录屏投屏仪表 (可投高德完整地图)",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                )
            }

            Button(
                onClick = onStartLanBrowserMirror,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B2432)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
            ) {
                Text(
                    "局域网浏览器投屏 (电脑/平板测试)",
                    color = Color(0xFF64B5F6),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        HuskyPrefs.save(this@MainActivity, config)
                        onStartSingleAppMirror()
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("单应用投屏", fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onOpenDashboardOnly,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("进入骑行桌面", fontSize = 13.sp)
                }
            }

            if (status.state != ConnectionState.IDLE) {
                OutlinedButton(
                    onClick = onStopCast,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("停止投屏", color = Color(0xFFFF6B6B))
                }
            }

            // Husky 150 preset card
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151A21)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("哈士奇 150 连接预设", color = Color.White, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = config.ssid,
                        onValueChange = { config = config.copy(ssid = it) },
                        label = { Text("仪表 Wi-Fi 热点名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = config.password,
                        onValueChange = { config = config.copy(password = it) },
                        label = { Text("Wi-Fi 密码") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("断线自动重连", color = Color.White, fontSize = 14.sp)
                        Switch(
                            checked = config.autoReconnect,
                            onCheckedChange = { config = config.copy(autoReconnect = it) }
                        )
                    }
                }
            }

            if (status.recentLogs.isNotEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF101419)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("诊断日志（黑匣子持久化）", color = Color(0xFF9BA7B4), fontSize = 12.sp)
                            TextButton(onClick = { CastStateHolder.clearLogs() }) {
                                Text("清空", color = Color(0xFF00E5A0), fontSize = 11.sp)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        status.recentLogs.takeLast(25).forEach { line ->
                            Text(line, color = Color(0xFFCED6E0), fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}
