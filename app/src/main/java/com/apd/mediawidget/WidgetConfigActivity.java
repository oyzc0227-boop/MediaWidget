package com.apd.mediawidget;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.View;
import android.view.Surface;
import android.view.TextureView;
import android.view.Window;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.loadingindicator.LoadingIndicator;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.slider.RangeSlider;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 「我的视频」widget 的配置页。
 *
 * 两个入口：
 *   1. 添加 widget 时由系统自动拉起（android:configure）
 *   2. 点击桌面 widget 打开，用来重新选片 / 调整截取片段
 *
 * 选片用系统照片选择器（API 33+ 的 ACTION_PICK_IMAGES），低版本退到 SAF 的
 * ACTION_OPEN_DOCUMENT，两种方式都不需要任何存储权限。
 *
 * 截取片段用 Material RangeSlider 双滑块：左拇指=起点、右拇指=终点，
 * 中间即循环片段，拖动时长度连续变化（0.5 秒步进，最短 0.5 秒、最长 8 秒）。
 */
public class WidgetConfigActivity extends AppCompatActivity {

    private static final int REQ_PICK_VIDEO = 1001;
    // 旋转屏幕会重建 Activity，选片状态得自己存，否则横屏后预览/取景全没了
    private static final String STATE_URI = "state_uri";
    private static final String STATE_START = "state_start";
    private static final String STATE_SEGMENT = "state_segment";
    private static final String STATE_CROP_X = "state_crop_x";
    private static final String STATE_CROP_Y = "state_crop_y";
    private static final String STATE_CROP_SCALE = "state_crop_scale";
    /** 滑块步进（秒）。0.5 秒既够细又不会让拖动过于敏感 */
    private static final float STEP_SECONDS = 0.5f;
    /** 一次最多截取的秒数（与 FrameExtractor.MAX_SEGMENT_MS 对齐） */
    private static final float MAX_SEG_SECONDS = FrameExtractor.MAX_SEGMENT_MS / 1000f;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private int widgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
    /** 这枚 widget 的输出画布：4x2 是 2:1，2x2 是 1:1，见 resolveCanvasSize() */
    private int canvasW = FrameExtractor.CANVAS_W;
    private int canvasH = FrameExtractor.CANVAS_H;
    /** 取景中心（0~1，0.5 居中）：视频比例和画布不一致时，由它决定保留哪一段 */
    private float cropX = 0.5f;
    private float cropY = 0.5f;
    /** 取景框大小（0.25~1，1 = 画面内能放下的最大框） */
    private float cropScale = 1f;

    // ---- 裁切画幅 ----
    private MaterialCardView cropCard;
    private FrameLayout cropCanvas;
    private ImageView cropImage;
    private CropOverlayView cropOverlay;
    /** 裁切用的静止画面（单帧），用完即回收 */
    private Bitmap cropBitmap;
    /** 取帧请求序号：切片段时快速滑动，只让最后一次生效 */
    private int cropFrameSeq;
    /** 拖动滑块时防抖取帧，避免每动一下就解一次码 */
    private final Runnable cropFrameReload = this::loadCropFrame;

    private TextView status;
    private LinearProgressIndicator progress;
    private LoadingIndicator loading;
    private MaterialButton pickButton;
    private MaterialCardView startCard;
    private RangeSlider rangeSlider;
    private TextView rangeValue;
    private MaterialButton generateButton;

    // ---- 顶部标题：展开态大字 ↔ 收起态小字 ----
    /** 展开态标题行（大标题 + 版本号），位于返回键下方，随内容一起滚走 */
    private View heroRow;
    /** 收起态小标题，固定在返回键右侧 */
    private TextView topbarTitle;
    /**
     * 小标题淡入相对大标题淡出的慢速倍数。
     * 大标题淡出距离 = 它滑出视口所需的滚动距离；小标题按这个倍数慢慢升起，
     * 数值越大交接越缓。1.8 是手调出来的观感值。
     */
    private static final float TOPBAR_FADE_SCALE = 1.8f;

    // ---- 截取预览 ----
    private MaterialCardView previewCard;
    private FrameLayout previewFrame;
    private TextureView previewTexture;
    /** 预览用 MediaPlayer（TextureView 不含播放器，得自己管） */
    private MediaPlayer previewPlayer;
    private Surface previewSurface;
    private boolean previewSurfaceReady;
    /** surface 就绪前先记下要播的 URI */
    private Uri previewPendingUri;
    private MaterialButton previewToggle;
    private TextView previewLabel;
    /** 预览播放状态 */
    private boolean previewPlaying;
    private boolean previewReady;
    /** 已经准备过的 URI，避免重复 setVideoURI 触发重新解析 */
    private Uri previewPreparedUri;
    private int previewStartMs;
    private int previewEndMs;
    private FrameExtractor.VideoInfo previewInfo;
    /** seek 后短暂屏蔽循环判定，避免刚跳转就被判定为越界 */
    private long seekGuardUntil;
    private final Handler previewHandler = new Handler(Looper.getMainLooper());
    private final Runnable previewTick = new Runnable() {
        @Override
        public void run() {
            if (!previewPlaying || previewPlayer == null) {
                return;
            }
            if (android.os.SystemClock.uptimeMillis() > seekGuardUntil) {
                int pos;
                try {
                    pos = previewPlayer.getCurrentPosition();
                } catch (Throwable t) {
                    // 播放器已释放或尚未就绪，停止轮询即可
                    previewPlaying = false;
                    return;
                }
                if (pos >= previewEndMs) {
                    seekGuardUntil = android.os.SystemClock.uptimeMillis() + 300;
                    previewPlayer.seekTo(previewStartMs);
                }
            }
            previewHandler.postDelayed(this, 80);
        }
    };
    private final Runnable pendingPreviewSeek = new Runnable() {
        @Override
        public void run() {
            if (previewPlayer != null && previewReady) {
                seekGuardUntil = android.os.SystemClock.uptimeMillis() + 350;
                previewPlayer.seekTo(previewStartMs);
            }
        }
    };

