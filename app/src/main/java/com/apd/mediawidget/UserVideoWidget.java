package com.apd.mediawidget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.widget.RemoteViews;

import androidx.core.content.FileProvider;

import java.io.File;
import java.lang.reflect.Method;

/**
 * 「我的视频」widget —— 播放用户自己选的视频。
 *
 * 视频在配置页被抽帧并封装成动画 WebP，落在 filesDir/widgets/user_<id>_<时间戳>.webp，
 * 然后通过 FileProvider + 显式授权交给 launcher，用 setImageViewUri 挂载。
 *
 * 为什么走 URI 而不是资源：运行时生成的图片不是 APK 资源，setImageViewResource
 * 拿不到。P0 已验证 launcher 会把 content:// 的动画 WebP 解码成
 * AnimatedImageDrawable 并自动播放。
 *
 * 多实例：所有状态都按 widgetId 分开存（见 WidgetStateStore），
 * 桌面上放几个实例就各播各的，重新选定某个实例时只下发那一个。
 *
 * 渲染顺序：默认优先旧动画 WebP（30fps、原画质）；桌面不播放 WebP 动画时，
 * 在「关于」页开启 RemoteCompose 兼容模式。RemoteCompose 路径只作为显式
 * 兼容模式或 WebP 准备失败时的回退，不能再自动探测桌面是否真的在播放 WebP。
 */
public class UserVideoWidget extends AppWidgetProvider {

