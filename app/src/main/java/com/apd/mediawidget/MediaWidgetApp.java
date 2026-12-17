package com.apd.mediawidget;

import android.app.Application;

import com.google.android.material.color.DynamicColors;

/**
 * 启用 Material You 动态取色（跟随壁纸配色）。
 * 必须在任何 Activity 创建前调用，所以放在 Application.onCreate。
 *
 * 主题是 Material3，DynamicColors 会把 colorPrimary 等角色色
 * 替换成系统从壁纸提取的调色板——这是 M3 Expressive 视觉的一部分。
 */
public class MediaWidgetApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        DynamicColors.applyToActivitiesIfAvailable(this);
    }
}
