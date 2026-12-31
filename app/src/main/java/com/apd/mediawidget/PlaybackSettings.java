package com.apd.mediawidget;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 全局播放器选择。
 *
 * 默认使用旧的动画 WebP 路径：launcher 的 ImageView 可以把文件按 30fps 播成
 * AnimatedImageDrawable，分辨率保持生成时的 4x2 1200x600 / 2x2 600x600。
 * RemoteCompose 作为兼容模式，只在部分桌面不播放动画 WebP 时手动开启。
 *
 * 系统没有提供“桌面是否把 WebP 真正播放起来”的查询接口，所以这里不能做
 * 自动判断；开启后由用户手动切回。
 */
final class PlaybackSettings {

    private static final String PREF = "playback_settings";
    private static final String KEY_REMOTE_COMPOSE = "remote_compose_compat";

    private PlaybackSettings() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static boolean useRemoteCompose(Context context) {
        return prefs(context).getBoolean(KEY_REMOTE_COMPOSE, false);
    }

    static void setUseRemoteCompose(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_REMOTE_COMPOSE, enabled).apply();
    }
}