    private static final String TAG = "UserVideoWidget";
    public static final String AUTHORITY = "com.apd.mediawidget.fileprovider";
    public static final String ACTION_REFRESH = "com.apd.mediawidget.REFRESH";
    /** 定向刷新单个实例，避免改 A 时把 B 也重载一遍。 */
    public static final String EXTRA_ONLY_ID = "only_id";

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) {
            render(context, mgr, id);
        }
    }

    @Override
    public void onDeleted(Context context, int[] ids) {
        for (int id : ids) {
            WidgetStateStore.clear(context, id);
        }
    }

    @Override
    public void onRestored(Context context, int[] oldWidgetIds, int[] newWidgetIds) {
        // 备份恢复后实例 ID 会变，把旧实例的配置迁到新 ID 上
        int n = Math.min(oldWidgetIds.length, newWidgetIds.length);
        for (int i = 0; i < n; i++) {
            migrate(context, oldWidgetIds[i], newWidgetIds[i]);
        }
    }

    private static void migrate(Context context, int oldId, int newId) {
        if (oldId == newId) {
            return;
        }
        File f = WidgetStateStore.file(context, oldId);
        if (f == null) {
            return;
        }
        WidgetStateStore.save(context, newId, f,
                WidgetStateStore.sourceDesc(context, oldId),
                WidgetStateStore.startMs(context, oldId),
                WidgetStateStore.durationMs(context, oldId),
                WidgetStateStore.sourceUri(context, oldId),
                WidgetStateStore.cropX(context, oldId),
                WidgetStateStore.cropY(context, oldId),
                WidgetStateStore.cropScale(context, oldId));
        WidgetStateStore.clear(context, oldId);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_SCREEN_ON.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || ACTION_REFRESH.equals(action)) {
            // 重新下发的目的：URI 读取授权不跨进程重启，需要重新 grant 一次
            int only = intent.getIntExtra(EXTRA_ONLY_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID);
            if (only != AppWidgetManager.INVALID_APPWIDGET_ID) {
                refreshOne(context, only);
            } else {
                refreshAll(context);
            }
        }
    }

    /** 4x2 与 2x2 是两个 provider，刷新时必须都覆盖到。 */
    private static final Class<?>[] ALL_PROVIDERS = {
            UserVideoWidget.class, UserVideoSquareWidget.class
    };

    public static void refreshAll(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        for (Class<?> provider : ALL_PROVIDERS) {
            for (int id : mgr.getAppWidgetIds(new ComponentName(context, provider))) {
                render(context, mgr, id);
            }
        }
    }

    public static void refreshOne(Context context, int widgetId) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        for (Class<?> provider : ALL_PROVIDERS) {
            for (int id : mgr.getAppWidgetIds(new ComponentName(context, provider))) {
                if (id == widgetId) {
                    render(context, mgr, id);
                }
            }
        }
    }

    static void render(Context context, AppWidgetManager mgr, int widgetId) {
        // v4.0 → v4.2 的一次性配置迁移（已迁移则立即返回）
        WidgetStateStore.migrateLegacyIfNeeded(context);

        // 兼容模式：Android 17+ 优先使用宿主侧 RemoteCompose；文档构建失败
        // 时仍会回到下面的旧动画 WebP 路径。
        boolean compatMode = PlaybackSettings.useRemoteCompose(context);
        if (compatMode && renderWithRemoteCompose(context, mgr, widgetId)) {
            Log.i(TAG, "widget " + widgetId + " rendered with RemoteCompose (compat mode)");
            return;
        }

        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_user);

        boolean shown = false;
        boolean hasContent = WidgetStateStore.hasContent(context, widgetId);
        if (hasContent) {
            File file = WidgetStateStore.file(context, widgetId);
            if (file != null && file.exists()) {
                try {
                    Uri uri = FileProvider.getUriForFile(context, AUTHORITY, file);
                    grantToLaunchers(context, uri);
                    views.setImageViewUri(R.id.user_image, uri);
                    Log.i(TAG, "widget " + widgetId + " -> " + uri);
                    shown = true;
                } catch (Throwable t) {
                    Log.e(TAG, "render failed", t);
                }
            }
        }

        if (shown) {
            views.setViewVisibility(R.id.user_hint, View.GONE);
            views.setViewVisibility(R.id.user_image, View.VISIBLE);
        } else {
            // 还没配置：显示提示，点按进入配置页
            views.setViewVisibility(R.id.user_hint, View.VISIBLE);
            views.setViewVisibility(R.id.user_image, View.GONE);
        }

        // WebP 准备/授权失败时，RemoteCompose 仍可读取 App 私有文件并直接生成文档；
        // 兼容模式关闭时，这个分支是唯一自动回退入口。桌面把 WebP 静帧显示出来
        // 无法被应用探测，那种情况需要用户手动开启兼容模式。
        if (!shown && hasContent && !compatMode
                && renderWithRemoteCompose(context, mgr, widgetId)) {
            Log.i(TAG, "widget " + widgetId + " rendered with RemoteCompose (fallback)");
            return;
        }

        // 点击进入配置页（重新选片 / 调整起始位置）。
        // 根布局、图片、提示三处都挂上，避免被上层子 View 挡住点击。
        PendingIntent cfg = configIntent(context, widgetId);
        views.setOnClickPendingIntent(R.id.user_root, cfg);
        views.setOnClickPendingIntent(R.id.user_image, cfg);
        views.setOnClickPendingIntent(R.id.user_hint, cfg);
        mgr.updateAppWidget(widgetId, views);
    }

    static PendingIntent configIntent(Context context, int widgetId) {
        Intent intent = new Intent(context, WidgetConfigActivity.class);
        intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
        // widget 点击属于进程外启动，补上任务标志更稳妥
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, widgetId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /**
     * RemoteCompose 相关类由 API 36 才加载，旧系统不解析这条 class 引用。
     * R8 通过 proguard-rules.pro 保留 RemoteComposeWidgetHost.render 方法。
     */
    private static boolean renderWithRemoteCompose(Context context, AppWidgetManager mgr,
                                                    int widgetId) {
        if (Build.VERSION.SDK_INT < 36) {
            return false;
        }
        try {
            Class<?> cls = Class.forName("com.apd.mediawidget.RemoteComposeWidgetHost");
            Method method = cls.getMethod("render", Context.class, AppWidgetManager.class, int.class);
            Object result = method.invoke(null, context, mgr, widgetId);
            return result instanceof Boolean && (Boolean) result;
        } catch (Throwable t) {
            Log.w(TAG, "RemoteCompose bridge failed", t);
            return false;
        }
    }

    static void grantToLaunchers(Context context, Uri uri) {
        Intent probe = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        int granted = 0;
        for (android.content.pm.ResolveInfo ri
                : context.getPackageManager().queryIntentActivities(probe, 0)) {
            try {
                context.grantUriPermission(ri.activityInfo.packageName, uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
                granted++;
                Log.d(TAG, "granted " + uri + " to " + ri.activityInfo.packageName);
            } catch (Throwable t) {
                Log.w(TAG, "grant failed: " + ri.activityInfo.packageName, t);
            }
        }
        if (granted == 0) {
            Log.w(TAG, "no home launcher visible; URI grant not issued");
        }
    }
}
