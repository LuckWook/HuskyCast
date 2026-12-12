package com.huskycast.app.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.amap.api.location.AMapLocationClient
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.TextureMapView
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.MyLocationStyle
import com.amap.api.navi.AMapNavi
import com.amap.api.navi.AMapNaviView
import com.amap.api.navi.AMapNaviViewOptions
import com.amap.api.navi.NaviSetting
import com.amap.api.navi.SimpleNaviListener
import com.amap.api.navi.enums.MapStyle
import com.amap.api.navi.enums.NaviType
import com.amap.api.navi.model.AMapCalcRouteResult
import com.amap.api.navi.model.NaviInfo
import com.amap.api.navi.model.NaviPoi
import com.amap.api.services.core.LatLonPoint
import com.amap.api.services.core.PoiItemV2
import com.amap.api.services.core.ServiceSettings
import com.amap.api.services.poisearch.PoiResultV2
import com.amap.api.services.poisearch.PoiSearchV2
import com.huskycast.app.core.CastStateHolder
import kotlin.math.roundToInt

private data class LiveNaviHud(
    val stepRemainMeters: Int = 0,
    val nextRoadName: String = "",
    val currentRoadName: String = "",
    val pathRemainMeters: Int = 0,
    val pathRemainSeconds: Int = 0,
    val speedKmh: Int = 0,
    val voiceText: String = ""
)

private data class SearchPlaceItem(
    val name: String,
    val address: String,
    val poiId: String,
    val lat: Double,
    val lng: Double
)

private enum class NaviVoiceStyle(val sdkMode: Int, val label: String) {
    DETAIL(2, "详细"),
    CONCISE(1, "简洁"),
    MUTE(3, "静音");

    fun next(): NaviVoiceStyle = when (this) {
        DETAIL -> CONCISE
        CONCISE -> MUTE
        MUTE -> DETAIL
    }
}

private fun ensureAmapPrivacy(context: Context) {
    val appCtx = context.applicationContext
    runCatching {
        MapsInitializer.updatePrivacyShow(appCtx, true, true)
        MapsInitializer.updatePrivacyAgree(appCtx, true)
        AMapLocationClient.updatePrivacyShow(appCtx, true, true)
        AMapLocationClient.updatePrivacyAgree(appCtx, true)
        ServiceSettings.updatePrivacyShow(appCtx, true, true)
        ServiceSettings.updatePrivacyAgree(appCtx, true)
        NaviSetting.updatePrivacyShow(appCtx, true, true)
        NaviSetting.updatePrivacyAgree(appCtx, true)
    }.onFailure {
        CastStateHolder.log("高德隐私合规设置异常: ${it.message}")
    }
}

