package com.apd.mediawidget;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/**
 * 每个 widget 实例的配置与生成物管理。
 *
 * 所有键都带 widgetId 后缀 —— 同一个桌面上可以放多个「我的视频」widget，
 * 每个实例各选各的视频、各设各的起始位置，互不影响。
 * 文件放在 filesDir/widgets/user_<id>_<时间戳>.webp，widget 被删除时一并清理。
 */
public final class WidgetStateStore {

    private static final String PREF = "user_widgets";
    private static final String KEY_FILE = "file_";
    private static final String KEY_SOURCE = "source_";
    private static final String KEY_START = "start_";
    private static final String KEY_DURATION = "dur_";
    private static final String KEY_URI = "uri_";
    private static final String KEY_CROP_X = "cropx_";
    private static final String KEY_CROP_Y = "cropy_";
    private static final String KEY_CROP_SCALE = "cropscale_";
    /** v4.0 用的是不带实例后缀的全局键，升级后一次性迁到第一个实例上。 */
    private static final String KEY_MIGRATED = "migrated_per_instance_v42";

    private WidgetStateStore() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 每个实例一份独立的键，避免多实例互相覆盖。 */
    private static String key(String base, int widgetId) {
        return base + widgetId;
    }

    /**
     * 从 v4.0 的全局键（无实例后缀）迁移到按实例存储。
     *
     * v4.0 只有一份「最后生成的视频」，无法区分属于哪个实例；这里把它
     * 兜底挂到桌面上第一个「我的视频」实例上，其余实例重新选片即可。
     * 只执行一次。
     */
    public static void migrateLegacyIfNeeded(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getBoolean(KEY_MIGRATED, false)) {
            return;
        }
        String legacyPath = p.getString(KEY_FILE, null);
        SharedPreferences.Editor e = p.edit().putBoolean(KEY_MIGRATED, true);
        if (legacyPath != null) {
            int[] ids = AppWidgetManager.getInstance(c)
                    .getAppWidgetIds(new ComponentName(c, UserVideoWidget.class));
            if (ids.length > 0) {
                int id = ids[0];
                if (!p.contains(key(KEY_FILE, id))) {
                    e.putString(key(KEY_FILE, id), legacyPath);
                    e.putString(key(KEY_SOURCE, id), p.getString(KEY_SOURCE, ""));
                    e.putInt(key(KEY_START, id), p.getInt(KEY_START, 0));
                    e.putInt(key(KEY_DURATION, id), FrameExtractor.DEFAULT_SEGMENT_MS);
                }
            }
        }
        e.remove(KEY_FILE).remove(KEY_SOURCE).remove(KEY_START).apply();
    }

    public static File widgetDir(Context c) {
        File dir = new File(c.getFilesDir(), "widgets");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /**
     * 每次生成都换一个新文件名。
     *
     * 原因：launcher 的 ImageView.setImageURI() 在 AOSP 里是
     *   if (mResource != 0 || (mUri != uri && ... !uri.equals(mUri)))
     * 也就是 **URI 相同就直接跳过、不重新加载**。
     * 如果一直写同一个路径，重新选片后桌面画面不会更新。
     */
    public static File newTargetFile(Context c, int widgetId) {
        return new File(widgetDir(c),
                "user_" + widgetId + "_" + System.currentTimeMillis() + ".webp");
    }

    public static void save(Context c, int widgetId, File file, String sourceDesc,
                            int startMs, int durationMs, String sourceUri,
                            float cropX, float cropY, float cropScale) {
        prefs(c).edit()
                .putString(key(KEY_FILE, widgetId), file.getAbsolutePath())
                .putString(key(KEY_SOURCE, widgetId), sourceDesc)
                .putInt(key(KEY_START, widgetId), startMs)
                .putInt(key(KEY_DURATION, widgetId), durationMs)
                .putString(key(KEY_URI, widgetId), sourceUri)
                .putFloat(key(KEY_CROP_X, widgetId), cropX)
                .putFloat(key(KEY_CROP_Y, widgetId), cropY)
                .putFloat(key(KEY_CROP_SCALE, widgetId), cropScale)
                .apply();
    }

    /** 是否有可用的生成物。 */
    public static boolean hasContent(Context c, int widgetId) {
        String path = prefs(c).getString(key(KEY_FILE, widgetId), null);
        if (path == null) {
            return false;
        }
        File f = new File(path);
        return f.exists() && f.length() > 0;
    }

    public static File file(Context c, int widgetId) {
        String path = prefs(c).getString(key(KEY_FILE, widgetId), null);
        return path == null ? null : new File(path);
    }

    public static String sourceDesc(Context c, int widgetId) {
        return prefs(c).getString(key(KEY_SOURCE, widgetId), "");
    }

    public static int startMs(Context c, int widgetId) {
        return prefs(c).getInt(key(KEY_START, widgetId), 0);
    }

    /** 片段长度（毫秒）。v4.2 及更早没有这个键，回退到默认 2 秒。 */
    public static int durationMs(Context c, int widgetId) {
        return prefs(c).getInt(key(KEY_DURATION, widgetId), FrameExtractor.DEFAULT_SEGMENT_MS);
    }

    /** 源视频 URI，用于重新打开配置页时还能继续调整起始位置。 */
    public static String sourceUri(Context c, int widgetId) {
        return prefs(c).getString(key(KEY_URI, widgetId), null);
    }

    /** 取景中心 X（0~1，0.5 = 居中）。老配置没有这个键，按居中处理。 */
    public static float cropX(Context c, int widgetId) {
        return prefs(c).getFloat(key(KEY_CROP_X, widgetId), 0.5f);
    }

    /** 取景中心 Y（0~1，0.5 = 居中）。 */
    public static float cropY(Context c, int widgetId) {
        return prefs(c).getFloat(key(KEY_CROP_Y, widgetId), 0.5f);
    }

    /** 取景框大小（0.25~1，1 = 画面内能放下的最大框）。老配置按 1 处理。 */
    public static float cropScale(Context c, int widgetId) {
        return prefs(c).getFloat(key(KEY_CROP_SCALE, widgetId), 1f);
    }

    public static void clear(Context c, int widgetId) {
        // 先取出文件路径再清 prefs：apply() 会同步更新内存，之后就读不到了
        File f = file(c, widgetId);
        prefs(c).edit()
                .remove(key(KEY_FILE, widgetId))
                .remove(key(KEY_SOURCE, widgetId))
                .remove(key(KEY_START, widgetId))
                .remove(key(KEY_DURATION, widgetId))
                .remove(key(KEY_URI, widgetId))
                .remove(key(KEY_CROP_X, widgetId))
                .remove(key(KEY_CROP_Y, widgetId))
                .remove(key(KEY_CROP_SCALE, widgetId))
                .apply();
        if (f != null && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }
}
