# 电视悬浮窗（TV Overlay）

[![Build APK](https://github.com/ac523279673/TVOverlay/actions/workflows/build.yml/badge.svg)](https://github.com/ac523279673/TVOverlay/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/ac523279673/TVOverlay?label=release)](https://github.com/ac523279673/TVOverlay/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-4.0%2B-3ddc84.svg)](https://developer.android.com)

**简体中文** | [English](README.en.md)

电视悬浮窗是安卓电视和电视盒子上的悬浮窗工具，可以同时显示实时网速和当前视频的画面信息。两个悬浮窗相互独立，位置、字号、颜色和显示字段都能分开调整；还可以按应用查看流量排行，授权 Shizuku 后，本次开机的流量会进一步拆分为内网和公网。

流量悬浮窗只使用 Android framework，不需要 Shizuku 或 root。画面信息悬浮窗在没有 Shizuku 或 root 时也能使用，但只能显示当前显示输出的模式、分辨率和刷新率；安装 Shizuku 或授予 root 权限后，可以读取实际画面参数，root 还能读取真实码率。

最低支持 Android 4.0（API 14）。界面中英双语，随系统语言切换；源码以 MIT 协议开源。

### 关于改名

2.0 版使用「电视悬浮窗 / TV Overlay」这个名称，早期名称为「TV 流量悬浮窗」，工程曾用名 `TvTrafficOverlay`。GitHub 仓库已从 `ac523279673/TvTrafficOverlay` 改名为 `ac523279673/TVOverlay`。从 2.0 起，安装包名改为 `com.tv.overlay`，与旧包名 `com.tvtraffic.overlay` 是两个独立应用：不会覆盖旧版，也不会迁移旧版设置和已授予的权限，需要重新授权。

## 界面预览

| 权限 | 布局 | 样式与画面 |
|---|---|---|
| ![权限](docs/preview_2.0_perms.png) | ![布局](docs/preview_2.0_layout.png) | ![样式与画面](docs/preview_2.0_style.png) |

| 更新与关于 | 流量排行 |
|---|---|
| ![更新与关于](docs/preview_2.0_about.png) | ![流量排行](docs/preview_2.0_usage.png) |

| 小米电视 / 澎湃 OS 实机（HyperOS 3.0.2.0） |
|---|
| ![小米电视 / 澎湃 OS 实机](docs/preview_2.0_hyperos.webp) |

## 功能

### 流量悬浮窗

- 实时显示整机上行和下行速率，每秒刷新一次。上行在左、下行在右，单位会在 B、KB、MB、GB 之间自动切换。
- 可以拖动到任意位置，也可以吸附到屏幕四角；在设置页还可以用米字键盘按步长微调，或一键回到屏幕中间。
- 支持位置锁定。锁定后，拖动、方向键、四角键、居中键和默认排版都不会移动悬浮窗。
- 背景可在半透明和透明之间切换，字号、上行颜色和下行颜色可以分别调整。

### 画面信息悬浮窗

- 与流量悬浮窗分开显示，位置可以独立拖动，也可以用米字键盘调整，默认位于右下角。
- 内容分三行：第一行是来源、画面模式、分辨率、帧率；第二行是总码率、视频码率、音频码率；第三行是解码器、位深、像素格式。
- 三行采用分层排版：分隔符和字段名更小、更淡，主要数值保持高亮，编码参数行略小。各行始终相对最宽行水平居中，不随窗口靠左或靠右切换对齐方向。
- 每一项都能单独开关。「只显示数值」会去掉码率和编码参数行的名称，「隐藏无数据项」会隐藏当前取不到的字段。
- 暂停播放时不会清空画面信息。
- 读取方式：

| 方式 | 需要什么 | 能显示的内容 |
|---|---|---|
| 显示输出 | 无 | 当前显示输出的模式、分辨率、刷新率 |
| Shizuku 系统读取 | Android 7.0+ 和 Shizuku 授权 | 实际画面模式、分辨率、帧率、解码信息；播放器或解码器主动上报了码率时显示码率，没上报时显示 `--` |
| root 直读 | root 授权 | 在 Shizuku 的基础上，读取播放器当前视频轨和音频轨的真实码率，两轨相加得到总码率；本地文件按文件大小 × 8 ÷ 时长计算 |

普通应用通过公开 API 只能获取当前显示输出的模式、分辨率和刷新率。实际画面模式、帧率和解码信息来自系统合成层 SurfaceFlinger 和 `media.metrics`，普通应用无权读取；在 Android 7.0+ 上，Shizuku 会以 shell 身份执行这些系统读取。即使有 shell 权限，也看不到播放器进程里的轨道码率：播放器没有向系统上报时，码率只能显示 `--`。root 可以直接读取播放器进程里的媒体信息（如 Media3/ExoPlayer 的 `Format` 对象），获取当前视频轨和音频轨的码率；本地文件则按文件大小 × 8 ÷ 时长计算。两种方式都只读取数据，不操作界面，也不读取屏幕文字。取不到数据时，不会用整机网速或应用流量估算码率。

### 应用流量排行

- 按应用列出本次开机、近 7 天、近 30 天的下行、上行和合计流量；点开条目可以查看详情。
- 排行页沿用与设置页一致的「信号舱」深色界面。顶部常驻搜索框和「本次开机 / 近 7 天 / 近 30 天」时间范围按钮；统计起点、应用数和统计来源放在排序工具条右侧；四格摘要只显示合计、下行、上行和内网 / 公网。
- 应用列表使用紧凑的双行卡片：首行显示图标托盘、应用名和右侧总流量；次行显示包名与内网 / 公网胶囊，右侧补下行、上行明细，常规屏幕可同时看到 4 行以上。点开条目后，详情以同风格的深色玻璃弹窗显示，包含应用图标、名称、包名和「用户应用 / 系统应用」徽标，以及合计大数字和下行 / 上行双统计框；本次开机范围还会显示内网 / 公网拆分，近 7 天和近 30 天只显示总流量提示。
- 搜索框按应用名或包名过滤，不区分大小写。排序栏只保留「名称」「流量」两个按钮：点击未选中的按钮会切换排序项，再次点击当前按钮会切换方向。箭头含义固定不变：名称 ↑ 从 A 到 Z，名称 ↓ 从 Z 到 A；流量 ↑ 大流量在前，流量 ↓ 小流量在前。默认按流量从大到小排序（流量 ↑），并记住上次选择。
- 设置页、排行页和详情弹窗都按 960×540dp 基准画布自适应任意横屏分辨率：根据实际屏幕像素等比换算密度，窗口铺满整屏并隐藏系统栏、适配刘海，多出的宽高由布局自动吸收。不再局限于 1920×1080，也不会出现顶部黑带、底部裁切或高密度屏内容溢出。缩放只作用于设置页和排行页的 Activity，不影响悬浮窗服务使用的系统密度。
- 授权 Shizuku 后，「本次开机」范围会额外显示内网和公网流量：RFC1918 网段、IPv6 ULA、链路本地和回环地址算内网，`100.64.0.0/10` 和其他地址算公网。拆分按 `/proc/net` 中当前活跃的连接条数分摊系统统计的字节数，属于近似值；只覆盖本次开机，「近 7 天」「近 30 天」只显示总流量。没有 Shizuku 时仍可查看总流量。
- 多个应用共用同一个 uid 时，流量无法拆分，会分别显示同一份数值并标注「共用 uid」。

### 设置页与遥控器

- 设置页分四页：权限、布局、样式与画面、更新与关于。顶部常驻两个悬浮窗的总开关。
- 设置页采用 960×540dp 基准画布，按真实屏幕分辨率等比缩放 dp/sp，并铺满整块屏幕。常见电视 UI 和模拟分辨率下，不再出现顶部黑带或底部裁切。
- 方向键移动焦点，OK 确认或切换，返回键回侧栏，数字键 1–4 直接切页。
- 米字键盘下方可以切换控制目标：流量悬浮窗或画面信息悬浮窗。切换后，四角、方向键和 ◎ 都作用于目标窗口。
- 默认排版会先弹出确认框；确认后，两个悬浮窗会按默认合并样式排到右下角：流量悬浮窗在上、画面信息悬浮窗在下，两窗以共同的中心线水平居中对齐。窗口宽度或内容变化时会自动重排，保持居中。

### 后台与更新

- 开机自启：开机后自动恢复上次开启的悬浮窗。
- 无障碍服务有两种用途：在 Android 6.0+ 的小米电视和澎湃 OS 上托管悬浮窗，避免回到桌面后被系统清理；同时提供无障碍守护，在无障碍服务被系统移出启用列表时将其写回。Android 4.0–5.1 系统较旧，不启用这套保活。
- Android 6.0+ 上，通知使用权和本地同步账号用于保活。通知监听服务不读取、不处理通知内容；同步账号只在本地使用，不传输数据。
- 应用内更新读取 GitHub Releases 的最新版本，下载 APK 后校验包名、版本号和签名，再调起系统安装器。Android 9+ 优先使用 PackageInstaller，固件缺少确认页时回退到系统安装器。

## 安装与升级

到本仓库的 Releases 页面下载 `TVOverlay-2.0.1.apk`，拷到电视或盒子安装；也可以用 adb：

```bash
adb connect 电视IP:5555
# 2.0 使用新包名 com.tv.overlay，不会覆盖旧包 com.tvtraffic.overlay，直接安装：
adb install -r TVOverlay-2.0.1.apk
```

> Release 里的 APK 使用 Android 默认 debug 证书签名，适合自行安装；如果要分发给他人或上架应用商店，请用自己的 keystore 重新签名。

系统要求：Android 4.0（API 14）及以上，电视、盒子都能安装。

## 首次使用

电视系统通常没有「显示在其他应用上层」和「使用情况访问」的设置入口，需要用 adb 授权：

```bash
adb shell appops set com.tv.overlay SYSTEM_ALERT_WINDOW allow
adb shell appops set com.tv.overlay GET_USAGE_STATS allow
```

第一条授予悬浮窗权限，第二条授予应用流量统计权限。实时网速使用系统级 TrafficStats，不需要额外权限；缺少第二条权限只会影响应用流量排行。内外网拆分还需要在盒子上安装并授权 Shizuku，不装也能查看总流量。

### 小米电视 / 澎湃 OS

Android 4.0–5.1 系统较旧，不提供小米电视 / 澎湃 OS 保活，授予普通悬浮窗权限即可。设置页不显示无障碍服务和通知使用权卡片，开机自启流程只保留「开机广播 → 拉起服务」，通知监听与同步账号保活也不会运行。

如果在桌面按主页键后悬浮窗消失，可以在系统设置里开启「电视悬浮窗」的无障碍服务。开启后，悬浮窗改由无障碍服务托管，不再依赖普通悬浮窗权限。

Android 13 / 14 侧载安装后，如果无障碍开关呈灰色，需要先允许受限设置：

```bash
adb shell appops set com.tv.overlay ACCESS_RESTRICTED_SETTINGS allow
```

如果已经用 adb 把普通悬浮窗权限设成 `allow`，开启无障碍后仍被系统清理，可以改回默认：

```bash
adb shell appops set com.tv.overlay SYSTEM_ALERT_WINDOW default
```

### 保活

Android 6.0+ 的保活机制会通过通知使用权和本地同步账号拉起被系统清理的服务；取得 `WRITE_SECURE_SETTINGS` 权限后，还会把被移出启用列表的无障碍服务写回。需要时执行：

```bash
adb shell cmd notification allow_listener com.tv.overlay/com.tv.overlay.OverlayNotificationListenerService
adb shell pm grant com.tv.overlay android.permission.WRITE_SECURE_SETTINGS
```

Android 4.0–5.1 不启用小米电视 / 澎湃 OS 保活；Android 6.0 起才提供通知使用权和同步账号保活。

## 权限与隐私

- 流量统计、应用流量排行和画面信息读取都在本机完成，不抓包，也不上传数据。
- 网络访问只用于检查更新和下载新版本 APK。
- 无障碍服务只用于托管悬浮窗和判断窗口状态，不读取窗口文字，不发送按键，也不执行自动化操作。
- 通知监听服务只作为系统重新绑定的入口，不读取通知内容。
- 应用可以列出全部已安装应用，用于显示应用流量排行；应用列表不会上传。

## 兼容性

| 能力 | Android 4.0–5.1 | Android 6.0+ |
|---|---|---|
| 实时速率 | 支持 | 支持 |
| 悬浮窗 | `TYPE_PHONE` | `TYPE_APPLICATION_OVERLAY` 或无障碍悬浮窗 |
| 小米电视 / 澎湃 OS 保活 | 不提供 | 支持 |
| 应用流量排行 | 只能看本次开机以来的数据 | 支持本次开机、近 7 天、近 30 天 |
| 内外网拆分（Shizuku） | 不支持 | 可用 Shizuku 时支持，仅本次开机 |
| 主题 | Holo（4.x） | Material（5.0+） |
| 画面信息（Shizuku） | 不支持 | Android 7.0+ 可用；Android 6.0 不支持 |
| 画面信息（root） | 可用 root 时读取 | 可用 root 时读取 |

Android 6.0 以下没有「使用情况访问」和跨重启流量统计；部分 4.x 设备内核不统计单应用流量，排行会显示 0，实时速率不受影响。

## 已知限制

- 悬浮窗显示在所有窗口之上，部分设备的 DRM 内容会遮住悬浮窗，这是系统限制。
- 实时速率是整机合计，不是单个应用的速率。
- 个别电视的以太网统计没有进入 NetworkStats，应用排行里可能缺项，但实时速率仍然正常。
- 多个应用共用同一个 uid 时，流量无法拆分，会分别显示同一份数值并标注「共用 uid」。
- 内外网拆分按活跃连接条数分摊系统流量。短连接、无连接 UDP，以及悬浮窗服务和排行页都未运行期间产生的流量，可能分错或分不到；不装 Shizuku 时只显示总流量。
- Shizuku 在设备重启后需要重新启动；播放器没有上报码率时，码率显示 `--`。
- 没有 Shizuku 和 root 时，画面信息只显示当前显示输出，不显示真实视频码率和编码参数。
- 2.0 已在小米电视（MiTV-AZFU0，Android 14，1920×1080@320dpi）和三星 SM-F731U（Android 15，1280×720 override 与 1920×1080 横屏）上做过实机验证。1280×720 下，设置页、排行页和详情弹窗按 2/3 像素等比缩放并完整显示；系统密度强制改为 160dpi 时，仍保持同一 960×540dp 自适应画布。4K、其他宽高比和澎湃 OS 电视固件尚未实机逐一验证。

## 工程与编译

```bash
# 需要 JDK 17 和 Android SDK 34
git clone https://github.com/ac523279673/TVOverlay.git
cd TVOverlay
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

核心悬浮窗和流量统计只使用 Android framework。画面信息读取可选接入 Shizuku API（`dev.rikka.shizuku:api` 和 `provider`，只在 Android 7.0+ 加载）；内外网拆分在取得 Shizuku 授权后读取本机 `/proc/net`。`assembleRelease` 需要自行在 `app/build.gradle` 里补上签名配置，仓库不包含签名材料。

## 许可证

项目源码采用 MIT License，见 [LICENSE](LICENSE)。

内置 MiSans 字体由小米发布、可免费商用，但不属于 MIT 许可，不能改编字体或单独转售；仓库内使用的是子集字体，详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 参与

发现 bug 或有功能建议，欢迎提 Issue，尽量附上设备型号、Android 版本和复现步骤。提交 PR 前请确认 `./gradlew assembleDebug` 能通过；如果改了界面，最好附一张截图。
