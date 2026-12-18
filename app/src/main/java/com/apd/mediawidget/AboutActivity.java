package com.apd.mediawidget;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.pm.PackageInfoCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/** 「关于」页：软件名称、版本、开发者、仓库地址和开源协议。 */
public class AboutActivity extends AppCompatActivity {

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_about);
        setupInsets();

        findViewById(R.id.about_back).setOnClickListener(v -> finish());
        findViewById(R.id.about_developer).setOnClickListener(
                v -> openUrl(R.string.about_developer_url));
        findViewById(R.id.about_repo).setOnClickListener(
                v -> openUrl(R.string.about_repo_url));
        findViewById(R.id.about_license_link).setOnClickListener(
                v -> openAsset(R.string.license_title_agpl, "licenses/AGPL-3.0.txt"));
        findViewById(R.id.about_third_party_link).setOnClickListener(
                v -> openAsset(R.string.license_title_third_party,
                        "licenses/THIRD-PARTY-NOTICES.txt"));

        TextView versionView = findViewById(R.id.about_version);
        final String versionName = appVersionName();
        versionView.setText(getString(R.string.about_version, versionName, appVersionCode()));

        TextView sourceView = findViewById(R.id.about_source);
        sourceView.setText(getString(R.string.about_source_link, versionName));
        sourceView.setOnClickListener(
                v -> openUrl(getString(R.string.about_source_url, versionName)));
    }

    private String appVersionName() {
        PackageInfo info = packageInfo();
        return info != null && info.versionName != null
                ? info.versionName
                : getString(R.string.config_version);
    }

    private long appVersionCode() {
        PackageInfo info = packageInfo();
        return info != null ? PackageInfoCompat.getLongVersionCode(info) : 0;
    }

    @Nullable
    private PackageInfo packageInfo() {
        try {
            PackageManager pm = getPackageManager();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return pm.getPackageInfo(getPackageName(), PackageManager.PackageInfoFlags.of(0));
            }
            return pm.getPackageInfo(getPackageName(), 0);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private void openUrl(int stringRes) {
        openUrl(getString(stringRes));
    }

    private void openUrl(String url) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.about_open_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void openAsset(int titleRes, String assetPath) {
        Intent intent = new Intent(this, LicenseActivity.class)
                .putExtra(LicenseActivity.EXTRA_TITLE, getString(titleRes))
                .putExtra(LicenseActivity.EXTRA_ASSET, assetPath);
        startActivity(intent);
    }

    /** 与配置页一致：内容延伸到手势条下方，只在滚动内容末尾给导航栏留位置。 */
    private void setupInsets() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        Window window = getWindow();
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setNavigationBarContrastEnforced(false);
            window.setStatusBarContrastEnforced(false);
        }

        View root = findViewById(R.id.about_root);
        View header = findViewById(R.id.about_header);
        View content = findViewById(R.id.about_content);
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
