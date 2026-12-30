# TokenMeter

在 Windows 和 Android 上测量大模型 API 的首字延迟、生成速度和端到端速度。两端都能直接连接服务商、中转站或自建模型服务，使用相同的测速口径和 CSV 字段。

## 下载

| 平台 | 直接下载 | 含说明和截图的压缩包 | 使用指南 |
| --- | --- | --- | --- |
| Windows 10 / 11 · .NET Framework 4.8+ | [TokenMeter.exe](https://github.com/wliked69/TokenMeter/releases/download/v1.1.1/TokenMeter.exe) | [Windows 1.1.1](https://github.com/wliked69/TokenMeter/releases/download/v1.1.1/TokenMeter-1.1.1-Windows.zip) | [Windows 说明](使用说明.md) |
| Android 8.0 及以上 | [TokenMeter-Android.apk](https://github.com/wliked69/TokenMeter/releases/download/v1.1.1/TokenMeter-Android.apk) | [Android 1.1.1](https://github.com/wliked69/TokenMeter/releases/download/v1.1.1/TokenMeter-1.1.1-Android.zip) | [安卓说明](安卓使用说明.md) |

Windows 版双击运行。安卓版将 APK 传到手机后打开安装。首次使用可以点 **离线演示**，无需密钥，也不会请求外部 API。[查看所有版本及校验文件](https://github.com/wliked69/TokenMeter/releases)

## 自动使用最低推理强度

选好模型后直接点 **开始测速**。Windows 和 Android 都会按模型和接口自动请求已知的最低推理档位，无需勾选或选档。未识别的模型和不支持该参数的协议沿用服务端默认值。记录中的档位表示客户端发出的请求，服务商或中转站实际采用的设置可能不同。

- 在 Google 的 Chat Completions 兼容接口中，`models/gemini-4-hydrogen` 和 `gemini-4-hydrogen` 都可以填写。程序会使用短模型名，并发送 `reasoning_effort: "low"`。Gemini 原生接口会发送 `thinkingLevel: "LOW"`。这个模型不支持关闭推理或选择 `minimal`。[Google 接口说明](https://aistudio.google.com/docs/openai#thinking)
- 已识别的 OpenAI 模型使用各自支持的最低档。Chat Completions 使用 `reasoning_effort`，Responses 使用 `reasoning.effort`。[OpenAI 推理指南](https://developers.openai.com/api/docs/guides/reasoning)
- 收到空回复时，查看记录里的结束原因。`LENGTH` 或 `MAX_TOKENS` 表示达到上限，`CONTENT_FILTER` 或 `SAFETY` 表示内容被拦截。如果接口未给出原因，程序会显示「未提供」。软件不会自动调高上限或为此重发请求。

## 如何比较两个接口

1. 选择 OpenAI 兼容 Chat Completions、OpenAI Responses、Claude Messages 或 Gemini GenerateContent。
2. 填写 Base URL，核对服务地址后输入 API Key。免密服务可留空。点 **获取** 选择模型，或直接填写模型 ID。
3. 固定模型、提示词和输出上限。先把总次数设为 3、并发数设为 1，对每个接口各跑一轮。真实请求可能产生费用。
4. 比较首字延迟、生成速度和接收曲线。要比较多请求吞吐量，可以增加总次数和并发数。总次数 5、并发数 2 表示一共请求 5 次，同时最多运行 2 次。
5. 在记录中查看每次的正文预览、用量和耗时。关闭程序前可导出 CSV，按「模拟」列排除演示数据。

| 指标 | 含义 |
| --- | --- |
| 首字延迟 | 从发起请求到第一个非空正文片段到达的时间，包含排队与推理等待 |
| 生成速度 | 扣除首批正文后，剩余正文 token 数除以首批结束至末段到达的秒数 |
| 端到端速度 | 总输出 token 数除以请求总耗时，可能包含推理 token |
| 接收曲线 | 横轴为经过时间，纵轴为累计收到的正文字符数 |
| 批量统计 | 有效生成速度的平均值、成功请求的首字延迟 P95，以及成功输出总量除以整轮用时得到的吞吐量 |

## 为什么有时只显示端到端速度

例如，客户端在第 35.154 秒收到 750 个字符，随后又收到 961 个字符。接口报告输出 1261 token，整个请求用时 37.06 秒。**端到端速度为 34.0 tok/s**。这两次接收不足以判断模型逐个生成 token 的速度。此时主卡切换到「端到端速度」，「生成速度」显示为「—」，该记录仍参与总吞吐统计。

程序会把每批起点之后 10 毫秒内收到的正文合并。正文不足 4 批、首批结束至末段到达不足 100 毫秒、单批占正文权重至少三分之一、首批用量达到正文总量的三分之一或响应为非流式时，生成速度不参与均值。以上判断依据是客户端的接收时间，服务端、网关和网络缓冲都会影响结果。

首批末段和最终响应都有可用的累计正文计数时，按两次用量之差计算。只有总用量时，按加权字符占比估算首批后的正文量，每个 ASCII 字符权重为 1，其他字符为 4。**≈** 表示估算。1.1.1 的 CSV 保留原有 32 列，在末尾追加「结束原因」和「请求推理强度」。

## 界面预览

以下为本机离线演示。可展开下方的回放示例查看集中返回时的测速界面。

![Windows 版测速面板](离线演示.png)

![Android 版横屏测速面板](安卓横屏.png)

<details>
<summary>查看 Android 竖屏界面</summary>

<img src="安卓离线演示.png" width="360" alt="Android 版竖屏测速面板">

</details>

<details>
<summary>查看 Windows 和 Android 集中返回回放示例</summary>

两端回放使用合成正文和本地模拟数据。安卓端在模拟器上通过回环 HTTP 接口收取数据，实际耗时会有少许波动。

![Windows 分批回放](Windows集中返回.png)

<img src="安卓集中返回.png" width="360" alt="Android 版集中返回结果">

</details>

## 数据与隐私

- API Key 和测试记录只保留在当前会话中。切换域名、端口或协议会清空原地址的密钥。
- 真实测试会把提示词和对应凭据发送到填写的服务。请使用可信地址，避免将密钥写进 URL。
- CSV 保留了服务主机、模型和测试时间，排除了密钥字段、提示词、回答和错误详情。分享前请检查主机与模型名称。

## 从源码构建

**Windows** 使用 C# 和 WPF。在装有 .NET Framework 4.8 的 64 位 Windows 上，从仓库根目录运行以下 PowerShell 命令。生成的 `TokenMeter.exe` 位于仓库根目录。

```powershell
.\build.ps1 -Test
```

**Android** 使用 Kotlin 和 Jetpack Compose。在 Android Studio 中打开 [android](android/)，或先配置 JDK 与 Android SDK 36，再执行以下命令。调试包的应用 ID 带 `.debug` 后缀。发行签名步骤见 [Android 构建说明](android/README.md)。

```powershell
Set-Location android
.\gradlew.bat testDebugUnitTest assembleDebug
```

两端的自动化测试使用本地模拟数据和回环 HTTP 服务，无需真实 API Key。
