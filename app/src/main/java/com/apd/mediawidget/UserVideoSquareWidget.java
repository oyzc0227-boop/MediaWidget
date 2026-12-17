package com.apd.mediawidget;

/**
 * 2x2 版本的「我的视频」widget。
 *
 * 行为与 4x2 完全一致：同一套渲染、存储、URI 授权逻辑，只是
 * {@code widget_user_square_info.xml} 声明的尺寸不同；输出画布由
 * {@link WidgetConfigActivity#resolveCanvasSize()} 按实际宽高比决定（1:1 → 600×600）。
 */
public class UserVideoSquareWidget extends UserVideoWidget {
}
