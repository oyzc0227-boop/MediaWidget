# MediaWidget

一个 Android 应用：**让桌面小组件（AppWidget）循环播放用户自己选的视频片段**。

Android 的 `RemoteViews` 只接受白名单内的 View，没有 Surface 类，小组件里无法直接解码视频。
所以 MediaWidget 走的是另一条路：**先把片段预编码成动画 WebP，再交给桌面小组件里的 `ImageView` 播放**。
在配置页选视频 → 截取片段 → 裁切画幅 → 生成动画 WebP，桌面小组件就会循环播放。

## 功能

- **两种尺寸**：「我的视频 4x2」（画布 1200×600）和「我的视频 2x2」（画布 600×600），同一视频可分别配置
- **选片预览**：支持系统照片选择器与文件选择器，显示文件名 · 大小
- **截取片段**：双滑块选择起止点，最长 20 秒
- **裁切画幅**：静止画面上覆盖一个与小组件同比例、可拖动可缩放的取景框，框内就是桌面最终显示的内容
- **实时预览**：用 `TextureView + MediaPlayer` 显示裁切后的画面
- **生成动画**：解码 + 编码双线程流水线，生成时显示转圈
- **响应式布局**：横屏自动变成左右两栏，转屏不丢当前选中的视频
- **沉浸式 UI**：edge-to-edge、透明手势条，标题随滚动从大变小
- **小组件渲染**：默认使用动画 WebP（30fps、原画质）；若桌面不播放 WebP 动画，可在「关于」页开启 RemoteCompose 兼容模式
- **精简发布包**：原生库按 ABI、图标按 dpi、语言资源只保留中文/英文；minSdk 29 / targetSdk 37
- **中英文界面**：界面文案支持中文和英文，跟随系统语言切换
- **关于页面**：显示软件名称、版本、开发者（GitHub 头像与主页链接）、仓库地址和开源协议
- **界面技术栈**：配置页保持 Java + XML；关于页和许可证页使用 Kotlin + Jetpack Compose

## 构建

需要 JDK 21+、Android SDK（compileSdk 为预览版 `Dev`，targetSdk 37）、build-tools `38.0.0-rc2`。

`compileSdkPreview` 会让 AGP 自动给 APK 加 `android:testOnly="true"`，发布的构建必须在
Gradle 属性中设置 `android.injected.testOnly=false`（模板见 `gradle.properties.example`，
CI 也已显式配置）；否则 `adb install` 会报 `INSTALL_FAILED_TEST_ONLY`。

```bash
./gradlew assembleRelease
```

签名配置在 `app/build.gradle.kts` 里通过 `MW_KEYSTORE`、`MW_KEYSTORE_PASSWORD`、
`MW_KEY_ALIAS`、`MW_KEY_PASSWORD` 读取，来源为环境变量或 Gradle 属性
（用户级 `~/.gradle/gradle.properties` 或项目 `gradle.properties`）。
项目内的 `gradle.properties` 不进版本库，模板见 `gradle.properties.example`：

```bash
cp gradle.properties.example gradle.properties   # 填密钥库路径与别名
# 口令放到 ~/.gradle/gradle.properties 或环境变量
```

## 项目结构

```
app/src/main/java/com/apd/mediawidget/
  WidgetConfigActivity.java     配置页（选片、截取、裁切、预览、生成）
  CropOverlayView.java          可拖动缩放的取景框
  FrameExtractor.java           抽帧与片段参数（最长 20 秒）
  SequentialVideoDecoder.java   顺序解码
  AnimatedWebpWriter.java       流式写动画 WebP
  AboutActivity.kt             关于页面（Kotlin + Compose）
  RemoteComposeWidgetHost.kt   RemoteCompose 小组件桥接（API 36+）
  RemoteComposeVideoPlan.kt    RemoteCompose 播放帧计划
  PlaybackSettings.java        渲染方式偏好（WebP 优先 / 兼容模式）
  AnimatedWebpFrames.kt        动画 WebP 帧解析
  LicenseActivity.kt           许可证文本查看页（Kotlin + Compose）
  PageScaffold.kt              Compose 页面骨架
  MediaWidgetTheme.kt          Compose 主题
  WidgetStateStore.java         小组件状态持久化
  UserVideoWidget.java          4x2 小组件
  UserVideoSquareWidget.java    2x2 小组件
  MediaWidgetApp.java           应用入口
  tools/                        构建环境辅助脚本
```

## 小组件渲染

默认走旧的动画 WebP 路径：桌面用 `AnimatedImageDrawable` 播放文件，保留
30fps 和 4x2 1200×600 / 2x2 600×600 的原画质。桌面是否真的播放动画 WebP
无法由 App 查询；如果只显示首帧，可在「关于」页开启 RemoteCompose 兼容模式。

兼容模式在 Android 16+（API 36+）使用 RemoteCompose 在宿主侧播放抽样帧，
目标最高约 20fps；帧数、分辨率和位图内存受限，当前 RemoteCompose 帧尺寸下
1 秒级片段才能保持 20fps，更长片段会按画质优先降低帧率。RemoteCompose 路径
用连续时钟驱动，并把抽样帧拼成一张 sprite sheet 按子矩形绘制。WebP 准备或
授权失败时也会自动尝试 RemoteCompose。

## 版本

当前版本 **v6.25**（versionCode 35），包名 `com.apd.mediawidget`，minSdk 29 / targetSdk 37。

## License

- 图标文件（`app/src/main/res/mipmap*/ic_launcher*.png` 等）与 “A.P.D.,Roscaelifer” 字样归
  **上海米哈游网络科技股份有限公司（miHoYo Co.,Ltd.）** 版权所有，不适用 AGPL。
- 其余原创部分 © 2026 `oyzc0227-boop`，以 **GNU AGPL-3.0-or-later** 开源。
- 第三方组件（AndroidX、Material、Kotlin 等）仍适用各自许可证，清单见
  [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)；Apache-2.0 全文见
  [LICENSES/Apache-2.0.txt](LICENSES/Apache-2.0.txt)。

完整说明见 [NOTICE](NOTICE)，许可证全文见 [LICENSE](LICENSE)。
