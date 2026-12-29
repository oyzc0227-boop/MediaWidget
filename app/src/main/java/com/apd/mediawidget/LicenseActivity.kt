package com.apd.mediawidget

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import java.io.IOException
import java.nio.charset.StandardCharsets

/** 显示打包在 assets/licenses/ 下的许可证全文。 */
class LicenseActivity : ComponentActivity() {

    companion object {
        const val EXTRA_TITLE = "license_title"
        const val EXTRA_ASSET = "license_asset"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val title = intent.getCharSequenceExtra(EXTRA_TITLE)?.toString()
            ?: getString(R.string.license_activity_label)
        val content = loadLicense(intent.getStringExtra(EXTRA_ASSET))
        setContent {
            MediaWidgetTheme {
                LicenseScreen(title = title, content = content, onBack = { finish() })
            }
        }
    }

    private fun loadLicense(assetPath: String?): String {
        if (assetPath == null) {
            return getString(R.string.license_load_failed)
        }
        return try {
            assets.open(assetPath).bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        } catch (e: IOException) {
            getString(R.string.license_load_failed)
        }
    }
}

@Composable
private fun LicenseScreen(
    title: String,
    content: String,
    onBack: () -> Unit,
) {
    PageScaffold(title = title, onBack = onBack) {
        SelectionContainer {
            Text(
                text = content,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                fontFamily = FontFamily.Monospace,
                lineHeight = 20.sp,
                modifier = Modifier,
            )
        }
    }
}
