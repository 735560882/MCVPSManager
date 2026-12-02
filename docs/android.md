# Android 构建和安装

工程需 JDK 17（Gradle 8.9 也支持 JDK 21）、Android SDK 35 和 Build Tools 35.0.0。打开 Android Studio 中的 `android/` 工程并同步 Gradle。命令行设置 `ANDROID_HOME` 或本机 `local.properties` 中的 `sdk.dir` 后执行：

```bash
cd android
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

APK 适用于 Android 8.0 及以上。安装并登录后，在「设置」授予系统通知权限（Android 13+）。前台通过 WebSocket 接收实时数据，后台由 WorkManager 按系统调度检查（最短约 15 分钟，可能延迟或错过瞬时阈值）。API 运行期保留最近 128 个 Minecraft 状态事件，APP 读取最近约 30 分钟的事件。长期实时推送需要独立消息通道。

## Release 签名

1. 使用 Android Studio 的 **Build → Generate Signed Bundle / APK → APK**。
2. 选择模块 `app`，创建或选择自己的发布密钥库。密钥库、密码和备份放在受控位置。
3. 选择 `release` 构建变体并构建。Android Studio 显示输出位置，通常在 `app/build/outputs/apk/release/`。
4. 使用 SDK Build Tools 验证签名，例如 `apksigner verify --verbose --print-certs path/to/app-release.apk`。后续升级沿用同一个应用签名密钥。由 Debug 转 Release 时，若签名不同，需要先卸载原应用，原本机配置也会清除。

命令行可执行 `./gradlew :app:assembleRelease` 生成 unsigned APK，再用 SDK 的 `zipalign` 和 `apksigner` 签名。让签名工具交互读取口令。Release 与 Debug 均使用 Android 的 TLS 证书校验。
