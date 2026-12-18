package com.apd.mediawidget;

import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** 显示打包在 assets/licenses/ 下的许可证全文。 */
public class LicenseActivity extends AppCompatActivity {

    public static final String EXTRA_TITLE = "license_title";
    public static final String EXTRA_ASSET = "license_asset";

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_license);
        setupInsets();

        findViewById(R.id.license_back).setOnClickListener(v -> finish());

        CharSequence title = getIntent().getCharSequenceExtra(EXTRA_TITLE);
        if (title != null) {
            ((TextView) findViewById(R.id.license_title)).setText(title);
        }

        TextView content = findViewById(R.id.license_content);
        String asset = getIntent().getStringExtra(EXTRA_ASSET);
        if (asset == null) {
            content.setText(R.string.license_load_failed);
            return;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                getAssets().open(asset), StandardCharsets.UTF_8))) {
            StringBuilder text = new StringBuilder();
            char[] buffer = new char[8192];
            int read;
            while ((read = reader.read(buffer)) != -1) {
                text.append(buffer, 0, read);
            }
            content.setText(text);
        } catch (IOException e) {
            content.setText(R.string.license_load_failed);
        }
    }

    /** 与关于页一致：内容延伸到手势条下方，只在滚动内容末尾给导航栏留位置。 */
    private void setupInsets() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        Window window = getWindow();
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setNavigationBarContrastEnforced(false);
            window.setStatusBarContrastEnforced(false);
        }

        View root = findViewById(R.id.license_root);
        View header = findViewById(R.id.license_header);
        View content = findViewById(R.id.license_content);
        final int padStart = header.getPaddingStart();
        final int padTop = header.getPaddingTop();
        final int padEnd = header.getPaddingEnd();
        final int padBottom = header.getPaddingBottom();
        final int contentPadBottom = content.getPaddingBottom();

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
            int top = Math.max(bars.top, cut.top);
            int bottom = Math.max(bars.bottom, cut.bottom);
            header.setPaddingRelative(padStart, padTop + top, padEnd, padBottom);
            content.setPadding(content.getPaddingLeft(), content.getPaddingTop(),
                    content.getPaddingRight(), contentPadBottom + bottom);
            return insets;
        });

        boolean night = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), root);
        if (controller != null) {
            controller.setAppearanceLightStatusBars(!night);
            controller.setAppearanceLightNavigationBars(!night);
        }
    }
}
