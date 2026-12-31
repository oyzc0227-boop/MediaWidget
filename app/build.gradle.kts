plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 签名材料放在项目外，避免误提交。
// 注意：变量名不能与 SigningConfig 自身属性同名，否则块内赋值会自赋值成 null。
//
// 取值顺序：环境变量 > Gradle 属性（项目级 / 用户级 ~/.gradle/gradle.properties）。
// 口令不要写进项目里的 gradle.properties —— 那个文件虽然已进 .gitignore，
// 但环境变量和用户级配置才是"物理上不在仓库里"的。
fun secret(name: String): String? =
    providers.environmentVariable(name)
        .orElse(providers.gradleProperty(name))
        .orNull

val mwKeystore = secret("MW_KEYSTORE")
val mwStorePass = secret("MW_KEYSTORE_PASSWORD") ?: ""
val mwAlias = secret("MW_KEY_ALIAS") ?: ""
val mwKeyPass = secret("MW_KEY_PASSWORD") ?: ""

android {
    namespace = "com.apd.mediawidget"
    compileSdkPreview = "Dev"
    buildToolsVersion = "38.0.0-rc2"

    defaultConfig {
        applicationId = "com.apd.mediawidget"
        minSdk = 29
        targetSdk = 37
        versionCode = 35
        versionName = "6.25"
    }

    androidResources {
        // 依赖库自带很多语言；只保留 App 支持的中文和英文地区资源，避免生成几十个无用语言 split。
        // 依赖库没有裸的 en/zh 资源，必须按实际存在的地区限定符列出；en-XC 是伪语言，不保留。
        localeFilters += listOf(
            "en", "en-rAU", "en-rCA", "en-rGB", "en-rIN",
            "zh-rCN", "zh-rHK", "zh-rTW",
        )
    }

    signingConfigs {
        create("release") {
            val ks = mwKeystore?.let { File(it) }
            if (ks == null || !ks.exists()) {
                throw GradleException("签名库不存在，请检查 MW_KEYSTORE（项目 gradle.properties 或环境变量）")
            }
            if (mwStorePass.isEmpty()) {
                throw GradleException(
                    "缺少 MW_KEYSTORE_PASSWORD：请写进 ~/.gradle/gradle.properties 或设为环境变量")
            }
            storeFile = ks
            storeType = "PKCS12"
            storePassword = mwStorePass
            keyAlias = mwAlias
            keyPassword = mwKeyPass
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.8.0")
    // Material 3 Expressive 组件（LoadingIndicator / RangeSlider / Shape / 弹簧动效）
    implementation("com.google.android.material:material:1.14.0")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.remote:remote-core:1.0.0-alpha21")
    implementation("androidx.compose.remote:remote-creation-core:1.0.0-alpha21")
    implementation("androidx.compose.remote:remote-creation-android:1.0.0-alpha21")
    implementation("androidx.compose.remote:remote-creation-compose:1.0.0-alpha21") {
        exclude(group = "androidx.compose.remote", module = "remote-testing")
        exclude(group = "androidx.compose.remote", module = "remote-creation")
    }
}