@Composable
fun EmbeddedAmapPanel(
    speedKmh: Float,
    tripDistanceKm: Float,
    fpsActual: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    remember { ensureAmapPrivacy(context); true }

    var currentLatLng by remember { mutableStateOf<LatLng?>(null) }
    var mapGpsSpeed by remember { mutableStateOf(0f) }
    var isNavigating by remember { mutableStateOf(false) }
    var isCalculating by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<SearchPlaceItem>>(emptyList()) }
    var searchStatusText by remember { mutableStateOf("输入目的地后点击「搜索」") }
    var destinationName by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf("") }
    var mapInitError by remember { mutableStateOf<String?>(null) }
    var naviHud by remember { mutableStateOf(LiveNaviHud()) }
    var aMapRef by remember { mutableStateOf<AMap?>(null) }
    var voiceStyle by remember { mutableStateOf(NaviVoiceStyle.DETAIL) }

    val amapNavi = remember {
        runCatching {
            AMapNavi.getInstance(context.applicationContext).apply {
                setUseInnerVoice(true, true)
                setBroadcastMode(NaviVoiceStyle.DETAIL.sdkMode)
            }
        }.onFailure {
            CastStateHolder.log("AmapNavi 初始化异常: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    fun applyVoiceStyle(style: NaviVoiceStyle) {
        voiceStyle = style
        runCatching {
            amapNavi?.setBroadcastMode(style.sdkMode)
            if (style == NaviVoiceStyle.MUTE) {
                amapNavi?.stopSpeak()
                amapNavi?.setUseInnerVoice(false, true)
            } else {
                amapNavi?.setUseInnerVoice(true, true)
                amapNavi?.startSpeak()
            }
        }
        Toast.makeText(context, "高德语音：${style.label}播报", Toast.LENGTH_SHORT).show()
    }

    DisposableEffect(amapNavi) {
        val listener = object : SimpleNaviListener() {
            override fun onCalculateRouteSuccess(routeResult: AMapCalcRouteResult?) {
                mainHandler.post {
                    isCalculating = false
                    statusBanner = ""
                    isNavigating = true
                    runCatching {
                        amapNavi?.setBroadcastMode(voiceStyle.sdkMode)
                        if (voiceStyle == NaviVoiceStyle.MUTE) {
                            amapNavi?.stopSpeak()
                            amapNavi?.setUseInnerVoice(false, true)
                        } else {
                            amapNavi?.setUseInnerVoice(true, true)
                            amapNavi?.startSpeak()
                        }
                        amapNavi?.startNavi(NaviType.GPS)
                    }
                    CastStateHolder.log("高德导航: 算路成功，开始实时导航 -> $destinationName")
                }
            }

            override fun onCalculateRouteFailure(routeResult: AMapCalcRouteResult?) {
                mainHandler.post {
                    isCalculating = false
                    val code = routeResult?.errorCode ?: -1
                    statusBanner = "算路失败(错误码 $code)，请检查4G网络或室外定位"
                    CastStateHolder.log("高德导航: 算路失败 code=$code")
                }
            }

            override fun onNaviInfoUpdate(naviInfo: NaviInfo?) {
                if (naviInfo == null) return
                mainHandler.post {
                    naviHud = LiveNaviHud(
                        stepRemainMeters = naviInfo.curStepRetainDistance,
                        nextRoadName = naviInfo.nextRoadName ?: "",
                        currentRoadName = naviInfo.currentRoadName ?: "",
                        pathRemainMeters = naviInfo.pathRetainDistance,
                        pathRemainSeconds = naviInfo.pathRetainTime,
                        speedKmh = naviInfo.currentSpeed,
                        voiceText = naviHud.voiceText
                    )
                }
            }

            override fun onGetNavigationText(text: String?) {
                if (!text.isNullOrBlank()) {
                    mainHandler.post {
                        naviHud = naviHud.copy(voiceText = text)
                    }
                }
            }

            override fun onArriveDestination() {
                mainHandler.post {
                    statusBanner = "已到达目的地：$destinationName"
                    isNavigating = false
                    runCatching { amapNavi?.stopNavi() }
                }
            }
        }
        runCatching { amapNavi?.addAMapNaviListener(listener) }
        onDispose {
            runCatching { amapNavi?.removeAMapNaviListener(listener) }
            runCatching { amapNavi?.stopNavi() }
        }
    }

    fun triggerPoiSearch(keyword: String, nearbyOnly: Boolean = false) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) {
            searchResults = emptyList()
            searchStatusText = "请输入目的地名称"
            return
        }
        keyboardController?.hide()
        searchStatusText = "正在搜索「$trimmed」..."
        searchResults = emptyList()

        runCatching {
            val query = PoiSearchV2.Query(trimmed, "", "").apply {
                pageSize = 12
                pageNum = 1
            }
            val poiSearch = PoiSearchV2(context, query)
            if (nearbyOnly && currentLatLng != null) {
                val cur = currentLatLng!!
                poiSearch.bound = PoiSearchV2.SearchBound(
                    LatLonPoint(cur.latitude, cur.longitude),
                    15000
                )
            }
            poiSearch.setOnPoiSearchListener(object : PoiSearchV2.OnPoiSearchListener {
                override fun onPoiSearched(result: PoiResultV2?, rCode: Int) {
                    mainHandler.post {
                        if (rCode == 1000) {
                            val items = result?.pois.orEmpty().mapNotNull { poi ->
                                val pt = poi.latLonPoint ?: return@mapNotNull null
                                val addr = listOfNotNull(poi.adName, poi.snippet)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · ")
                                SearchPlaceItem(
                                    name = poi.title ?: trimmed,
                                    address = addr,
                                    poiId = poi.poiId ?: "",
                                    lat = pt.latitude,
                                    lng = pt.longitude
                                )
                            }
                            searchResults = items
                            searchStatusText = if (items.isEmpty()) {
                                "未找到「$trimmed」相关地点，请换个关键词"
                            } else {
                                "找到 ${items.size} 个地点，点击即可开始导航"
                            }
                        } else {
                            searchStatusText = "搜索失败（高德错误码 $rCode），请检查网络或 Key/SHA1"
                            CastStateHolder.log("高德POI搜索失败: rCode=$rCode, keyword=$trimmed")
                        }
                    }
                }

                override fun onPoiItemSearched(item: PoiItemV2?, rCode: Int) = Unit
            })
            poiSearch.searchPOIAsyn()
        }.onFailure {
            searchStatusText = "搜索调用异常: ${it.message}"
            CastStateHolder.log("高德POI搜索异常: ${it.message}")
        }
    }

    fun startNavigationTo(place: SearchPlaceItem) {
        val navi = amapNavi ?: run {
            statusBanner = "导航引擎未就绪"
            return
        }
        destinationName = place.name
        showSearch = false
        isCalculating = true
        statusBanner = "正在规划摩托路线(避开高速) -> ${place.name}..."

        val startPoi = currentLatLng?.let { NaviPoi("我的位置", it, "") }
        val endPoi = NaviPoi(place.name, LatLng(place.lat, place.lng), place.poiId)
        val strategy = runCatching {
            navi.strategyConvert(true, true, false, false, false)
        }.getOrDefault(0)

        val ok = runCatching {
            navi.setBroadcastMode(voiceStyle.sdkMode)
            navi.calculateDriveRoute(startPoi, endPoi, null, strategy)
        }.getOrDefault(false)

        if (!ok) {
            isCalculating = false
            statusBanner = "算路未启动，请等待 GPS 定位成功后再试"
        }
    }

    fun stopNavigation() {
        runCatching { amapNavi?.stopNavi() }
        isNavigating = false
        isCalculating = false
        statusBanner = ""
    }

    val displaySpeed = when {
        isNavigating && naviHud.speedKmh > 0 -> naviHud.speedKmh
        speedKmh > 0.5f -> speedKmh.roundToInt()
        else -> mapGpsSpeed.roundToInt()
    }

    val voiceIcon = when (voiceStyle) {
        NaviVoiceStyle.DETAIL -> Icons.Rounded.VolumeUp
        NaviVoiceStyle.CONCISE -> Icons.Rounded.VolumeDown
        NaviVoiceStyle.MUTE -> Icons.Rounded.VolumeOff
    }
    val voiceTint = when (voiceStyle) {
        NaviVoiceStyle.DETAIL -> Color(0xFF2FE6A6)
        NaviVoiceStyle.CONCISE -> Color(0xFF4DA3FF)
        NaviVoiceStyle.MUTE -> Color(0xFFFF7A85)
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xFF0E141C))
    ) {
        if (!isNavigating) {
            // ===== 模式 1：巡航暗夜 3D 地图 =====
            val mapView = remember {
                runCatching {
                    TextureMapView(context).apply { onCreate(null) }
                }.onFailure {
                    mapInitError = "${it.javaClass.simpleName}: ${it.message}"
                    CastStateHolder.log("TextureMapView 初始化失败: ${it.stackTraceToString().take(400)}")
                }.getOrNull()
            }

            if (mapView != null) {
                DisposableEffect(lifecycleOwner, mapView) {
                    val observer = LifecycleEventObserver { _, event ->
                        runCatching {
                            when (event) {
                                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                                else -> Unit
                            }
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    runCatching { mapView.onResume() }
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                        runCatching { mapView.onPause() }
                        runCatching { mapView.onDestroy() }
                    }
                }

                AndroidView(
                    factory = {
                        mapView.also { mv ->
                            runCatching {
                                val aMap = mv.map
                                aMapRef = aMap
                                aMap.mapType = AMap.MAP_TYPE_NIGHT
                                aMap.isTrafficEnabled = true
                                aMap.showBuildings(true)
                                aMap.uiSettings.apply {
                                    isZoomControlsEnabled = false
                                    isMyLocationButtonEnabled = false
                                    isCompassEnabled = false
                                    isScaleControlsEnabled = false
                                }
                                val locStyle = MyLocationStyle().apply {
                                    myLocationType(MyLocationStyle.LOCATION_TYPE_LOCATION_ROTATE)
                                    interval(2000L)
                                    showMyLocation(true)
                                }
                                aMap.myLocationStyle = locStyle
                                aMap.isMyLocationEnabled = true
                                aMap.moveCamera(CameraUpdateFactory.zoomTo(16.5f))
                                aMap.setOnMyLocationChangeListener { loc ->
                                    if (loc != null && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
                                        currentLatLng = LatLng(loc.latitude, loc.longitude)
                                        mapGpsSpeed = (loc.speed * 3.6f).coerceAtLeast(0f)
                                    }
                                }
                            }.onFailure {
                                mapInitError = "AMap配置异常: ${it.message}"
                                CastStateHolder.log("AMap配置异常: ${it.message}")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "地图初始化异常：${mapInitError ?: "未知错误"}",
                        color = Color(0xFFFF8A80),
                        fontSize = 13.sp
                    )
                }
            }

            // 顶部悬浮栏：搜索 + 加油 + 播报风格切换 + FPS
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xD9141C26))
                        .clickable { showSearch = true }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = Color(0xFF4DA3FF),
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (isCalculating) "正在算路..." else "去哪儿？",
                        color = Color(0xFFE5ECF4),
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xD9141C26))
                        .clickable {
                            searchQuery = "加油站"
                            showSearch = true
                            triggerPoiSearch("加油站", nearbyOnly = true)
                        }
                        .padding(horizontal = 10.dp, vertical = 9.dp)
                ) {
                    Text(
                        text = "加油",
                        color = Color(0xFF2FE6A6),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // 一键切换高德播报风格（详细 / 简洁 / 静音）
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xD9141C26))
                        .clickable { applyVoiceStyle(voiceStyle.next()) }
                        .padding(horizontal = 9.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = voiceIcon,
                        contentDescription = "播报风格",
                        tint = voiceTint,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = voiceStyle.label,
                        color = voiceTint,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xCC101720))
                        .padding(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "$fpsActual FPS",
                        color = Color(0xFFAEC0D6),
                        fontSize = 11.sp
                    )
                }
            }

            // 右下角回正定位按钮
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(12.dp)
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color(0xD9141C26))
                    .clickable {
                        currentLatLng?.let {
                            aMapRef?.animateCamera(CameraUpdateFactory.newLatLngZoom(it, 17f))
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.MyLocation,
                    contentDescription = "定位",
                    tint = Color(0xFF4DA3FF),
                    modifier = Modifier.size(20.dp)
                )
            }

            // 左下角速度与里程胶囊
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xD90E141C))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = String.format("%02d", displaySpeed),
                    color = Color.White,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 36.sp
                )
                Spacer(Modifier.width(6.dp))
                Column(modifier = Modifier.padding(bottom = 3.dp)) {
                    Text("km/h", color = Color(0xFF9EB0C6), fontSize = 11.sp)
                    Text(
                        text = String.format("本次 %.1f km", tripDistanceKm),
                        color = Color(0xFF2FE6A6),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        } else {
            // ===== 模式 2：实时 3D 导航视图 =====
            val naviView = remember {
                runCatching {
                    AMapNaviView(context).apply {
                        onCreate(null)
                        val opts = viewOptions ?: AMapNaviViewOptions()
                        opts.setMapStyle(MapStyle.NIGHT, "")
                        opts.setLayoutVisible(false)
                        opts.setTrafficLine(true)
                        opts.setAutoChangeZoom(true)
                        opts.setNaviArrowVisible(true)
                        viewOptions = opts
                    }
                }.onFailure {
                    statusBanner = "导航视图初始化失败: ${it.message}"
                    CastStateHolder.log("AMapNaviView 初始化失败: ${it.message}")
                }.getOrNull()
            }

            if (naviView != null) {
                DisposableEffect(lifecycleOwner, naviView) {
                    val observer = LifecycleEventObserver { _, event ->
                        runCatching {
                            when (event) {
                                Lifecycle.Event.ON_RESUME -> naviView.onResume()
                                Lifecycle.Event.ON_PAUSE -> naviView.onPause()
                                Lifecycle.Event.ON_DESTROY -> naviView.onDestroy()
                                else -> Unit
                            }
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    runCatching { naviView.onResume() }
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                        runCatching { naviView.onPause() }
                        runCatching { naviView.onDestroy() }
                    }
                }

                AndroidView(
                    factory = { naviView },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // 顶部导航指引条 + 播报切换按钮 + 结束按钮
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .padding(10.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xEB0D1D17))
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Navigation,
                    contentDescription = null,
                    tint = Color(0xFF2FE6A6),
                    modifier = Modifier.size(26.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = formatMeters(naviHud.stepRemainMeters) +
                            if (naviHud.nextRoadName.isNotBlank()) " 进入 ${naviHud.nextRoadName}" else " 沿当前道路行驶",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "剩余 ${formatMeters(naviHud.pathRemainMeters)} · 约 ${formatDuration(naviHud.pathRemainSeconds)} · $destinationName",
                        color = Color(0xFF9DE6C8),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(6.dp))
                // 导航中一键切换 详细/简洁/静音
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF1A2E27))
                        .clickable { applyVoiceStyle(voiceStyle.next()) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = voiceIcon,
                        contentDescription = "切换播报",
                        tint = voiceTint,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = voiceStyle.label,
                        color = voiceTint,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF3A1D22))
                        .clickable { stopNavigation() }
                        .padding(horizontal = 9.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "结束",
                        color = Color(0xFFFF7A85),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xE00E141C))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "${String.format("%02d", displaySpeed)} km/h",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        if (statusBanner.isNotBlank() && !showSearch) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xE61B2430))
                    .clickable { statusBanner = "" }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(statusBanner, color = Color(0xFFFFD166), fontSize = 12.sp)
            }
        }

        // ===== 目的地搜索浮层 =====
        if (showSearch) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xF50E141C))
                    .padding(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF1A2432))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = Color(0xFF4DA3FF),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                            cursorBrush = SolidColor(Color(0xFF2FE6A6)),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = { triggerPoiSearch(searchQuery) }
                            ),
                            modifier = Modifier.fillMaxWidth(),
                            decorationBox = { inner ->
                                if (searchQuery.isEmpty()) {
                                    Text("输入目的地名称...", color = Color(0xFF7D90A8), fontSize = 14.sp)
                                }
                                inner()
                            }
                        )
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF1A7BFF))
                            .clickable { triggerPoiSearch(searchQuery) }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text("搜索", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF253244))
                            .clickable { showSearch = false }
                            .padding(horizontal = 10.dp, vertical = 10.dp)
                    ) {
                        Text("取消", color = Color(0xFFD5E1EE), fontSize = 13.sp)
                    }
                }

                Spacer(Modifier.height(6.dp))

                Text(
                    text = searchStatusText,
                    color = if (searchStatusText.contains("失败") || searchStatusText.contains("异常"))
                        Color(0xFFFFD166) else Color(0xFF8FA3BA),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )

                Spacer(Modifier.height(6.dp))

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(searchResults) { place ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF17202C))
                                .clickable { startNavigationTo(place) }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Place,
                                contentDescription = null,
                                tint = Color(0xFF2FE6A6),
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = place.name,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (place.address.isNotBlank()) {
                                    Text(
                                        text = place.address,
                                        color = Color(0xFF8FA3BA),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Text(
                                text = "导航",
                                color = Color(0xFF4DA3FF),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatMeters(meters: Int): String {
    return when {
        meters <= 0 -> "0米"
        meters < 1000 -> "${meters}米"
        else -> String.format("%.1f公里", meters / 1000f)
    }
}

private fun formatDuration(seconds: Int): String {
    val mins = (seconds / 60).coerceAtLeast(1)
    return if (mins < 60) "${mins}分钟" else "${mins / 60}小时${mins % 60}分"
}
