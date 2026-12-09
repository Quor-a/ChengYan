# android · 宿主关键源码骨架（Kotlin）

> 这些文件是**架构级骨架**：职责、接口、关键调用链、Manifest 与 Gradle 配置都写全了，
> 但不是一个能直接 `./gradlew assembleDebug` 的完整工程。完整落地需要 Android SDK、
> JDK 17、签名配置、真机调试与 `core:model / core:bridge / api / channel` 等模块的实现。
> 设计细节见 `docs/05_Android宿主实现.md`。

## 文件清单

| 文件 | 对应层次 | 关键内容 |
|---|---|---|
| `SeltranBoxAccessibilityService.kt` | L0 通道 | 节点快照 `UiNode`、80ms 去抖、`dispatchGesture`、点击兜底链 |
| `ScriptRuntime.kt` | L3 API Hub | Builder 组装、按 `granted` 动态注入全局对象、`sleep/exit/onExit` 清理契约 |
| `RhinoEngine.kt` | L2 运行时 | 独占 Context、`ClassShutter` 白名单、指令观察器超时、解释模式可中断 |
| `ScriptPackageLoader.kt` | L4/L5 | 解包、路径穿越防护、哈希/签名校验、限额夹取、`PermissionMapper` |
| `ScriptPackBuilder.kt` | L6 分发 | `.sbox` → `assets/project/` → 重打包 → zipalign → apksigner |

## Gradle 模块（settings.gradle.kts）

```kotlin
include(":app", ":core:model", ":core:bridge", ":runtime", ":runtime:rhino",
        ":channel", ":api", ":packager", ":inrt", ":debug-bridge")
```

依赖方向单向：`app → packager/api/runtime/debug-bridge → channel → core`。

主要依赖：`org.mozilla:rhino:1.7.16`、`androidx.lifecycle:lifecycle-service`、
`kotlinx-serialization-json`、`okhttp`、`dev.rikka.shizuku:api`（可选）。
`minSdk 26`，`targetSdk 34+`，JDK 17。

## Manifest 关键片段

```xml
<service android:name=".channel.SeltranBoxAccessibilityService"
         android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"
         android:exported="false">
  <intent-filter><action android:name="android.accessibilityservice.AccessibilityService"/></intent-filter>
  <meta-data android:name="android.accessibilityservice"
             android:resource="@xml/seltranbox_accessibility_config"/>
</service>
<service android:name=".host.ScriptHostService"
         android:foregroundServiceType="specialUse" android:exported="false"/>
```

`res/xml/seltranbox_accessibility_config.xml` 需声明
`canRetrieveWindowContent="true"`、`canPerformGestures="true"`、
`flagRetrieveInteractiveWindows`、`flagReportViewIds`。
无障碍开关只能引导用户在系统设置里打开，不能静默开启。

## 接入顺序（建议）

1. 先用 `runtime/` 原型把脚本包格式、能力、限额、日志、停止语义跑通；
2. 接 `channel`：先 `AccessibilityService`，再 `MediaProjection`（前台服务常驻）；
3. 接 `RhinoEngine` + `ClassShutter`，把 `ApiBridge.call()` 从虚拟设备换成真实通道；
4. 接 `PermissionMapper` 与授权界面（能力声明 ≠ 授权，高危能力默认关闭）；
5. 接 `ScriptHostService`、调度、悬浮窗、PC 调试桥（127.0.0.1 + 配对码）；
6. 最后接 `ScriptPackBuilder` 导出独立 APK；
7. 每一步都用同一个 `hello.sbox` 回归，确保包格式与 API 名不变。

## 骨架中故意留白的点

- `ApiBridge` / `ChannelProvider` / `ScriptHostService` / 各 API 类的完整实现在 `core:bridge`、`api`、`channel` 模块（接口与调用链已在 `docs/05` 给出）。
- 二进制 `AndroidManifest.xml` 的包名/版本改写需 `aapt2` 或 Gradle flavor 完成，`ScriptPackBuilder` 只记录目标值。
- `ScriptRuntime.kt` 里的 `TimerApi` / `ThreadsApi` / `FloatyApi` 是口径占位，实现时接 `EventLoop` 与 `uiHandler`。
- `net.http` / `shell` 默认不授权；真机接入时必须做参数白名单、用户二次确认与审计。
- 非对称签名（Ed25519）需在 `ScriptPackageLoader.verifyIntegrity()` 补公钥校验。

## 合规

无障碍面向辅助与合法自动化；不提供反检测、绕过风控、刷量、群控能力。
用户知情授权、最小权限、可一键停止、日志脱敏、遵守第三方应用条款，详见 `docs/06`。

---

## v1.3 · 补：AI 工具调用（默认全开放）

## v1.3：AI 开放模式对应点

`core/model/Models.kt` 的 `Limits.HARD` 与 `PermissionMapper` 仍是「受限形态」的默认值；真机接 AI 工具层时按 `runtime/openmode.py` 对齐：

- 24 个 capability 默认授予；安装第三方包时才走逐项授权弹窗
- `network.allowHosts` 默认 `["*"]`，`respectRobots=false`，`redactHeaders=false`
- `minDelayMs=0`、`maxRequestsPerRun` 等放大到实用不受限
- `shell.exec` 走 Shizuku/Root 通道；`net.ws` 走 OkHttp WebSocket；`capture.mitm` 在 `VpnCaptureService` 里接本地 CA 证书链（用户必须自装 CA）

对照实现见 `docs/10` 第 7 节。
