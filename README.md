# HuskyCast — 三阳哈士奇 150（22款）骑行投屏与车载分屏桌面

专为支持 **MotoFun / EasyConn（CarbitLink）** 协议的 **2022 款三阳哈士奇 150（SYM Husky 150）** TFT 仪表打造的开源安卓投屏工程，参考 CarWithin 的骑行体验理念设计。

## 核心功能

1. **类 CarPlay / CarWithin 骑行分屏桌面（强制横屏）**
   - 左侧 CarPlay 风格 Dock 栏：实时时间、EasyConn 连接灯、一键切【分屏桌面 / 高德地图 / 百度地图 / 单应用投屏 / 全黑省电】。
   - 中间主视图（~65% 宽度）：实时 GPS 车速、骑行里程、计时与一键拉起高德/百度摩托车导航。
   - 右侧媒体与状态卡片（~35% 宽度）：系统媒体控制（网易云音乐 / QQ 音乐 / Spotify 播放、暂停、切歌）+ 推流帧率/连接状态监控。
2. **骑行体验深度优化**
   - **自动强制横屏**：进入骑行桌面即锁定横屏，铺满哈士奇 150 上方宽屏区，无左右黑边。
   - **全黑防误触省电遮罩（Pocket Blackout）**：一键黑屏压低亮度，放口袋防误触且不断连；**双击屏幕**退出黑屏。
   - **断线自动重连**：内置前台保活服务与指数退避重连机制（3s → 5s → 10s）。
   - **单应用投屏快捷入口**：支持 Android 14+ 系统单应用录屏选择器（可只投高德地图，屏蔽微信弹窗）。
   - **双通道上网**：连上仪表 `EASYCONN_5G-*` Wi-Fi 时自动声明无外网通道，保持手机 4G/5G 正常在线。

---

## 零本地环境：用 GitHub Actions 云端自动编译 APK（推荐）

无需在电脑安装 Android Studio 或 Go 环境，3 分钟即可在 GitHub 云端产出可安装的 `.apk`：

1. 在 GitHub 新建一个仓库（公开或私有均可），例如 `HuskyCast`。
2. 解压本压缩包，将文件夹内所有文件（注意包含隐藏目录 `.github/`）上传/推送到你的仓库根目录。
3. 打开仓库顶部的 **Actions** 页面，点击左侧 **Build HuskyCast APK** → 点击右侧 **Run workflow**。
4. 等待约 3–5 分钟构建完成后，点击本次运行记录，在底部的 **Artifacts** 区域下载 `HuskyCast-debug-apk`。
5. 解压得到 `HuskyCast-debug.apk`，传到安卓手机（Android 14+）直接安装即可。

> **底层协议说明**：GitHub Actions 会自动拉取开源的 [`vincenzobpt/ridedaemon-lib`](https://github.com/vincenzobpt/ridedaemon-lib) 并通过 `gomobile` 编译生成 `app/libs/hudlib.aar`，保证与 22 款哈士奇 150（`EASYCONN_5G-*` / 系统版本 V1.8.0-02）的 EasyConn 握手及轮询 H.264 推流完全兼容。

---

## 本地编译（可选）

需要 JDK 21、Android SDK (API 35/36)、Go 1.22+ 与 `gomobile`：

```bash
# 1. 编译 EasyConn 底层库 hudlib.aar
git clone https://github.com/vincenzobpt/ridedaemon-lib /tmp/ridedaemon-lib
cd /tmp/ridedaemon-lib
gomobile bind -target=android -androidapi 31 -o /path/to/HuskyCast/app/libs/hudlib.aar ./hud/api

# 2. 编译调试版 APK
cd /path/to/HuskyCast
./gradlew assembleDebug
```

编译产物位于 `app/build/outputs/apk/debug/app-debug.apk`。

---

## 上车使用步骤（请原地驻车测试）

1. 关闭手机后台的官方 **MotoFun**，防止抢占仪表 Wi-Fi。
2. 打开哈士奇 150 电门，保持仪表在二维码/投屏待机界面。
3. 打开 **HuskyCast**，确认 Wi-Fi 预设为你的仪表热点（默认 `EASYCONN_5G-1850F2` / 密码 `12345678`，可在设置页修改）。
4. 点击 **「一键连接并进入骑行桌面」**，在系统弹窗中选择共享整个屏幕（配合内置分屏桌面）或单个应用（如高德地图）。
5. 投屏成功后，可点击左侧 Dock 栏的 **月亮图标** 进入全黑防误触模式，将手机放入口袋即可。

## 开源协议

本项目采用 **GPL-3.0** 协议开源（与 `ridedaemon-lib` 保持一致）。仅用于个人硬件互联折腾与学习，请勿在骑行过程中操作手机屏幕。
