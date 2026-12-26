package com.tv.overlay;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * 版本更新检查：读取 GitHub 仓库的 Latest Release。
 *
 * 仓库：https://github.com/ac523279673/TVOverlay
 * 接口：https://api.github.com/repos/ac523279673/TVOverlay/releases/latest
 *
 * Release 约定：
 *  - tag_name 是版本号，例如 v1.37（去掉前缀 v 即 versionName）；
 *  - 正文里写 versionCode，推荐用 HTML 注释 <!-- versionCode: 42 -->（页面上不显示），
 *    也兼容可见行 versionCode：42；
 *  - 至少上传一个 .apk 附件，多个时优先使用 TVOverlay-*.apk；
 *  - 正文其余内容作为更新说明展示。
 *
 * 只依赖 Android 自带的 org.json 与 HttpURLConnection，不需要 GitHub SDK 或登录 token；
 * 公开仓库匿名调用 GitHub API 有每小时 60 次的限额，足以覆盖 App 的更新检查频率。
 */
public final class UpdateChecker {

    /** GitHub 仓库（owner/name） */
    public static final String REPO = "ac523279673/TVOverlay";
    /** GitHub Releases API 的 latest 接口 */
    public static final String API_URL = "https://api.github.com/repos/" + REPO + "/releases/latest";
    /** 更新通道网页（「打开更新通道」按钮使用） */
    public static final String CHANNEL_URL = "https://github.com/" + REPO + "/releases/latest";

    private static final String UA = "TVOverlay-Android";
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    /** 匹配 versionCode：HTML 注释写法或可见行写法都支持 */
    private static final Pattern VERSION_CODE = Pattern.compile(
            "(?i)<!--\\s*versionCode\\s*[:：]\\s*(\\d+)\\s*-->|versionCode\\s*[:：]\\s*(\\d+)");
    private static final Pattern META_COMMENT = Pattern.compile(
            "(?i)<!--\\s*versionCode\\s*[:：]\\s*\\d+\\s*-->");
    private static final Pattern META_LINE = Pattern.compile(
            "(?im)^\\s*versionCode\\s*[:：]\\s*\\d+\\s*$");
    /** 可选的备用下载地址（例如 GitHub 附件在部分网络下超时时使用的镜像），不要把备用地址当主通道 */
    private static final Pattern APK_MIRROR = Pattern.compile(
            "(?i)<!--\\s*apkMirror\\s*[:：]\\s*(https?://[^\\s>]+)\\s*-->|apkMirror\\s*[:：]\\s*(https?://\\S+)");
    private static final Pattern META_MIRROR = Pattern.compile(
            "(?i)<!--\\s*apkMirror\\s*[:：]\\s*\\S+\\s*-->");
    private static final Pattern META_MIRROR_LINE = Pattern.compile(
            "(?im)^\\s*apkMirror\\s*[:：]\\s*\\S+\\s*$");

    public static final class Info {
        public final int versionCode;
        public final String versionName;
        public final String apkUrl;
        /** GitHub 附件在部分网络下可能超时；Release 里可用 apkMirror 指定备用下载地址，可为 null */
        public final String apkFallbackUrl;
        public final String changelog;

