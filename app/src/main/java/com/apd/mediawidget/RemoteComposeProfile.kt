package com.apd.mediawidget

import android.annotation.SuppressLint
import androidx.compose.remote.creation.RemoteComposeWriterAndroid
import androidx.compose.remote.creation.platform.AndroidxRcPlatformServices
import androidx.compose.remote.creation.profile.Profile
import androidx.compose.remote.creation.profile.RemoteComposeWriterFactory

/**
 * RemoteCompose profile using the stock PNG image encoding.
 *
 * The embedded WebP experiment was not accepted reliably by the native launcher's
 * RemoteCompose runtime; PNG is the encoding the official widget profile uses.
 * The writer callback is kept so `RemoteModifier.onClick` can open the config page.
 */
@SuppressLint("RestrictedApiAndroidX", "RestrictedApi")
internal object RemoteComposeProfile {
    val profile: Profile by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Profile(
            6,
            0,
            AndroidxRcPlatformServices(),
            RemoteComposeWriterFactory { displayInfo, profile, callback ->
                RemoteComposeWriterAndroid(displayInfo, null, profile, callback)
            },
        )
    }
}
