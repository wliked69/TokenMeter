# TokenMeter Android

应用包名为 `dev.tokenmeter.app`，当前发行版 1.1.1 使用版本码 4。发布包下载见[项目首页](../README.md)，操作说明见[安卓使用说明](../安卓使用说明.md)。

## 构建

在 Android Studio 打开此目录。工程使用 Android SDK 36、Android Gradle Plugin 8.13.2、Gradle 8.13、Kotlin 2.1.20 和 Jetpack Compose。构建机使用 Android Studio 自带的 JBR 21。命令行构建前请配置 JAVA_HOME 和 ANDROID_HOME。

```powershell
.\gradlew.bat testDebugUnitTest lintRelease assembleRelease
```

调试包的应用 ID 带 `.debug` 后缀，能与正式版共存。发行构建会生成 `app/build/outputs/apk/release/app-release-unsigned.apk`。在这台电脑的同一 Windows 账户中用 PowerShell 7 运行 `.\sign-release.ps1` 可生成、验证发布签名和检查 ZIP 对齐。默认输出文件位于同一目录，名称为 `TokenMeter-Android.apk`。

签名脚本使用 Windows 当前用户保护的口令。首次执行时会生成本机专用的签名，保存在用户目录的 `AppData\Local\TokenMeter\Signing`。请妥善保留此目录，不要放入源码、安装包或分享压缩包。换账户或换机器时，不能指望复制 DPAPI 文件即可解密。需要持续覆盖安装时须沿用同一签名。

## 代码与测试

- `core/Config.kt` 处理四种接口的地址、鉴权头、请求体和参数校验。
- `core/Client.kt` 用 OkHttp 发送请求，禁止自动重定向，取消操作会终止对应的网络调用。离线演示使用本地事件。
- `core/Decoder.kt` 按 SSE 事件边界解析流，处理同批到达、空事件、推理、用量、结束和网络断流。
- `core/Meter.kt` 使用单调时钟计时，计算每次和每轮指标。导出采用 UTF-8 BOM，字段与 Windows 版对应。
- `core/Session.kt` 管理并发调度、最近 300 条结果和停止操作。Activity 通过 ViewModel 保留旋转前的会话。
- `RateTest.kt` 与 Windows 的 `tests/CoreChecks.cs` 对照验证分批、推理用量、估算、集中返回和 CSV。命令行的 `testDebugUnitTest` 也会运行 `ProtocolTest.kt`、`EffortTest.kt` 和 `NetworkTest.kt`，不依赖真实服务或密钥。
- `qa/effort_check.py` 在专用模拟器上检查请求的默认推理强度、输出上限、空回复提示和手动再次测速。
- `qa/burst_check.py` 在专用模拟器上用本机模拟接口重放长时间等待后分两批送达的情况，并检查主卡标题和历史记录。
- `qa/` 下的脚本供本机隔离模拟器回归使用。默认目标为名为 TokenMeter14 的测试 AVD，测试时会刷新该实例的界面状态、旋转方向、显示大小和测试记录。不要改成个人手机。脚本不需要真实 API Key。

本工程不含服务器端组件，不会读取 Windows 版的密钥或测试记录。