        Info(int versionCode, String versionName, String apkUrl, String apkFallbackUrl,
             String changelog) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.apkUrl = apkUrl;
            this.apkFallbackUrl = apkFallbackUrl;
            this.changelog = changelog;
        }
    }

    public interface Callback {
        /** 失败时 info 为 null，error 为简短原因；回调在主线程 */
        void onResult(Info info, String error);
    }

    private UpdateChecker() {
    }

    public static void check(final Context ctx, final Callback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String json = fetch(API_URL);
                    final Info info = parse(json);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onResult(info, null);
                        }
                    });
                } catch (final Throwable t) {
                    final String msg = t.getMessage() == null
                            ? t.getClass().getSimpleName() : t.getMessage();
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onResult(null, msg);
                        }
                    });
                }
            }
        }, "update-check").start();
    }

    private static String fetch(String urlStr) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            int code = conn.getResponseCode();
            InputStream raw = code == HttpURLConnection.HTTP_OK
                    ? conn.getInputStream() : conn.getErrorStream();
            if (raw == null) throw new IllegalStateException("HTTP " + code);
            String enc = conn.getContentEncoding();
            in = (enc != null && enc.toLowerCase(Locale.US).contains("gzip"))
                    ? new GZIPInputStream(raw) : raw;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_BYTES) throw new IllegalStateException("GitHub Release 响应过大");
                out.write(buf, 0, n);
            }
            String text = new String(out.toByteArray(), "UTF-8");
            if (code != HttpURLConnection.HTTP_OK) {
                String detail = null;
                try {
                    detail = new JSONObject(text).optString("message", "");
                } catch (Throwable ignored) {
                }
                throw new IllegalStateException(detail == null || detail.trim().isEmpty()
                        ? "HTTP " + code : "HTTP " + code + "（" + detail.trim() + "）");
            }
            return text;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (conn != null) conn.disconnect();
        }
    }

    /** 从 GitHub Releases API 的 JSON 解析更新信息（包内可见，方便本地自测） */
    static Info parse(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new IllegalStateException("GitHub Release 返回为空");
        }
        try {
            JSONObject root = new JSONObject(json);
            if (!root.has("tag_name") && root.has("message")) {
                String msg = root.optString("message", "").trim();
                throw new IllegalStateException(msg.isEmpty() ? "GitHub API 返回错误" : msg);
            }
            String tag = root.optString("tag_name", "").trim();
            if (tag.isEmpty()) throw new IllegalStateException("GitHub Release 缺少 tag_name");
            String versionName = tag;
            if (versionName.startsWith("v") || versionName.startsWith("V")) {
                versionName = versionName.substring(1);
            }
            if (versionName.trim().isEmpty()) versionName = tag;

            String body = root.optString("body", "");
            int versionCode = -1;
            Matcher vm = VERSION_CODE.matcher(body);
            if (vm.find()) {
                String digits = vm.group(1) != null ? vm.group(1) : vm.group(2);
                try {
                    versionCode = Integer.parseInt(digits);
                } catch (NumberFormatException ignored) {
                }
            }
            if (versionCode <= 0) {
                throw new IllegalStateException("GitHub Release 缺少 versionCode");
            }

            String apkUrl = null;
            JSONArray assets = root.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) continue;
                    String name = asset.optString("name", "");
                    String lower = name.toLowerCase(Locale.US);
                    if (!lower.endsWith(".apk")) continue;
                    // 独立的旧安卓兼容包不参与自动更新，避免把通用版用户切到兼容包
                    if (lower.contains("android4") || lower.contains("legacy")) continue;
                    String url = asset.optString("browser_download_url", "");
                    if (!(url.startsWith("https://") || url.startsWith("http://"))) continue;
                    boolean preferred = lower.startsWith("tvoverlay-");
                    if (apkUrl == null || preferred) {
                        apkUrl = url;
                        if (preferred) break;
                    }
                }
            }
            if (apkUrl == null) {
                throw new IllegalStateException("GitHub Release 缺少 APK 附件");
            }

            String apkFallbackUrl = null;
            Matcher fm = APK_MIRROR.matcher(body);
            if (fm.find()) {
                apkFallbackUrl = fm.group(1) != null ? fm.group(1) : fm.group(2);
                if (apkFallbackUrl != null) apkFallbackUrl = apkFallbackUrl.trim();
            }

            String changelog = META_COMMENT.matcher(body).replaceAll("");
            changelog = META_MIRROR.matcher(changelog).replaceAll("");
            changelog = META_MIRROR_LINE.matcher(changelog).replaceAll("");
            changelog = META_LINE.matcher(changelog).replaceAll("");
            changelog = changelog.replaceAll("(?m)\\n{3,}", "\n\n").trim();
            return new Info(versionCode, versionName, apkUrl, apkFallbackUrl, changelog);
        } catch (JSONException e) {
            throw new IllegalStateException("GitHub Release JSON 解析失败");
        }
    }
}