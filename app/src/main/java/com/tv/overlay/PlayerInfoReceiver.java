package com.tv.overlay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/**
 * 播放器显式广播上报入口。
 *
 * 播放器发送：
 *   Intent(PlayerInfo.ACTION_REPORT).setComponent(new ComponentName(
 *       "com.tv.overlay", "com.tv.overlay.PlayerInfoReceiver"))
 * 并携带 PlayerInfo.EXTRA_* 字段；每 2~5 秒一次心跳，暂停/停止时发送 PLAYING=false
 * 或 ACTION_CLEAR。超过 10 秒无心跳自动回退到 HDMI 输出信息。
 */
public class PlayerInfoReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (context == null || intent == null) return;
            String action = intent.getAction();
            boolean playing;
            PlayerInfo.Result report = null;
            String origin = null;

            if (PlayerInfo.ACTION_CLEAR.equals(action)) {
                playing = false;
                origin = PlayerInfo.originOf(intent.getExtras());
            } else if (PlayerInfo.ACTION_REPORT.equals(action)) {
                Bundle b = intent.getExtras();
                if (b == null) return;
                playing = PlayerInfo.readPlaying(b, true);
                origin = PlayerInfo.originOf(b);
                if (playing) {
                    report = PlayerInfo.parse(b);
                    if (report == null || !report.hasSpec()) return;
                }
            } else {
                return;
            }

            PlayerInfo.saveBroadcastReport(context, playing, report, origin);
            OverlayService.requestSpecsRefresh();
        } catch (Throwable ignored) {
        }
    }
}