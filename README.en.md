# TV Overlay

[![Build APK](https://github.com/ac523279673/TVOverlay/actions/workflows/build.yml/badge.svg)](https://github.com/ac523279673/TVOverlay/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/ac523279673/TVOverlay?label=release)](https://github.com/ac523279673/TVOverlay/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-4.0%2B-3ddc84.svg)](https://developer.android.com)

[简体中文](README.md) | **English**

TV Overlay is a floating-window utility for Android TVs and TV boxes. It shows live network speed and the current video's display information at the same time. The two windows are independent: each has its own position, text size, colours and visible fields. It also ranks network usage by app and, with Shizuku, splits current-boot traffic into local network and internet.

The speed window uses only the Android framework and does not need Shizuku or root. The display info window works without either as well, showing the current display output's mode, resolution and refresh rate. Shizuku or root lets it read actual picture parameters, and root adds real bitrate.

Requires Android 4.0 (API 14) or newer. The interface is available in English and Simplified Chinese and follows the system language. The source code is licensed under the MIT License.

### About the name

Version 2.0 uses the name 电视悬浮窗 (TV Overlay). The earlier name was "TV 流量悬浮窗" (TV Traffic Overlay), and the project was formerly called `TvTrafficOverlay`. The GitHub repository has been renamed from `ac523279673/TvTrafficOverlay` to `ac523279673/TVOverlay`. Starting with 2.0, the package name is `com.tv.overlay`, a separate app from the old `com.tvtraffic.overlay`. It does not replace older builds or migrate their settings and permissions, so permissions must be granted again.

## Preview

| Permissions | Layout | Style & info |
|---|---|---|
| ![Permissions](docs/preview_2.0_perms.png) | ![Layout](docs/preview_2.0_layout.png) | ![Style & info](docs/preview_2.0_style.png) |

| Update & about | App usage |
|---|---|
| ![Update & about](docs/preview_2.0_about.png) | ![App usage](docs/preview_2.0_usage.png) |

| Xiaomi TV / HyperOS on a real device (HyperOS 3.0.2.0) |
|---|
| ![Xiaomi TV / HyperOS on a real device](docs/preview_2.0_hyperos.webp) |

## Features

### Speed window

- Shows total upload and download speed and refreshes once per second. Upload is on the left and download on the right; the unit switches automatically between B, KB, MB and GB.
- You can drag it anywhere or snap it to a screen corner. The on-screen direction keypad moves it in steps, and its centre key returns it to the middle of the screen.
- While position lock is on, dragging, arrow keys, corner keys, the centre key and Default layout leave the window where it is.
- The background can be translucent or transparent. Text size, upload colour and download colour are adjustable.

### Display info window

- It has its own window, separate from the speed window. You can drag it independently or move it with the direction keypad; it starts in the bottom-right corner.
- It shows three lines: source, picture mode, resolution and frame rate on line 1; total, video and audio bitrate on line 2; decoder, bit depth and pixel format on line 3.
- Each item has its own switch. "Values only" removes the labels from the bitrate and codec lines, and "Hide empty fields" hides fields that currently have no data.
- Pausing playback leaves the last display info on screen.
- Reading modes:

| Mode | Requirements | What it shows |
|---|---|---|
| Display output | None | Current display output mode, resolution and refresh rate |
| Shizuku system read | Android 7.0+ and Shizuku permission | Actual picture mode, resolution, frame rate and codec info; bitrate only when the player or codec reports it, otherwise `--` |
| Root direct read | Root permission | Reads the same fields as Shizuku, plus real video and audio track bitrates from the current player; total bitrate is the sum of both tracks. For local files, bitrate is file size × 8 ÷ duration |

Android's public APIs expose only the current display output's mode, resolution and refresh rate. Actual picture mode, frame rate and decoder info come from SurfaceFlinger and `media.metrics`, which a normal app cannot read. On Android 7.0+, Shizuku runs those system reads with shell privileges. Shell access still cannot see track bitrates inside the player process, so bitrate shows `--` when the player does not report it. Root can read the player process's media objects directly (for example, Media3/ExoPlayer's `Format`) to get the current video and audio track bitrates; for local files, bitrate is file size × 8 ÷ duration. Neither method operates the UI or reads screen text. When data is unavailable, the app does not use device or app network speed to estimate bitrate.

### App usage ranking

- Shows download, upload and total usage per app for the current boot, the last 7 days and the last 30 days. Select an entry to see details.
- The ranking page uses the same Signal Deck dark theme as Settings. The search box and the "Current boot / Last 7 days / Last 30 days" range buttons stay at the top. The stats start time, app count and source are at the right end of the sort bar. The four-cell summary shows only Total, Download, Upload and LAN / WAN.
- Each app row is a compact two-line card. The first line holds the icon tray, app name and total traffic on the right. The second line holds the package name and LAN / WAN pill side by side, with download and upload details on the right. Four or more rows fit on a standard screen. Selecting an app opens a matching dark glass details dialog with its icon, name, package name, User app / System app badge, a large total figure and Download / Upload stat boxes. The current-boot view also shows the LAN / WAN split; the 7-day and 30-day views note that only total traffic is available.
- The search box filters by app name or package name and ignores case. The sort bar has only two buttons: Name and Traffic. Select the other button to change the sort field, or select the active button again to reverse the order. The arrows always mean: Name ↑ A–Z, Name ↓ Z–A; Traffic ↑ highest first, Traffic ↓ lowest first. The default is highest traffic first (Traffic ↑), and the app remembers the choice.
- Settings, the ranking page and the details dialog share a 960×540dp reference canvas that scales to any landscape resolution. Density is derived from the actual screen pixels, the window fills the screen including system bars and cutout areas, and the layout absorbs any extra width or height. It is no longer tied to 1920×1080, so the top black band, bottom clipping and overflow on high-density screens are gone. Scaling applies only to the Settings and ranking activities; it does not change the system density used by the overlay service.
- With Shizuku permission, the current-boot view also shows local-network and internet traffic. RFC1918 ranges, IPv6 ULA, link-local and loopback addresses count as local; `100.64.0.0/10` and other addresses count as internet. The split is an estimate: the app counts active connections in `/proc/net` and apportions the system's per-UID byte counts by those connection counts. It covers the current boot only; the 7-day and 30-day views show total traffic only. Without Shizuku, total traffic is still available.
- Apps sharing one UID cannot be separated; each shows the same numbers and is marked "Shared UID".

### Settings and remote

- The Settings screen has four pages: Permissions, Layout, Style & info, and Update & about. The two master switches for the overlay windows stay at the top.
- Settings uses the same 960×540dp reference canvas, scales dp/sp from the actual screen resolution and fills the screen. TV UI overrides and emulated resolutions no longer produce a top black band or bottom clipping.
- The D-pad moves focus, OK confirms or toggles, Back returns to the sidebar, and number keys 1–4 switch pages directly.
- The target button below the direction keypad switches control between the speed window and the display info window. Corner keys, arrow keys and the centre key then move the selected window.
- Default layout asks for confirmation first. Once confirmed, it arranges the two windows in the default combined style at the bottom-right: speed window on top, display info below, both centred on a shared vertical centre line. When either window changes width or content, the pair reflows automatically to stay centred.

### Background and updates

- Boot start: overlays that were enabled before shutdown are restored after boot.
- The accessibility service does two things. On Android 6.0+ Xiaomi TVs and HyperOS, it hosts the overlay so the system does not clear it after you return to the home screen. It also writes itself back to the enabled services list if it is removed. Android 4.0–5.1 does not use this keep-alive path.
- On Android 6.0+, notification access and a local sync account help keep the service alive. The notification listener never reads or processes notifications, and the sync account is local only and transfers no data.
- In-app updates read the latest GitHub Release, download the APK, verify its package name, version code and signature, then open the system installer. Android 9+ tries PackageInstaller first and falls back to the system installer when the firmware has no confirmation screen.

## Install and upgrade

Download `TVOverlay-2.0.1.apk` from the Releases page and copy it to the TV or box, or use adb:

```bash
adb connect <TV-IP>:5555
# 2.0 uses the new package name com.tv.overlay and does not replace the old com.tvtraffic.overlay app; install it as a new app:
adb install -r TVOverlay-2.0.1.apk
```

> The APK in Releases is signed with the Android debug certificate and is intended for direct installation. If you plan to distribute it to others or publish it on an app store, sign it with your own keystore.

System requirement: Android 4.0 (API 14) or newer.

## First setup

TV firmware usually has no visible entry for "Display over other apps" or "Usage access", so grant them with adb:

```bash
adb shell appops set com.tv.overlay SYSTEM_ALERT_WINDOW allow
adb shell appops set com.tv.overlay GET_USAGE_STATS allow
```

The first grants overlay permission; the second grants usage access for app traffic statistics. Live speed uses the system TrafficStats API and needs no extra permission. Without usage access, only app usage ranking is affected. The local/internet split in the ranking also needs Shizuku installed and authorised on the box; total traffic works without it.

### Xiaomi TV / HyperOS

Android 4.0–5.1 does not include the Xiaomi TV / HyperOS keep-alive path, so normal overlay permission is enough. The Settings screen hides the accessibility and notification access cards, and auto-start runs only "boot broadcast → start service"; the notification listener and sync-account keep-alive do not run.

If the overlay disappears after you press Home, enable the accessibility service for "TV Overlay" in system settings. The accessibility service then hosts the overlay, so it no longer relies on normal overlay permission.

On Android 13 / 14, the accessibility switch can be greyed out after sideloading. Allow restricted settings first:

```bash
adb shell appops set com.tv.overlay ACCESS_RESTRICTED_SETTINGS allow
```

If normal overlay permission was set to `allow` with adb and the overlay is still cleared after enabling accessibility, set it back to the default:

```bash
adb shell appops set com.tv.overlay SYSTEM_ALERT_WINDOW default
```

### Keeping the service alive

On Android 6.0+, the keep-alive path restarts the service through notification access and a local sync account. When `WRITE_SECURE_SETTINGS` is granted, it also writes a removed accessibility service back to the enabled list:

```bash
adb shell cmd notification allow_listener com.tv.overlay/com.tv.overlay.OverlayNotificationListenerService
adb shell pm grant com.tv.overlay android.permission.WRITE_SECURE_SETTINGS
```

Android 4.0–5.1 does not use the Xiaomi TV / HyperOS keep-alive path; Android 6.0+ adds notification access and sync-account keep-alive.

## Permissions and privacy

- Traffic statistics, app usage ranking and display info reading all happen on the device. The app does not capture packets or upload data.
- Network access is used only to check for updates and download a new APK.
- The accessibility service only hosts the overlay and checks window state. It does not read window text, send key events or automate anything.
- The notification listener is only a rebind entry point and does not read notification content.
- The app can list installed apps to show the traffic ranking; the app list is not uploaded.

## Compatibility

| Feature | Android 4.0–5.1 | Android 6.0+ |
|---|---|---|
| Live speed | Supported | Supported |
| Overlay window | `TYPE_PHONE` | `TYPE_APPLICATION_OVERLAY` or accessibility overlay |
| Xiaomi TV / HyperOS keep-alive | Not provided | Supported |
| App usage ranking | Current boot only | Current boot, last 7 days, last 30 days |
| Local/internet split (Shizuku) | Not supported | Supported with Shizuku, current boot only |
| Theme | Holo (4.x) | Material (5.0+) |
| Display info (Shizuku) | Not supported | Android 7.0+; not available on Android 6.0 |
| Display info (root) | Readable with root | Readable with root |

Android below 6.0 has no usage access and no traffic statistics across reboots. Some 4.x kernels do not report per-app traffic; the ranking shows 0 while live speed still works.

## Known limitations

- The overlay sits above all windows. Some devices hide overlays over DRM content; this is a system limitation.
- Live speed is the whole-device total, not a per-app rate.
- On a few TVs, Ethernet traffic is missing from NetworkStats, so app usage ranking can lack entries while live speed still works.
- Apps sharing one UID cannot be separated; each shows the same numbers and is marked "Shared UID".
- The local/internet split is an estimate based on active connection counts. Traffic from short-lived connections, connectionless UDP, or periods when both the overlay service and the ranking page are stopped may be misattributed or missed. Without Shizuku, only total traffic is shown.
- After a reboot, Shizuku must be started again. Bitrate shows `--` when the player does not report it.
- Without Shizuku or root, display info only shows the current display output, not real video bitrate or codec details.
- 2.0 has been tested on a Xiaomi TV (MiTV-AZFU0, Android 14, 1920×1080@320dpi) and a Samsung SM-F731U (Android 15, 1280×720 override and 1920×1080 landscape). At 1280×720, Settings, the ranking page and the details dialog scale to 2/3 of the 1080p pixel size and remain fully visible. With system density forced to 160dpi, they keep the same 960×540dp adaptive canvas. 4K, other aspect ratios and HyperOS TV firmware have not been tested.

## Build

```bash
# JDK 17 and Android SDK 34 are required
git clone https://github.com/ac523279673/TVOverlay.git
cd TVOverlay
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk
```

The core overlay and traffic code rely only on the Android framework. Display info can optionally use the Shizuku API (`dev.rikka.shizuku:api` and `provider`, loaded only on Android 7.0+), and the local/internet split reads `/proc/net` on the device after Shizuku permission is granted. `assembleRelease` needs your own signing config in `app/build.gradle`; the repository contains no signing material.

## License

The source code is licensed under the MIT License. See [LICENSE](LICENSE).

The bundled MiSans font is published by Xiaomi and free for commercial use, but it is not covered by the MIT License. You may not modify the font or resell it on its own. The repository ships a subset; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Contributing

Bug reports and feature suggestions are welcome in Issues. Please include the device model, Android version and steps to reproduce the problem. Before opening a PR, make sure `./gradlew assembleDebug` passes. If you changed the UI, a screenshot helps.
