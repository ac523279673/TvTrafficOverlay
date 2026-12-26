package com.tv.overlay;

import android.annotation.TargetApi;
import android.content.ComponentName;
import android.content.Context;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;

import java.util.List;

/**
 * Android 5.0+：从正在播放的 MediaSession 读取播放器主动上报的画面信息。
 *
 * 字段放在 MediaSession.setExtras(Bundle) 或 PlaybackState extras 中（键名见 PlayerInfo）。
 * 必须有「通知使用权」（OverlayNotificationListenerService 已启用）才能读取活跃会话；
 * 没有权限或没有正在播放的会话时返回 null，由调用方回退到 HDMI 输出信息。
 */
@TargetApi(Build.VERSION_CODES.LOLLIPOP)
final class PlayerInfoProbe21 {

    private PlayerInfoProbe21() {
    }

    static PlayerInfo.Result read(Context ctx) {
        try {
            MediaSessionManager msm = (MediaSessionManager) ctx.getApplicationContext()
                    .getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return null;
            ComponentName listener = new ComponentName(
                    ctx.getApplicationContext(), OverlayNotificationListenerService.class);
            List<MediaController> controllers = msm.getActiveSessions(listener);
            if (controllers == null || controllers.isEmpty()) return null;

            PlayerInfo.Result buffering = null;
            for (MediaController c : controllers) {
                if (c == null) continue;
                try {
                    PlaybackState ps = c.getPlaybackState();
                    if (ps == null) continue;
                    int state = ps.getState();
                    if (state != PlaybackState.STATE_PLAYING
                            && state != PlaybackState.STATE_BUFFERING) {
                        continue;
                    }
                    Bundle stateExtras = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1
                            ? Api22.playbackExtras(ps) : null;
                    Bundle extras = merge(stateExtras, c.getExtras());
                    if (extras == null) continue;
                    if (!PlayerInfo.readPlaying(extras, true)) continue;
                    PlayerInfo.Result r = PlayerInfo.parse(extras);
                    if (r == null || !r.hasSpec()) continue;
                    if (state == PlaybackState.STATE_PLAYING) return r;
                    if (buffering == null) buffering = r;
                } catch (Throwable ignored) {
                }
            }
            return buffering;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bundle merge(Bundle stateExtras, Bundle sessionExtras) {
        if (stateExtras == null) return sessionExtras;
        if (sessionExtras == null) return stateExtras;
        Bundle b = new Bundle(stateExtras);
        b.putAll(sessionExtras);
        return b;
    }

    /** PlaybackState.getExtras 是 Android 5.1（API 22）才有的，5.0 只读会话级 extras。 */
    @TargetApi(Build.VERSION_CODES.LOLLIPOP_MR1)
    private static final class Api22 {
        static Bundle playbackExtras(PlaybackState ps) {
            return ps.getExtras();
        }
    }
}