package com.apd.mediawidget

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat

/** 「关于」页：Compose 试点页面，内容与旧 XML 版本保持一致。 */
class AboutActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val versionName = appVersionName()
        val versionCode = appVersionCode()
        setContent {
            val useRemoteCompose = remember {
                mutableStateOf(PlaybackSettings.useRemoteCompose(this@AboutActivity))
            }
            MediaWidgetTheme {
                AboutScreen(
                    versionName = versionName,
                    versionCode = versionCode,
                    useRemoteCompose = useRemoteCompose.value,
                    onBack = { finish() },
                    onOpenUrl = { openUrl(it) },
                    onUseRemoteComposeChange = { enabled ->
                        PlaybackSettings.setUseRemoteCompose(applicationContext, enabled)
                        useRemoteCompose.value = enabled
                        Thread { UserVideoWidget.refreshAll(applicationContext) }.start()
                    },
                    onOpenLicense = {
                        openLicense(R.string.license_title_agpl, "licenses/AGPL-3.0.txt")
                    },
                    onOpenThirdParty = {
                        openLicense(
                            R.string.license_title_third_party,
                            "licenses/THIRD-PARTY-NOTICES.txt",
                        )
                    },
                )
            }
        }
    }

    private fun appVersionName(): String =
        packageInfo()?.versionName ?: getString(R.string.config_version).removePrefix("v")

    private fun appVersionCode(): Long =
        packageInfo()?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 0L

    private fun packageInfo(): PackageInfo? = try {
        val pm = packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            pm.getPackageInfo(packageName, 0)
        }
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.about_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openLicense(titleRes: Int, assetPath: String) {
        startActivity(
            Intent(this, LicenseActivity::class.java)
                .putExtra(LicenseActivity.EXTRA_TITLE, getString(titleRes))
                .putExtra(LicenseActivity.EXTRA_ASSET, assetPath),
        )
    }
}

@Composable
private fun AboutScreen(
    versionName: String,
    versionCode: Long,
    useRemoteCompose: Boolean,
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onUseRemoteComposeChange: (Boolean) -> Unit,
    onOpenLicense: () -> Unit,
    onOpenThirdParty: () -> Unit,
) {
    val developerUrl = stringResource(R.string.about_developer_url)
    val repoUrl = stringResource(R.string.about_repo_url)
    val sourceText = stringResource(R.string.about_source_link, versionName)
    val sourceUrl = stringResource(R.string.about_source_url, versionName)
    val versionText = stringResource(R.string.about_version, versionName, versionCode)

    PageScaffold(title = stringResource(R.string.about_title), onBack = onBack) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.mipmap.ic_launcher_foreground),
                    contentDescription = stringResource(R.string.app_name),
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 16.dp),
            ) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = versionText,
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 20.dp),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
            ) {
                SectionLabel(stringResource(R.string.about_render_label))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.about_render_switch),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.about_render_desc),
                            modifier = Modifier.padding(top = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = useRemoteCompose,
                        onCheckedChange = onUseRemoteComposeChange,
                        enabled = Build.VERSION.SDK_INT >= 36,
                        modifier = Modifier.padding(start = 16.dp),
                    )
                }
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
            ) {
                SectionLabel(stringResource(R.string.about_developer_label))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onOpenUrl(developerUrl) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        painter = painterResource(R.drawable.developer_avatar),
                        contentDescription = null,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop,
                    )
                    Text(
                        text = stringResource(R.string.about_developer_value),
                        modifier = Modifier.padding(start = 12.dp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(16.dp))

                SectionLabel(stringResource(R.string.about_repo_label))
                LinkText(
                    text = repoUrl,
                    style = MaterialTheme.typography.bodyLarge,
                    onClick = { onOpenUrl(repoUrl) },
                    modifier = Modifier.padding(top = 4.dp),
                )
                LinkText(
                    text = sourceText,
                    style = MaterialTheme.typography.labelLarge,
                    onClick = { onOpenUrl(sourceUrl) },
                    modifier = Modifier.padding(top = 2.dp),
                )

                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(16.dp))

                SectionLabel(stringResource(R.string.about_license_label))
                Text(
                    text = stringResource(R.string.about_license_value),
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.about_code_copyright),
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.about_legal_notice),
                    modifier = Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.about_license_note),
                    modifier = Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LinkText(
                    text = stringResource(R.string.about_view_license),
                    style = MaterialTheme.typography.labelLarge,
                    onClick = onOpenLicense,
                    modifier = Modifier.padding(top = 8.dp),
                )
                LinkText(
                    text = stringResource(R.string.about_third_party_licenses),
                    style = MaterialTheme.typography.labelLarge,
                    onClick = onOpenThirdParty,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun LinkText(
    text: String,
    style: TextStyle,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = style,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
    )
}
