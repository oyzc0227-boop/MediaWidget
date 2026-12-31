package com.apd.mediawidget

import android.annotation.SuppressLint
import android.graphics.Bitmap
import androidx.compose.remote.creation.RemoteComposeWriterAndroid
import androidx.compose.remote.creation.platform.AndroidxRcPlatformServices
import androidx.compose.remote.creation.profile.Profile
import androidx.compose.remote.creation.profile.RemoteComposeWriterFactory
import java.io.ByteArrayOutputStream

/**
 * RemoteCompose profile that stores each frame as lossy WebP instead of PNG.
 * RemoteCompose's player decodes bitmaps with BitmapFactory, so WebP works; it keeps
 * the widget update well under the RemoteViews IPC budget.
 */
@SuppressLint("RestrictedApiAndroidX", "RestrictedApi", "NewApi")
internal object RemoteComposeProfile {
    val profile: Profile by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val platform = object : AndroidxRcPlatformServices() {
            override fun imageToByteArray(image: Any): ByteArray? {
                if (image !is Bitmap) return null
                val out = ByteArrayOutputStream()
                return if (image.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, out)) {
                    out.toByteArray()
                } else {
                    null
                }
            }
        }
        Profile(
            6,
            0,
            platform,
            RemoteComposeWriterFactory { displayInfo, profile, callback ->
                RemoteComposeWriterAndroid(displayInfo, null, profile, callback)
            },
        )
    }
}