    /** 当前选中（或从上次配置恢复）的视频。 */
    private Uri pickedUri;
    private int pickedDurationMs;
    private boolean generating;
    /** 选择序号：恢复/重新选片并发时，只让最后一次生效。 */
    private int pickSeq;
    /** 程序化改值时的重入保护。 */
    private boolean adjusting;
    /** 上一次的双拇指位置，用来判断这次是哪个拇指在被拖动。 */
    private float lastStart = -1f;
    private float lastEnd = -1f;
    /** 视频太短（<1 秒）时退化为整段，不显示双滑块。 */
    private boolean wholeMode;
    private int wholeSegmentMs;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_config);
        setupHeader();

        // 由系统作为 configure Activity 拉起时，必须回传 RESULT_OK，否则 widget 不会被添加
        setResult(RESULT_CANCELED);

        Intent intent = getIntent();
        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID);
        status = findViewById(R.id.config_status);
        progress = findViewById(R.id.config_progress);
        loading = findViewById(R.id.config_loading);
        pickButton = findViewById(R.id.config_pick);
        startCard = findViewById(R.id.config_start_card);
        rangeSlider = findViewById(R.id.config_start_slider);
        rangeValue = findViewById(R.id.config_start_value);
        generateButton = findViewById(R.id.config_generate);
        cropCard = findViewById(R.id.config_crop_card);
        cropCanvas = findViewById(R.id.config_crop_canvas);
        cropImage = findViewById(R.id.config_crop_image);
        cropOverlay = findViewById(R.id.config_crop_overlay);
        previewCard = findViewById(R.id.config_preview_card);
        previewFrame = findViewById(R.id.config_preview_frame);
        previewTexture = findViewById(R.id.config_preview_texture);
        previewToggle = findViewById(R.id.config_preview_toggle);
        previewLabel = findViewById(R.id.config_preview_label);
        previewToggle.setOnClickListener(v -> {
            if (previewPlaying) {
                stopPreview();
            } else {
                startPreview();
            }
        });
        // 裁切画幅：拖框改取景（位置 + 大小），实时同步到预览
        cropOverlay.setListener((cx, cy, size) -> {
            cropX = cx;
            cropY = cy;
            cropScale = size;
            applyPreviewGeometry();
        });
        findViewById(R.id.config_crop_reset).setOnClickListener(v -> {
            cropX = 0.5f;
            cropY = 0.5f;
            cropScale = 1f;
            cropOverlay.setCrop(cropX, cropY, cropScale);
            applyPreviewGeometry();
        });
        // 宽度变化（首次布局 / 旋转）后重新摆框
        cropCanvas.addOnLayoutChangeListener((v, left, top, right, bottom,
                                              oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left > 0 && right - left != oldRight - oldLeft) {
                applyCropGeometry();
            }
        });
        // TextureView 的 surface 就绪后才能挂给 MediaPlayer
        previewTexture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                previewSurface = new Surface(st);
                previewSurfaceReady = true;
                if (previewPendingUri != null) {
                    preparePlayer(previewPendingUri);
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
                applyPreviewGeometry();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                releasePlayer();
                if (previewSurface != null) {
                    previewSurface.release();
                    previewSurface = null;
                }
                previewSurfaceReady = false;
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) {
            }
        });
        if (previewTexture.isAvailable()) {
            previewSurface = new Surface(previewTexture.getSurfaceTexture());
            previewSurfaceReady = true;
        }
        // 宽度确定（或旋转变化）后重新计算预览几何；只改高度不会触发死循环
        previewFrame.addOnLayoutChangeListener((v, left, top, right, bottom,
                                                oldLeft, oldTop, oldRight, oldBottom) -> {
            int now = right - left;
            if (now > 0 && now != oldRight - oldLeft) {
                applyPreviewGeometry();
            }
        });
        findViewById(R.id.config_back).setOnClickListener(v -> finish());
        findViewById(R.id.config_about).setOnClickListener(
                v -> startActivity(new Intent(this, AboutActivity.class)));

        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            status.setText(R.string.config_no_widget);
            pickButton.setEnabled(false);
            generateButton.setEnabled(false);
            return;
        }

        resolveCanvasSize();
        cropX = WidgetStateStore.cropX(this, widgetId);
        cropY = WidgetStateStore.cropY(this, widgetId);
        cropScale = WidgetStateStore.cropScale(this, widgetId);
        ((TextView) findViewById(R.id.config_version)).setText(getString(R.string.config_version));

        // 升级自 v4.0 时，把旧的全局配置迁到按实例存储
        WidgetStateStore.migrateLegacyIfNeeded(this);

        rangeSlider.setStepSize(STEP_SECONDS);
        // 注意：setMinSeparation(float) 用的是 dp，按数值取最小间隔要用 Value 版本
        rangeSlider.setMinSeparationValue(STEP_SECONDS);
        rangeSlider.addOnChangeListener((slider, value, fromUser) -> onRangeChanged());

        pickButton.setOnClickListener(v -> openPicker());
        generateButton.setOnClickListener(v -> {
            if (pickedUri == null) {
                status.setText(R.string.config_empty);
                return;
            }
            startGenerate(pickedUri, rangeStartMs(), rangeDurationMs());
        });

        // 旋转重建：优先恢复本次会话选中的片子和取景，而不是上次生成时的配置
        if (savedInstanceState != null && savedInstanceState.getString(STATE_URI) != null) {
            cropX = savedInstanceState.getFloat(STATE_CROP_X, cropX);
            cropY = savedInstanceState.getFloat(STATE_CROP_Y, cropY);
            cropScale = savedInstanceState.getFloat(STATE_CROP_SCALE, cropScale);
            restorePicked(Uri.parse(savedInstanceState.getString(STATE_URI)),
                    savedInstanceState.getInt(STATE_START, 0),
                    savedInstanceState.getInt(STATE_SEGMENT,
                            FrameExtractor.DEFAULT_SEGMENT_MS));
            return;
        }

        if (WidgetStateStore.hasContent(this, widgetId)) {
            status.setText(getString(R.string.config_current_ok,
                    WidgetStateStore.sourceDesc(this, widgetId)));
            pickButton.setText(R.string.config_repick);
            restoreExistingSource();
        } else {
            status.setText(R.string.config_empty);
        }
    }

    /**
     * 决定这枚 widget 的输出画布。
     *
     * 2x2 → 1:1（600×600）；4x2 → 2:1（1200×600）。
     * 先看用户拉伸后的实际尺寸（getAppWidgetOptions），拿不到再退回 provider
     * 声明的 minWidth/minHeight——配置流程里 options 常常还是 0。
     */
    private void resolveCanvasSize() {
        int w = 0;
        int h = 0;
        try {
            android.os.Bundle opts = AppWidgetManager.getInstance(this)
                    .getAppWidgetOptions(widgetId);
            w = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH);
            h = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT);
        } catch (Throwable ignored) {
            // 某些 launcher 不给 options，走 provider 声明
        }
        if (w <= 0 || h <= 0) {
            try {
                android.appwidget.AppWidgetProviderInfo info = AppWidgetManager
                        .getInstance(this).getAppWidgetInfo(widgetId);
                if (info != null) {
                    w = info.minWidth;
                    h = info.minHeight;
                }
            } catch (Throwable ignored) {
                // 保持默认 4x2
            }
        }
        // 宽高比小于 1.5 就当作方形（2x2）；4x2 是 2.27 左右
        if (w > 0 && h > 0 && (float) w / h < 1.5f) {
            canvasW = FrameExtractor.SQUARE_W;
            canvasH = FrameExtractor.SQUARE_H;
        }
    }

    /**
     * 固定头部：系统栏内边距 + 标题的滚动交叉淡入。
     *
     * 内边距是必须的——targetSdk 37 在 Android 15+ 会强制 edge-to-edge，
     * 不自己处理的话返回键会被状态栏压住（v5.1 里就是这个观感）。
     * 这里统一 setDecorFitsSystemWindows(false)，让新旧系统行为一致，
     * 由我们自己把内容让出状态栏 / 导航栏高度。
     */
    private void setupHeader() {
        View root = findViewById(R.id.config_root);
        View header = findViewById(R.id.config_header);
        View scroll = findViewById(R.id.config_scroll);
        View content = findViewById(R.id.config_content);
        heroRow = findViewById(R.id.config_title_row);
        topbarTitle = findViewById(R.id.config_topbar_title);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);

        final int padStart = header.getPaddingStart();
        final int padTop = header.getPaddingTop();
        final int padEnd = header.getPaddingEnd();
        final int padBottom = header.getPaddingBottom();
        final int contentPadBottom = content.getPaddingBottom();
        // 手势条那一片要「沉浸」：根布局不再让出导航栏，交给内容末尾的 padding 处理，
        // 这样滚动时内容能一直画到手势条底下
        Window window = getWindow();
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // 关掉系统的导航栏 / 状态栏「对比度遮罩」，否则透明背景上还会盖一层灰
            window.setNavigationBarContrastEnforced(false);
            window.setStatusBarContrastEnforced(false);
        }
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
            int top = Math.max(bars.top, cut.top);
            int bottom = Math.max(bars.bottom, cut.bottom);
            // 返回键再往下让 8dp，避免贴着状态栏
            header.setPaddingRelative(padStart, padTop + top, padEnd, padBottom);
            v.setPadding(0, 0, 0, 0);
            // 只在内容末尾补导航栏高度：滚到底时最后一行不会压在手势条上，
            // 中间的滚动过程则可以透到手势条下面
            content.setPadding(content.getPaddingLeft(), content.getPaddingTop(),
                    content.getPaddingRight(), contentPadBottom + bottom);
            return insets;
        });

        // 状态栏 / 导航栏图标明暗跟随主题，避免浅色底上出现白图标
        boolean night = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), root);
        if (controller != null) {
            controller.setAppearanceLightStatusBars(!night);
            controller.setAppearanceLightNavigationBars(!night);
        }

        scroll.setOnScrollChangeListener((v, sx, sy, oldSx, oldSy) -> updateHeader(sy));
        // 首帧布局完成后再对齐一次，避免残留上一次的 alpha
        scroll.post(() -> updateHeader(scroll.getScrollY()));
    }

    /**
     * 大标题随内容滑出视口时淡出，同时头部小标题淡入。
     *
     * 大标题的淡出距离取标题行底边：那正好是它完全滑出视口所需的滚动距离，
     * 所以「淡到 0」和「看不见」同时发生，不会留下空白；
     * 小标题则按 {@link #TOPBAR_FADE_SCALE} 倍的滚动距离慢慢淡入，
     * 让交接比 1:1 更缓一些。
     */
    private void updateHeader(int scrollY) {
        if (heroRow == null || topbarTitle == null) {
            return;
        }
        int distance = heroRow.getBottom();
        if (distance <= 0) {
            return;
        }
        float out = smoothstep(scrollY / (float) distance);
        float in = smoothstep(scrollY / (distance * TOPBAR_FADE_SCALE));
        heroRow.setAlpha(1f - out);
        topbarTitle.setAlpha(in);
    }

    /** 0~1 归一化后做 smoothstep，两端更平缓。 */
    private static float smoothstep(float raw) {
        float f = Math.min(1f, Math.max(0f, raw));
        return f * f * (3f - 2f * f);
    }

    /**
     * 后台探测时长，回到主线程后交给 applyPicked()。
     *
     * 恢复上次配置、旋转重建、刚选完视频三条路走的是同一套流程，
     * 以前这里有三份几乎逐行相同的拷贝，只有「读不到时长」时的兜底不同。
     *
     * @param onNoDuration 探测不到时长时的兜底（可为 null）
     */
    private void probeThenApply(final Uri uri, final int startMs, final int segmentMs,
                                @Nullable final Runnable onNoDuration) {
        final int seq = ++pickSeq;
        executor.execute(() -> {
            FrameExtractor.VideoInfo info = FrameExtractor.probeInfo(this, uri);
            int duration = info.durationMs;
            main.post(() -> {
                if (isFinishing() || isDestroyed() || seq != pickSeq) {
                    return;
                }
                previewInfo = info;
                if (duration > 0) {
                    applyPicked(uri, duration, startMs, segmentMs);
                } else if (onNoDuration != null) {
                    onNoDuration.run();
                }
            });
        });
    }

    /** 按给定参数恢复预览（旋转重建时用）。 */
    private void restorePicked(final Uri uri, final int startMs, final int segmentMs) {
        probeThenApply(uri, startMs, segmentMs,
                () -> status.setText(getString(R.string.config_current_stale,
                        buildSourceDesc(uri))));
    }

    /**
     * 重新打开配置页时，把上次用的视频和片段范围恢复出来，
     * 这样不重新选片也能微调。读不到（权限已失效）就静默放弃。
     */
    private void restoreExistingSource() {
        String uriStr = WidgetStateStore.sourceUri(this, widgetId);
        if (uriStr == null) {
            return;
        }
        final Uri uri = Uri.parse(uriStr);
        final String desc = WidgetStateStore.sourceDesc(this, widgetId);
        probeThenApply(uri,
                WidgetStateStore.startMs(this, widgetId),
                WidgetStateStore.durationMs(this, widgetId),
                () -> status.setText(getString(R.string.config_current_stale, desc)));
    }

    private void openPicker() {
        try {
            Intent pick;
            if (Build.VERSION.SDK_INT >= 33) {
                pick = new Intent(MediaStore.ACTION_PICK_IMAGES);
                pick.setType("video/*");
            } else {
                pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                pick.setType("video/*");
            }
            startActivityForResult(pick, REQ_PICK_VIDEO);
        } catch (Throwable t) {
            Toast.makeText(this, R.string.config_no_picker, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_VIDEO || resultCode != Activity.RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        try {
            // 选择器给的读权限只在本次会话有效，这里立即消费掉
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable ignored) {
            // SAF 才有持久授权，照片选择器不支持，忽略即可
        }

        final String desc = buildSourceDesc(uri);
        // 换了视频，旧的取景位置没有意义，回到居中 + 最大框
        cropX = 0.5f;
        cropY = 0.5f;
        cropScale = 1f;
        status.setText(getString(R.string.config_picked, desc));
        // 新视频从默认片段开始（前 2 秒）
        probeThenApply(uri, 0, FrameExtractor.DEFAULT_SEGMENT_MS, () -> {
            // 读不到时长：仍然允许从头生成
            pickedUri = uri;
            pickedDurationMs = 0;
            wholeMode = true;
            wholeSegmentMs = FrameExtractor.DEFAULT_SEGMENT_MS;
            startCard.setVisibility(View.VISIBLE);
            rangeSlider.setVisibility(View.GONE);
            rangeValue.setText("");
            generateButton.setEnabled(true);
            status.setText(getString(R.string.config_picked_nodur, desc));
        });
    }

    /**
     * 视频就绪：按视频总长配置双滑块的取值范围，并恢复上次的片段。
     *
     * @param totalDurationMs 视频总时长
     * @param startMs         上次的起点
     * @param segmentMs       上次的片段长度
     */
    private void applyPicked(Uri uri, int totalDurationMs, int startMs, int segmentMs) {
        pickedUri = uri;
        pickedDurationMs = totalDurationMs;

        startCard.setVisibility(View.VISIBLE);

        // 太短的视频没有可拖空间，直接整段生成
        if (totalDurationMs < 1000) {
            wholeMode = true;
            wholeSegmentMs = Math.max(FrameExtractor.MIN_SEGMENT_MS, totalDurationMs);
            rangeSlider.setVisibility(View.GONE);
            rangeValue.setText(getString(R.string.config_start_whole,
                    formatTime(totalDurationMs)));
            generateButton.setEnabled(true);
            pickButton.setText(R.string.config_repick);
            status.setText(getString(R.string.config_picked, buildSourceDesc(uri)));
            preparePreview(uri, 0, wholeSegmentMs);
            return;
        }

        wholeMode = false;
        rangeSlider.setVisibility(View.VISIBLE);

        final float totalSec = totalDurationMs / 1000f;
        final float minSeg = FrameExtractor.MIN_SEGMENT_MS / 1000f;

        // 滑块上界 = 视频总长向下对齐到步进，保证片尾也能选到
        float upper = (float) (Math.floor(totalSec / STEP_SECONDS) * STEP_SECONDS);
        if (upper < STEP_SECONDS) {
            upper = STEP_SECONDS;
        }

        // 先复位到安全值再改范围，避免旧值越界触发异常
        adjusting = true;
        rangeSlider.setValues(0f, Math.min(STEP_SECONDS, rangeSlider.getValueTo()));
        rangeSlider.setValueFrom(0f);
        rangeSlider.setValueTo(upper);

        float start = clamp(startMs / 1000f, 0f, upper);
        float seg = clamp(segmentMs / 1000f, minSeg, Math.min(MAX_SEG_SECONDS, upper));
        if (start + seg > upper) {
            start = Math.max(0f, upper - seg);
        }
        start = round(start);
        float end = round(Math.min(upper, start + seg));
        if (end - start < STEP_SECONDS) {
            end = Math.min(upper, start + STEP_SECONDS);
            if (end - start < STEP_SECONDS) {
                start = Math.max(0f, end - STEP_SECONDS);
            }
        }
        rangeSlider.setValues(start, end);
        adjusting = false;

        lastStart = start;
        lastEnd = end;
        updateRangeLabel();
        generateButton.setEnabled(true);
        pickButton.setText(R.string.config_repick);
        status.setText(getString(R.string.config_picked, buildSourceDesc(uri)));

        // 预览：换视频时才重新加载，改范围只做 seek
        preparePreview(uri, startMs, (int) ((end - start) * 1000f));
    }

    // ---- 截取预览 ----

    /**
     * 准备预览播放器。同一个 URI 不重复 setVideoURI（会触发一次完整解析）。
     */
    private void preparePreview(Uri uri, int startMs, int segmentMs) {
        previewCard.setVisibility(View.VISIBLE);
        cropCard.setVisibility(View.VISIBLE);
        previewStartMs = startMs;
        previewEndMs = startMs + Math.max(FrameExtractor.MIN_SEGMENT_MS, segmentMs);
        updatePreviewLabel();

        if (!uri.equals(previewPreparedUri)) {
            previewPreparedUri = uri;
            previewReady = false;
            previewPlaying = false;
            previewToggle.setEnabled(true);
            previewToggle.setIconResource(android.R.drawable.ic_media_play);
            preparePlayer(uri);
        } else if (previewReady && previewPlaying) {
            schedulePreviewSeek();
        }
        applyPreviewGeometry();
        applyCropGeometry();
        scheduleCropFrameReload();
    }

    /**
     * 用 MediaPlayer + TextureView 播预览。
     *
     * 为什么不用 VideoView：它是 SurfaceView，布局尺寸一旦被撑大（取景放大时）
     * 或做 view 变换，部分机型会画出黑块——这正是拖动取景框时半屏变黑的原因。
     * TextureView 是普通 View，缩放/平移由 view 层处理，安全。
     */
    private void preparePlayer(Uri uri) {
        previewPendingUri = uri;
        if (!previewSurfaceReady || previewSurface == null) {
            return;   // 等 surface 就绪后再来
        }
        releasePlayer();
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setSurface(previewSurface);
            mp.setDataSource(this, uri);
            // widget 本身无声，预览也保持静音，避免误解
            mp.setVolume(0f, 0f);
            mp.setLooping(false);
            mp.setOnPreparedListener(p -> {
                previewReady = true;
                if (previewPlaying) {
                    seekGuardUntil = android.os.SystemClock.uptimeMillis() + 350;
                    try {
                        p.seekTo(previewStartMs);
                        p.start();
                    } catch (Throwable ignored) {
                    }
                    previewHandler.removeCallbacks(previewTick);
                    previewHandler.postDelayed(previewTick, 80);
                }
            });
            mp.setOnErrorListener((p, what, extra) -> {
                previewReady = false;
                previewPlaying = false;
                previewLabel.setText(R.string.config_preview_failed);
                previewToggle.setEnabled(false);
                return true;
            });
            previewPlayer = mp;
            mp.prepareAsync();
        } catch (Throwable t) {
            previewReady = false;
            previewLabel.setText(R.string.config_preview_failed);
            previewToggle.setEnabled(false);
        }
    }

    private void releasePlayer() {
        previewReady = false;
        if (previewPlayer != null) {
            try {
                previewPlayer.reset();
            } catch (Throwable ignored) {
            }
            try {
                previewPlayer.release();
            } catch (Throwable ignored) {
            }
            previewPlayer = null;
        }
    }

    /**
     * 让预览与桌面 widget 的显示效果一致。
     *
     * widget 画布是 1200×600（2:1），生成时用 centerCrop 裁切，所以桌面上
     * 只能看到「按 2:1 从视频中间裁出来的那一块」。预览若按视频原始比例显示，
     * 会和实际效果不一致——用户会以为没被裁。
     *
     * 所以这里：容器固定成 2:1，视频按 cover 撑满容器并居中，超出部分被
     * FrameLayout 裁掉，等价于 widget 的 centerCrop。
     */
    private void applyPreviewGeometry() {
        previewFrame.post(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            int[] box = fitMediaBox(previewFrame);
            if (box == null) {
                return;
            }
            int w = box[0];
            int h = box[1];

            // 视频按 cover 撑满（等价 centerCrop）
            int vw = 16;
            int vh = 9;
            if (previewInfo != null && previewInfo.displayWidth > 0
                    && previewInfo.displayHeight > 0) {
                vw = previewInfo.displayWidth;
                vh = previewInfo.displayHeight;
            }
            float videoAspect = (float) vw / vh;
            float boxAspect = (float) w / h;
            int targetW;
            int targetH;
            if (videoAspect > boxAspect) {
                // 视频更宽：高度贴满，左右溢出被裁
                targetH = h;
                targetW = Math.round(h * videoAspect);
            } else {
                // 视频更高：宽度贴满，上下溢出被裁
                targetW = w;
                targetH = Math.round(w / videoAspect);
            }
            // 布局尺寸只按 cover 算——绝不把视图撑得比容器大；
            // 取景缩放交给 view 的 scale，位置交给 translation。
            ViewGroup.LayoutParams vlp = previewTexture.getLayoutParams();
            if (vlp != null && (vlp.width != targetW || vlp.height != targetH)) {
                vlp.width = targetW;
                vlp.height = targetH;
                previewTexture.setLayoutParams(vlp);
            }
            float s = Math.max(FrameExtractor.MIN_CROP_SCALE, cropScale);
            previewTexture.setScaleX(1f / s);
            previewTexture.setScaleY(1f / s);
            previewTexture.setTranslationX((0.5f - cropX) * targetW / s);
            previewTexture.setTranslationY((0.5f - cropY) * targetH / s);
        });
    }

    /**
     * 按画布比例算出媒体容器的实际尺寸，并写回 LayoutParams。
     *
     * 之前只按容器宽度算高度、再把高度截到上限——横屏时高度上限很小，
     * 2x2 的 1:1 就被压成扁的了。改成「宽度或高度哪个先超就缩哪个」，
     * 比例始终保住，容器再用 layout_gravity=center_horizontal 居中。
     *
     * @return {宽, 高}，宽度还没测量出来时返回 null
     */
    private int[] fitMediaBox(View container) {
        View parent = (View) container.getParent();
        int availW = parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
        if (availW <= 0) {
            availW = container.getWidth();
        }
        if (availW <= 0) {
            return null;
        }
        float density = getResources().getDisplayMetrics().density;
        float aspect = canvasW / (float) canvasH;
        int w = availW;
        int h = Math.round(w / aspect);
        int maxH = maxMediaHeightPx();
        if (h > maxH) {
            h = maxH;
            w = Math.round(h * aspect);
        }
        int minH = (int) (110 * density);
        if (h < minH) {
            h = minH;
            w = Math.round(h * aspect);
        }
        ViewGroup.LayoutParams lp = container.getLayoutParams();
        if (lp != null && (lp.width != w || lp.height != h)) {
            lp.width = w;
            lp.height = h;
            container.setLayoutParams(lp);
        }
        return new int[]{w, h};
    }

    /** 预览/裁切区域的最大高度：横屏时屏幕矮，不能按 340dp 死算。 */
    private int maxMediaHeightPx() {
        float density = getResources().getDisplayMetrics().density;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        return Math.min((int) (340 * density), (int) (screenH * 0.55f));
    }

    private void updatePreviewLabel() {
        if (previewEndMs <= previewStartMs) {
            return;
        }
        float sec = (previewEndMs - previewStartMs) / 1000f;
        if (previewPlaying) {
            previewLabel.setText(getString(R.string.config_preview_range,
                    formatTime(previewStartMs), formatTime(previewEndMs), sec));
        } else {
            previewLabel.setText(getString(R.string.config_preview_paused,
                    formatTime(previewStartMs), formatTime(previewEndMs)));
        }
    }

    private void startPreview() {
        if (previewPlayer == null) {
            return;
        }
        int pos = 0;
        try {
            pos = previewPlayer.getCurrentPosition();
        } catch (Throwable ignored) {
        }
        // 暂停后继续播放：位置还在片段内就接着放，否则回到片段开头
        boolean resume = pos >= previewStartMs && pos < previewEndMs;
        previewPlaying = true;
        previewToggle.setIconResource(android.R.drawable.ic_media_pause);
        previewToggle.setContentDescription(getString(R.string.config_preview_pause));
        if (previewReady) {
            seekGuardUntil = android.os.SystemClock.uptimeMillis() + 350;
            previewPlayer.seekTo(resume ? pos : previewStartMs);
            previewPlayer.start();
            previewHandler.removeCallbacks(previewTick);
            previewHandler.postDelayed(previewTick, 80);
        }
        // 未完成 prepared 时，onPrepared 里会接着启动
        updatePreviewLabel();
    }

    private void stopPreview() {
        previewPlaying = false;
        previewHandler.removeCallbacks(previewTick);
        previewHandler.removeCallbacks(pendingPreviewSeek);
        if (previewPlayer != null) {
            try {
                previewPlayer.pause();
            } catch (Throwable ignored) {
            }
        }
        if (previewToggle != null) {
            previewToggle.setIconResource(android.R.drawable.ic_media_play);
            previewToggle.setContentDescription(getString(R.string.config_preview_play));
        }
        updatePreviewLabel();
    }

    /** 拖动滑块后延迟 seek，避免拖动过程中频繁跳转卡顿。 */
    private void schedulePreviewSeek() {
        previewHandler.removeCallbacks(pendingPreviewSeek);
        previewHandler.postDelayed(pendingPreviewSeek, 220);
    }

    /** 拖动时限制片段最大长度（RangeSlider 只能限制最小间隔，最大间隔要自己做）。 */
    private void onRangeChanged() {
        if (adjusting) {
            return;
        }
        List<Float> vals = rangeSlider.getValues();
        if (vals.size() < 2) {
            return;
        }
        float s = vals.get(0);
        float e = vals.get(1);

        if (e - s > MAX_SEG_SECONDS + 1e-3f) {
            // 判断哪只拇指在动：变化更大的那只就是被拖动的
            boolean startMoved = lastStart >= 0
                    && Math.abs(s - lastStart) > Math.abs(e - lastEnd);
            if (startMoved) {
                s = round(e - MAX_SEG_SECONDS);
            } else {
                e = round(s + MAX_SEG_SECONDS);
            }
            s = clamp(s, 0f, rangeSlider.getValueTo());
            e = clamp(e, 0f, rangeSlider.getValueTo());
            adjusting = true;
            rangeSlider.setValues(s, e);
            adjusting = false;
            vals = rangeSlider.getValues();
            s = vals.get(0);
            e = vals.get(1);
        }

        lastStart = s;
        lastEnd = e;
        updateRangeLabel();
    }

    private static float round(float seconds) {
        return Math.round(seconds / STEP_SECONDS) * STEP_SECONDS;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void updateRangeLabel() {
        if (pickedUri == null || rangeSlider.getVisibility() != View.VISIBLE) {
            return;
        }
        List<Float> v = rangeSlider.getValues();
        if (v.size() < 2) {
            return;
        }
        float start = v.get(0);
        float end = v.get(1);
        float seg = Math.max(0f, end - start);
        int frames = Math.max(1, (int) (seg * FrameExtractor.FPS));
        rangeValue.setText(getString(R.string.config_range_value,
                formatTime((int) (start * 1000)),
                formatTime((int) (end * 1000)),
                seg, frames));

        // 同步预览的循环区间；播放中则延迟跳转到新起点
        previewStartMs = (int) (start * 1000);
        previewEndMs = (int) (end * 1000);
        if (previewCard.getVisibility() == View.VISIBLE) {
            updatePreviewLabel();
            if (previewPlaying) {
                schedulePreviewSeek();
            }
        }
        // 裁切卡片显示的是「片段起点」那一帧，起点变了要跟着换
        scheduleCropFrameReload();
    }

    private void scheduleCropFrameReload() {
        main.removeCallbacks(cropFrameReload);
        main.postDelayed(cropFrameReload, 250);
    }

    /** 取片段起点附近的静帧，作为裁切底图。 */
    private void loadCropFrame() {
        if (pickedUri == null || cropCard.getVisibility() != View.VISIBLE) {
            return;
        }
        final Uri uri = pickedUri;
        final int timeMs = previewStartMs;
        final int seq = ++cropFrameSeq;
        executor.execute(() -> {
            Bitmap bmp = FrameExtractor.grabFrame(this, uri, timeMs * 1000L, 720);
            main.post(() -> {
                if (isFinishing() || isDestroyed() || seq != cropFrameSeq) {
                    if (bmp != null) {
                        bmp.recycle();
                    }
                    return;
                }
                if (cropBitmap != null && cropBitmap != bmp) {
                    cropBitmap.recycle();
                }
                cropBitmap = bmp;
                cropImage.setImageBitmap(bmp);
                applyCropGeometry();
            });
        });
    }

    /**
     * 裁切画布尺寸 = 画布比例；图片按 fitCenter 完整显示，框叠在这块显示区域上。
     */
    private void applyCropGeometry() {
        cropCanvas.post(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            int[] box = fitMediaBox(cropCanvas);
            if (box == null || cropBitmap == null) {
                return;
            }
            int w = box[0];
            int h = box[1];
            // 图片 fitCenter 后的实际显示矩形
            float bw = cropBitmap.getWidth();
            float bh = cropBitmap.getHeight();
            float k = Math.min(w / bw, h / bh);
            float dw = bw * k;
            float dh = bh * k;
            float left = (w - dw) / 2f;
            float top = (h - dh) / 2f;
            cropOverlay.setAspect(canvasW / (float) canvasH);
            cropOverlay.setVideoRect(new android.graphics.RectF(left, top,
                    left + dw, top + dh));
            cropOverlay.setCrop(cropX, cropY, cropScale);
        });
    }

    /** 当前滑块对应的起点毫秒数。 */
    private int rangeStartMs() {
        if (wholeMode || pickedUri == null || rangeSlider.getVisibility() != View.VISIBLE) {
            return 0;
        }
        List<Float> v = rangeSlider.getValues();
        return v.isEmpty() ? 0 : Math.round(v.get(0) * 1000f);
    }

    /** 当前滑块对应的片段长度毫秒数。 */
    private int rangeDurationMs() {
        if (wholeMode) {
            return wholeSegmentMs;
        }
        if (pickedUri == null || rangeSlider.getVisibility() != View.VISIBLE) {
            return FrameExtractor.DEFAULT_SEGMENT_MS;
        }
        List<Float> v = rangeSlider.getValues();
        if (v.size() < 2) {
            return FrameExtractor.DEFAULT_SEGMENT_MS;
        }
        int d = Math.round((v.get(1) - v.get(0)) * 1000f);
        return Math.max(FrameExtractor.MIN_SEGMENT_MS,
                Math.min(FrameExtractor.MAX_SEGMENT_MS, d));
    }

    /**
     * 生成期间的界面状态集中在一处：转圈替按钮、禁用交互；
     * 传 false 时全部还原。以前开始/成功/失败三处各写一遍，容易漏项。
     */
    private void setGeneratingUi(boolean running) {
        generating = running;
        progress.setVisibility(running ? View.VISIBLE : View.GONE);
        loading.setVisibility(running ? View.VISIBLE : View.GONE);
        pickButton.setVisibility(running ? View.GONE : View.VISIBLE);
        pickButton.setEnabled(!running);
        generateButton.setEnabled(!running);
        rangeSlider.setEnabled(!running);
        previewToggle.setEnabled(!running);
    }

    private void startGenerate(Uri uri, int startMs, int segmentMs) {
        if (generating) {
            return;
        }
        // 再兜一次底，防止起点 + 片段超过视频尾部
        if (pickedDurationMs > 0 && startMs + segmentMs > pickedDurationMs) {
            startMs = Math.max(0, pickedDurationMs - segmentMs);
        }
        startMs = Math.max(0, startMs);

        // 生成期间释放解码器，避免预览播放与抽帧同时占用硬件解码单元
        stopPreview();
        setGeneratingUi(true);
        progress.setProgress(0);
        status.setText(R.string.config_generating);

        final int id = widgetId;
        final String desc = buildSourceDesc(uri);
        final String uriStr = uri.toString();
        final int start = startMs;
        final int segment = segmentMs;
        executor.execute(() -> {
            File old = WidgetStateStore.file(this, id);
            File out = WidgetStateStore.newTargetFile(this, id);
            File tmp = new File(out.getAbsolutePath() + ".tmp");
            try {
                FrameExtractor.Result result = FrameExtractor.generate(
                        this, uri, tmp, start, segment, canvasW, canvasH,
                        cropX, cropY, cropScale,
                        (done, total) -> main.post(() -> {
                            progress.setMax(total);
                            progress.setProgress(done);
                            status.setText(getString(R.string.config_progress, done, total));
                        }));

                //noinspection ResultOfMethodCallIgnored
                out.delete();
                if (!tmp.renameTo(out)) {
                    throw new java.io.IOException("无法写入输出文件");
                }

                WidgetStateStore.save(this, id, out, desc, start, segment, uriStr,
                        cropX, cropY, cropScale);
                // 新文件已就位，删掉上一份，避免 filesDir 越积越多
                if (old != null && !old.equals(out) && old.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                }
                // 只刷新被修改的这个实例，其他实例保持不动
                UserVideoWidget.refreshOne(this, id);

                main.post(() -> {
                    setGeneratingUi(false);
                    status.setText(getString(R.string.config_done,
                            result.frames, out.length() / 1024, result.engine,
                            result.elapsedMs / 1000f));
                    // configure 入口必须回传成功
                    Intent ret = new Intent();
                    ret.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
                    setResult(RESULT_OK, ret);
                    // 配置流程需要在结束时回传结果，这里给用户 1 秒看结果后自动关闭
                    main.postDelayed(this::finish, 1000);
                });
            } catch (Throwable t) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                main.post(() -> {
                    setGeneratingUi(false);
                    status.setText(getString(R.string.config_failed,
                            t.getClass().getSimpleName() + ": " + t.getMessage()));
                });
            }
        });
    }

    private static String formatTime(int ms) {
        int total = Math.max(0, ms);
        int sec = total / 1000;
        int tenth = (total % 1000) / 100;
        String base = String.format(Locale.getDefault(), "%d:%02d", sec / 60, sec % 60);
        return tenth == 0 ? base : base + "." + tenth;
    }

    /**
     * 展示给用户的视频标识。
     *
     * 照片选择器（ACTION_PICK_IMAGES）给的是
     * content://media/picker/0/.../media/1000000033 这种 provider URI，
     * 系统**故意不暴露**底层文件路径（就算拿到了，scoped storage 下也用不了），
     * 所以「绝对路径」这条在 API 33+ 上基本都是空。
     *
     * 展示优先级：
     *   1. 能还原出绝对路径 → 路径（再补文件大小）
     *   2. 否则用 OpenableColumns.DISPLAY_NAME（文件名）+ 大小
     *   3. 名字只是 media id（`22653.mp4`）→ 明确标成「视频 #22653」，别假装它是文件名
     *   4. 连名字都查不到 → URI 本身，至少不会显示成空白
     */
    private String buildSourceDesc(Uri uri) {
        long size = querySize(uri);
        String path = resolveAbsolutePath(uri);
        if (path != null && !path.isEmpty()) {
            return appendSize(path, size);
        }
        String name = queryColumn(uri, android.provider.OpenableColumns.DISPLAY_NAME);
        if (name == null) {
            // 少数 provider 不给 DISPLAY_NAME，退到 URI 末段
            String last = uri.getLastPathSegment();
            if (last != null) {
                name = Uri.decode(last);
            }
        }
        if (name != null && isBareMediaName(name)) {
            // photo picker 这条路只能拿到 media id（`22653.mp4`），拿不到原始文件名。
            // 与其把它当文件名展示，不如直说是编号。
            return appendSize("视频 #" + stripExtension(name), size);
        }
        if (name != null) {
            return appendSize(name, size);
        }
        return uri.toString();
    }

    /** `22653.mp4` / `22653` 这种纯数字名字：其实是 media id，不是文件名。 */
    private static boolean isBareMediaName(String name) {
        String stem = stripExtension(name);
        if (stem.isEmpty()) {
            return false;
        }
        for (int i = 0; i < stem.length(); i++) {
            if (!Character.isDigit(stem.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String appendSize(String label, long size) {
        return size > 0 ? label + " · " + formatSize(size) : label;
    }

    private static String formatSize(long bytes) {
        if (bytes <= 0) {
            return "";
        }
        double mb = bytes / 1024.0 / 1024.0;
        if (mb >= 1) {
            return String.format(Locale.getDefault(), "%.1f MB", mb);
        }
        return String.format(Locale.getDefault(), "%d KB", Math.max(1, bytes / 1024));
    }

    /** 查一列字符串（OpenableColumns 的 DISPLAY_NAME 等），取不到返回 null。 */
    private String queryColumn(Uri uri, String column) {
        try (android.database.Cursor c = getContentResolver().query(
                uri, new String[]{column}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(column);
                if (idx >= 0 && !c.isNull(idx)) {
                    String v = c.getString(idx);
                    if (v != null && !v.isEmpty()) {
                        return v;
                    }
                }
            }
        } catch (Throwable ignored) {
            // picker / 某些 provider 不支持该列，走下一级降级
        }
        return null;
    }

    /** 文件字节数，未知返回 -1。 */
    private long querySize(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(
                uri, new String[]{android.provider.OpenableColumns.SIZE},
                null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) {
                return c.getLong(0);
            }
        } catch (Throwable ignored) {
            // 同上，未知大小不影响其余信息
        }
        return -1L;
    }

    /** 照片选择器（Photo Picker）给的 provider URI。 */
    private static boolean isPhotoPickerUri(Uri uri) {
        String auth = uri.getAuthority();
        return auth != null && auth.contains("photopicker");
    }

    /**
     * MediaProvider 为 picker / 云端条目生成的合成路径，形如
     * /sdcard/.transforms/synthetic/picker/0/.../media/22653.mp4。
     * 这类路径不是用户的文件，不能拿来展示。
     */
    private static boolean isEmptyOrSynthetic(String path) {
        if (path == null || path.isEmpty()) {
            return true;
        }
        return path.contains("/.transforms/");
    }

    private String resolveAbsolutePath(Uri uri) {
        if (uri == null) {
            return null;
        }
        // 1) 本身就是文件路径
        if ("file".equals(uri.getScheme())) {
            return uri.getPath();
        }
        if (!"content".equals(uri.getScheme())) {
            return null;
        }

        // 2) MediaStore 的 _data 列
        //    注意：picker 的 URI 也能查 _data，但返回的是 MediaProvider 生成的
        //    「合成路径」——/sdcard/.transforms/synthetic/picker/0/.../media/22653.mp4。
        //    那是给框架内部用的中转文件，用户既看不到也用不了，不能当真实路径展示。
        //    所以 picker 直接跳过这一步，其余 provider 也过滤掉 /.transforms/。
        if (!isPhotoPickerUri(uri)) {
            try (android.database.Cursor c = getContentResolver().query(
                    uri, new String[]{"_data"}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex("_data");
                    if (idx >= 0) {
                        String p = c.getString(idx);
                        if (!isEmptyOrSynthetic(p)) {
                            return p;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 3) SAF: content://com.android.externalstorage.documents/document/primary%3ADCIM%2Fxxx.mp4
        String last = uri.getLastPathSegment();
        if (last != null) {
            String decoded = Uri.decode(last);
            int sep = decoded.indexOf(':');
            if (sep > 0 && decoded.contains("/")) {
                String volume = decoded.substring(0, sep);
                String relative = decoded.substring(sep + 1);
                if ("primary".equalsIgnoreCase(volume)) {
                    return "/storage/emulated/0/" + relative;
                }
                return "/storage/" + volume + "/" + relative;
            }
        }
        return null;
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (pickedUri != null) {
            outState.putString(STATE_URI, pickedUri.toString());
            outState.putInt(STATE_START, rangeStartMs());
            outState.putInt(STATE_SEGMENT, rangeDurationMs());
            outState.putFloat(STATE_CROP_X, cropX);
            outState.putFloat(STATE_CROP_Y, cropY);
            outState.putFloat(STATE_CROP_SCALE, cropScale);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        previewHandler.removeCallbacksAndMessages(null);
        releasePlayer();
        if (cropBitmap != null) {
            cropBitmap.recycle();
            cropBitmap = null;
        }
        executor.shutdownNow();
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 离开页面就暂停预览，避免后台继续解码耗电
        stopPreview();
    }
}
