# Seltran

> 一个住在 Android 设备里的 AI 助手：原生 Kotlin / Jetpack Compose 写成的对话客户端，
> 把模型、终端、系统 shell、内置浏览器、脚本引擎与设备事件全部接进同一套工具调用循环。

**当前版本 v1.0.0**（versionCode 84） · 包名 `com.seltran` · minSdk 26 / targetSdk 34 · ABI `arm64-v8a` · release 签名 `CN=Seltran`

[![Release](https://img.shields.io/badge/release-v1.0.0-8a6a4f)](../../releases/latest)
[![License](https://img.shields.io/badge/license-GPL--3.0--or--later-2f6f4f)](LICENSE)
[![Compose](https://img.shields.io/badge/UI-Jetpack%20Compose-4285f4)](https://developer.android.com/jetpack/compose)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9-7f52ff)](https://kotlinlang.org)

<p align="center">
  <img src="docs/assets/demo.gif" width="300" alt="Seltran 演示：内置浏览器抓页、SeltranShell 查设备、后台虚拟屏刷抖音">
</p>

<p align="center"><sub>24 秒实录 · 内置浏览器抓页 → SeltranShell 查设备与运行状态 → 后台虚拟屏刷抖音并出分析表 → 终端</sub></p>

---

## 目录

- [一、这是什么](#一这是什么)
- [二、安装与升级](#二安装与升级)
- [三、功能全景](#三功能全景)
  - [3.1 对话与模型](#31-对话与模型)
  - [3.2 思考强度引擎](#32-思考强度引擎)
  - [3.3 灵魂、记忆与用户画像](#33-灵魂记忆与用户画像)
  - [3.4 主动能力：人格主动开口 / 事件钩子 / 长任务](#34-主动能力人格主动开口--事件钩子--长任务)
  - [3.5 工具系统](#35-工具系统)
  - [3.6 内置浏览器](#36-内置浏览器)
  - [3.7 终端：Alpine + PRoot + 真 PTY](#37-终端alpine--proot--真-pty)
  - [3.8 SeltranShell 系统命令台](#38-seltranshell-系统命令台)
  - [3.9 脚本匣 SeltranBox](#39-脚本匣-seltranbox)
  - [3.10 工具包 KaleidoBox](#310-工具包-kaleidobox)
  - [3.11 自动化：定时任务与工作流](#311-自动化定时任务与工作流)
  - [3.12 后台虚拟屏](#312-后台虚拟屏)
  - [3.13 网络与外联](#313-网络与外联)
  - [3.14 多媒体、看屏与语音](#314-多媒体看屏与语音)
  - [3.15 文档与工作区](#315-文档与工作区)
- [四、技术架构](#四技术架构)
  - [4.1 分层与模块](#41-分层与模块)
  - [4.2 一次对话的完整链路](#42-一次对话的完整链路)
  - [4.3 进程模型](#43-进程模型)
  - [4.4 数据层](#44-数据层)
  - [4.5 网络层](#45-网络层)
  - [4.6 UI 层](#46-ui-层)
  - [4.7 关键设计决策与踩过的坑](#47-关键设计决策与踩过的坑)
- [五、目录结构](#五目录结构)
- [六、权限清单](#六权限清单)
- [七、构建](#七构建)
- [八、许可证](#八许可证)
- [九、注意与免责](#九注意与免责)

---

## 一、这是什么

Seltran 不是一个"套 WebView 的聊天壳"。它是一个**本地优先**（local-first）的原生 Android 应用：

- **没有我方服务器**。对话、文件、脚本产物、抓包记录全部留在本机应用私有目录；模型请求由客户端直连你自己配置的服务商（DeepSeek / 硅基流动 / 通义千问 / OpenAI / Ollama / 任意 OpenAI 兼容端点）。
- **UI 全部是原生 Compose**。只有一套视觉体系：**浅雾灰单色磨砂玻璃** —— 全屏就是一块近白的雾面（`#ECEDEF`），卡片只比它亮 4~9 个明度，层级靠明度差而不靠描边和阴影；字阶是深墨四档，颜色只留给语义（成功 / 危险 / 警告）。无 H5、无跨端框架、无远程配置下发；也没有第二套配色 —— 系统切深色不跟着变，因为"朦胧"依赖这块浅雾灰的面，换成纯白或纯黑都不成立。
- **模型能真的动这台手机**。终端、shell、无障碍、悬浮窗、浏览器自动化、定时任务、事件监听都作为工具暴露给模型，走同一套 function calling 循环；每一步调用在界面上都可审计（工具名、参数、耗时、结果）。
- **能力全部可拆可关**。工具按"来源"分组授权，用户只勾选这次想让 AI 碰的部分；高权限通道（Shizuku / root / ADB）不授权也能正常聊天。

一句话概括设计取向：**把"AI 能做什么"写成可读的代码，而不是藏在提示词里。**

---

## 二、安装与升级

- **下载**：见 [Releases](../../releases/latest)。APK 文件名带版本与主题，例如 `Seltran-1.0.0.apk`。
- **覆盖升级**：release 签名固定为 `CN=Seltran`（SHA-256 `063b982f…19c7`），**可以直接覆盖安装**，不丢数据、不需要卸载。
- **构建指纹**：包内 `BuildConfig.BUILD_STAMP` 形如 `build-<时间戳> commit-<短哈希>`，与仓库 commit 一一对应 —— GPL 分发义务里的"对应源码"就靠它核对。
- **应用内更新检测**（v1.0.0 起）：「设置 › 关于 Seltran › 检查更新」直接查 GitHub Releases 公开接口，有新版可下载并校验后交给系统安装器。详见 [3.16](#316-应用内更新检测)。
- **首启**：进入后先配一个模型（`设置 › 模型与服务商`），其它权限都可以后面按需再给。普通对话只需要网络；要用 shell / root 级能力才需要配提权通道。

---

## 三、功能全景

### 3.1 对话与模型

| 能力 | 说明 |
|---|---|
| SSE 流式 | 逐 token 渲染；「停止」立即生效，不残留半行状态；失败可一键重发 |
| 多服务商 | 内置预设 + 完全自定义 Base URL / Key / 模型名 / 系统提示词 / 温度 / topP |
| 400 自愈 | 服务商对历史消息或参数挑剔时，自动裁剪后重发一次，而不是把错误直接甩给用户 |
| 上下文管理 | 环形占用表显示窗口余量；临近上限自动压缩（保留结论、丢中间过程）；按 token 估算用量 |
| 富文本 | Markdown、代码高亮、表格、Mermaid、LaTeX 公式、图片与附件预览 |
| A2UI 富卡片 | 模型不只回文字：可返回结构化卡片（列表/表单/按钮），由原生组件渲染 |
| 反问用户 | 模型遇歧义时弹原生选择项（`ask_user`），而不是在正文里写"你要 A 还是 B" |
| 子 Agent | `delegate_task` 派发独立任务给子 Agent，主线程立即返回，不阻塞当前回合 |
| 会话管理 | 多会话、置顶、重命名、删除、导出；空对话欢迎页随机推荐 177 条可执行提示词（13 个分类，每次进入/清空/切换都会重抽） |

### 3.2 思考强度引擎

多数客户端把"思考强度"当成一个开关，Seltran 把它当成**协议翻译问题**：不同服务商对"让模型多想一会儿"的表达方式完全不同。

- **6 种方言**：`reasoning_effort` 字段 / `enable_thinking` 布尔 / `thinking: {type,budget_tokens}` 对象 / Anthropic 风格 / OpenRouter 风格 / 完全自定义 JSON。
- **五档亮度**：`auto` `off` `low` `medium` `high`。`auto` 按模型名与 provider 推断方言。
- **可核对**：改动即时预览**真正会下发的 JSON**；可实测该参数是否被服务商接受；可强制指定方言；可填自定义 JSON 覆盖推断结果。
- 推断逻辑集中在 `data/ReasoningEngine.kt`，UI 只读结果，不在界面里散落 provider 判断。

### 3.3 灵魂、记忆与用户画像

"灵魂"是分层拼装的系统提示词，层级从稳定到易变：

```
身份认知 → 角色设定 → 灵魂动态画像（beliefs / despises / standards）
        → 聊天设定 → 标签 → 语音风格 → 长期记忆 → 本轮技能正文
```

- **动态画像**：`SoulEvolution` 从对话里沉淀 beliefs / despises / standards，**写在注释块里隔离**，绝不覆盖用户手写部分。
- **记忆**：`MemoryBridge` 提供长期记忆读写工具（`memory`），可开关、可检索、可手动清理。
- **用户画像**：独立存储（`UserProfileDialog` 可编辑），不与人设混在一起。
- **灵魂孵化**：`SoulIncubator` 支持从一段描述生成一张可用的人格卡；内置四张默认卡。
- **注入时机**：技能正文只在**发请求那一刻**拼进 prompt，不落库、不上屏；历史消息按结尾定界串精确剥离，避免"技能正文被当成对话内容回灌"。

### 3.4 主动能力：人格主动开口 / 事件钩子 / 长任务

这一组是回答「AI 能不能不只被动等指令」的核心 —— 回答的是"AI 能不能不只被动等指令"。

#### ① 主动发言（`data/Proactive.kt`）

人格自己找你说话。旧实现有四个**结构性**缺陷（没有灵魂卡就放弃、没有会话就放弃、卡片开关默认关、夜间静默 + 20 分钟门槛叠加），导致"开关是开的但永远不响"。现在：

- 卡片默认允许；没有会话时**自建**一条；默认安静门槛降到 12 分钟。
- 三道闸门防止变成骚扰：**许可**（总开关 + 卡片开关）、**时间**（距上次发言 ≥ 门槛 / 不在 23:00–08:00 静默 / 未超每日上限）、**上下文**（有值得说的事才说）。
- `AlarmManager` 每 15 分钟兜底唤醒：进程被系统杀掉后心跳协程会消失（`START_STICKY` 只保证服务重建，不保证协程还在）。
- **判定过程可读**：`recentLog` 记录"为什么没说"，面板直接看，不靠猜。

#### ② 事件钩子（`hooks/`）

规则只有三件事：**什么事件** → **什么条件** → **做什么**。

| 事件 `kind` | 条件 `match` 含义 | 示例 |
|---|---|---|
| `sms` | 关键词，`\|` 分隔，空=全部 | `急\|转账\|验证码` |
| `notification` | 关键词 | `会议\|老板` |
| `location_enter` / `location_exit` | `纬度,经度,半径米` | `31.2304,121.4737,300` |
| `battery_low` | 电量阈值 | `20` |
| `charging` / `unplugged` | 无需条件 | — |
| `network_wifi` / `network_mobile` / `network_offline` | SSID（可空） | `Office-5G` |
| `screen_on` / `screen_off` / `unlock` | 无需条件 | — |
| `time` | `HH:mm` 或 `HH:mm-HH:mm` | `08:00` / `22:30-23:30` |
| `app_foreground` | 包名（可空=任意） | `com.tencent.mm` |

| 动作 `action` | 行为 |
|---|---|
| `speak` | 让人格基于这件事主动说一句（走 `Proactive.speakOnEvent`） |
| `notify` | 直接发通知，`name` 是标题、`payload` 是正文 |
| `prompt` | 把 `payload` 当用户指令交给**后台长任务**执行，不占用界面 |
| `workflow` | 跑一条已有的自动化工作流，`payload` 是工作流 id |

工程细节：

- `NotificationListenerService`（`BIND_NOTIFICATION_LISTENER_SERVICE`）监听通知；`SMS_RECEIVED` 只在 `BROADCAST_SMS` 权限下接收（防伪造广播）；Android 8+ 隐式广播一律**动态注册**。
- 前台应用靠无障碍的 `TYPE_WINDOW_STATE_CHANGED` 推断，不申请 `PACKAGE_USAGE_STATS`。
- 网络状态用 `registerDefaultNetworkCallback`，位置用 `LocationManager` PASSIVE 定位（不额外耗电）。
- 每条规则有 `cooldownMin` 冷却（默认 30 分钟）、`allowQuiet` 是否允许在静默时段触发、`fireCount` / `lastFired` 统计；通知事件环形缓冲 300 条防内存膨胀。
- 规则持久化在 `SharedPreferences`（JSON），`HookEngine` 是唯一执行入口。

#### ③ 长任务自主执行（`data/Autonomous.kt`）

对话框里的一轮任务挂在 `viewModelScope` 上，用户一切后台、一关界面，ViewModel 被清理，协程取消 —— 做到一半全部报废。这里把"跑长任务"从界面剥离：

- 执行体跑在 `AppScope`（Application 级 `SupervisorJob` + `Main.immediate`）上，界面销毁不影响。
- 预算：**最多 24 轮 / 20 分钟 / 每轮 ≤ 8 次工具调用**；每轮结束 `persist()`，进程被杀也知道做到哪。
- 每步写进 `Task.steps` 并更新通知栏进度 —— 用户退出 App 也看得见它在干活。
- 结果写进一条**新会话**，回来能看到完整过程。
- **不做"重启后自动续跑"**：被杀就标 `interrupted`，不静默重放有副作用的操作（例如已经发出去的消息）。

### 3.5 工具系统

工具是 Seltran 的核心抽象。架构上有两条硬规则：

1. **单一注册中心**（`net/ToolCatalog.kt`）：一次性聚合所有来源的真实工具定义，每条带 `source` id；来源 id → 工具白名单的翻译**只在这里发生**。
2. **单一分发点**（`net/ToolDispatch.kt`）：所有入口（对话框、悬浮宠物语音、长任务）都走同一个 `execute()`，判据是"本模块声明了该工具"，不是"名字以 `phone_` 开头"这种猜测。统一在 `Dispatchers.Default` 执行，`ensureActive()` 让取消立即生效，失败如实回给模型。

| 来源 | 模块 | 覆盖能力 |
|---|---|---|
| 内置 | `Tools` | 时间、计算、随机数、联网搜索、记忆、通知、反问、子 Agent、更新检测、`linux` 终端、`seltranshell` |
| 手机 | `PhoneTools`（20 个工具） | 设备信息、联系人、短信、通话记录、日历、媒体库、定位、闹钟、应用管理、设备状态、文件、屏幕、系统设置、工作区、`adb_shell` / `root_shell`、插件、虚拟屏、用户画像 |
| 多媒体 | `MediaTools`（6 个） | `screenshot` / `vision` / `image_gen` / `video_gen` / `enable_screen_capture` / `screen_capture_status` |
| 语音 | `VoiceTools` | `speak`（朗读 / 多音色 / 停止） |
| 主动能力 | `HookTools` | 事件钩子增删改查、长任务启动与查询 |
| 提醒 | `NotifyTools` | 系统提醒、息屏提醒（不需要任何特权，只要通知权限） |
| 文档 | `DocumentTools` | 生成真正的 docx / xlsx 文件并作为附件回到对话 |
| 浏览器 | `BrowserTools` | 单工具 `browser(actions=[…])`，整批动作一次执行完再回结果 |
| 自动化 | `AutomationTools` | 定时任务（once / RRULE）+ 工作流（图引擎） |
| 工具包 | `KaleidoBoxTools` | 单工具 `kaleidobox`，动作走 `action` 参数 |
| 脚本匣 | `SeltranBoxTools` | 单工具 `seltranbox`，动作走 `action` 参数 |
| MCP | `McpManager` | `mcp_*` 前缀，把外部 MCP 服务器的工具原样接进来 |
| 连接器 | `ConnectorManager` | `conn_*` 前缀，读取 `assets/connectors/*.json` 声明的 REST 工具 |
| APK 插件 | `PluginManager` | 第三方 App 通过 `ContentProvider` 注册工具，名字自动命名空间化 |

> **"一个工具、多个动作"是一条刻意的规矩**：浏览器、脚本匣、工具包、语音都只暴露一个工具名，动作放在参数里。模型一次调用就能完成"看状态 → 执行 → 拿结果"，省 token，也让整段操作有原子语义。

### 3.6 内置浏览器

基于系统 Chromium WebView 的完整浏览器（可设为系统默认浏览器），并且对 AI 完全开放：

- **渲染健壮性**：`onRenderProcessGone` + `viewGeneration` 计数，渲染进程崩溃后按代重建 WebView，而不是整页白屏；`onPageCommitVisible` 之后才注入脚本，避免注入到被丢弃的文档。
- **文件上传**：`onShowFileChooser` 真接 SAF，能选文件、能拍照。
- **外部协议**：`tel:` `mailto:` `intent:` 等交给系统，不再死在内置页。
- **抓包**：`shouldInterceptRequest` 记录请求（只记录不重发）；页面内 `fetch` / `XHR` 用 `clone()` 后读取，不消耗原响应体；记录 NetRecord / ConsoleRecord，**250ms 批量 flush**，不逐条刷 UI。可导出 HAR。
- **爬虫**（`BrowserCrawler.kt`）：按选择器批量抽取、翻页、去重、结构化输出；与脚本匣的 `crawler` 共用抽取语义。
- **开发者工具**（`BrowserDevTools.kt` + `BrowserDevPanel.kt`）：类 DevTools 面板 —— 网络列表（方法/状态/耗时/大小/请求头/响应体）、Console、DOM 查询、元素拾取（点一下拿到选择器与计算样式）、页面信息、脚本注入执行。
- **远程调试**：debug 包下 `setWebContentsDebuggingEnabled(true)`，可用桌面 Chrome 的 `chrome://inspect` 直连。
- **悬浮入口**：`BrowserFloat.kt` 提供悬浮球，从任意界面唤起浏览器。

### 3.7 终端：Alpine + PRoot + 真 PTY

无 root 的完整 Linux 用户态：

```
TerminalScreen (Compose)
  → LinuxBridge（兼容层，对外 API 不变）
  → TtyBridge（完整运行时）
      ├─ linkNativeLibs()     nativeLibDir 里的静态 ELF → usr/bin 建链
      ├─ createBusyboxSymlinks()  铺 334 个 applet 软链
      ├─ extractAssets()     Alpine 3.24 aarch64 tarball（3.9 MB）
      ├─ prepareGuestRootfs() 宿主侧 cy-bash 跑 install_alpine（不开 proot）
      └─ buildProotLaunch()  proot -r rootfs ... /bin/sh -l
  → Pty.start(proot...)   JNI forkpty → execvpe
```

**三条铁律（违反就黑屏）**：

1. **proot 必须是 PTY 的直接子进程**，不能经宿主 bash 中转 —— 否则 loader 注入 `PEEKDATA` 失败。
2. **静态 ET_EXEC 不能按 PIE 做门控**：这些二进制 `e_type=2` 且无 `PT_INTERP`，内核 `binfmt_elf` 直接映射执行；误判成"需要解释器"就会跳过建链，`exec` 到不存在的文件。
3. **软链失败必须退化成实体拷贝**：部分云手机 FUSE 文件系统不支持 symlink，只 `Log` 不处理就会缺 `usr/bin/cy-bash`。

细节见 [HANDOFF.md](HANDOFF.md)；原生代码在 `app/src/main/cpp/`（`pty.c` 用 `forkpty` 挂 PTY，`ANDROID_STL=none` 静态链接）。

### 3.8 SeltranShell 系统命令台

进程内直调 Binder / AIDL 的 shell —— 回答"这台机器现在到底是什么状态"；要真去改系统，用 `exec` 借提权通道跑真实命令。

- **命令族**：`sysprop` `settings` `service` `dumpsys` `binder` `pm` `am` `appops` `provider` `intent` `reflect` `hidden` `svcdeep` `diag` `propwatch` `watch` `death` `iface` `reach` `shelluid` `ssaid` `solib` `sig` `parcel` `keys` `find` `grep` …（`help` 看全部）。
- **服务名解析链**：精确 → 忽略大小写 → 20 组别名（如 `battery` → `batteryproperties`）→ 唯一模糊匹配（并列就不猜）→ 提权通道 `dumpsys` 兜底。
- **`perm faces`**：45 面 × 23 权限 × 30 OPSTR 的能力面表，落点对齐本 App 的真实命令；声明状态**运行时从 manifest 读**，未声明的直接标 `DENIED(必然)`。
- **`diag` 只认实测**：写唯一临时键 → 读回比对 → 删除。权限位 GRANTED 但写不进去会显式告警 —— 不拿"有权限"当"能用"。
- **超时按服务名分档**：一般 30s / 重型 90s（`activity` `package` `window` `meminfo`）/ 批量探测 8s；一条卡死不会拖垮整页。
- **`save` 有路径穿越校验**：拒 `/` `\` `..` 与控制字符，再加 canonical 前缀复核。

#### 自定义权限与对外网关

在此之前 SeltranShell 的身份全是借来的。现在系统层面能回答"别的应用能不能用 SeltranShell"：

- 声明 `com.seltran.permission.SHELL`（查状态）与 `com.seltran.permission.SHELL_EXEC`（执行命令），保护级别 `signature|development`。
  - `signature`：同签名（`CN=Seltran`）应用安装即授予。
  - `development`：让 `adb shell pm grant` 可用（纯 `signature` 级 grant 会报 `not a changeable permission type`）。
- 对外入口 `content://com.seltran.shell.gateway`（`ContentProvider.call`）：`ping` / `status` / `exec`。不持权者在 AMS 的 IPC 入口就被拒，provider 内再按方法二次校验。
- **没有**给 `MainActivity` 与 `ShowerBinderReceiver` 挂 manifest 权限 —— 挂了就断链（前者要 `startActivity`，后者发送方是不持签名权限的 `app_process` 进程）。

### 3.9 脚本匣 SeltranBox

把「写脚本 → 打包 → 反复运行」搬到手机本地：AI 可以自己写 `.sbox` 脚本包并运行，产物直接回传对话。

- **引擎**：端侧 Rhino 跑 JavaScript，Jsoup 做 CSS / 结构化抽取。`.sbox` = ZIP（根目录 `manifest.json` + 入口 `main.js`）。
- **依赖锁 `rhino 1.7.15`**（踩过的坑，别乱升级）：
  - `1.7.14` 的 `JavaMembers` 在**类初始化阶段**直接引用 `javax.lang.model.SourceVersion`（Java SE 的 `java.compiler`），Android Dex 里没有这个类，且常量池是直接 `Methodref` 不是 `Class.forName` —— `try/catch` 兜不住，一进 `Context.enter()` 就 `NoClassDefFoundError`。
  - `1.7.13` 无该引用，但模板字符串不插值。
  - `1.7.15` 已移除该引用且保留 ES6。升级前先跑 `SeltranBoxRuntime.engineProbe()`。
- **零闸门**：没有域名白名单、robots 检查、配额、脱敏、路径锁、强制签名；全局 API 无条件注入。这是刻意的取舍（本地工具，不代替用户的判断）。
- **动作**：`write / pack / unpack / info / list / run / exec`。
- **全局对象**：`console`、`$sb`、`net`（http/get/post/put/patch/delete/download/check/robots）、`crawler`（fetch/select/selectUrl/extract/links/table/text/regex/crawl/export）、`capture`（start/stop/status/entries/export/clear/har/ca）、`shell.exec`、`files`（read/write/readBinary/writeBinary/list/exists/info/delete/mkdir/join）、`storage`、`app`、`device.info`、`require`。
- **抓包不走 MITM**：脚本自身发出的 HTTPS，响应在 HAR 里就是完整明文（本地代理默认 `127.0.0.1:8899`）。
- **结果两条通道**：入口脚本**最后一个表达式**的值 → `result`；`files.write('x.json', …)`（相对路径落 `out/`）→ `out` 全文回传。
- **契约**：所有 API 返回包封对象（`net.get(u).body`、`files.read(p).text`、`crawler.select(...).result`）；`$sb` 上是方法（`$sb.runId()`），取值版是 `$sb.meta.runId`。

```js
// hello.sbox 的核心逻辑
var r = net.get('https://example.com');
var titles = crawler.select(r.body, 'h1').result;
files.write('titles.json', JSON.stringify(titles));
titles.length;   // 最后一个表达式 → 回到 result
```

引擎架构、包规范、抓包与爬虫细则见 [`seltranbox/docs/`](seltranbox/docs/)，PC 侧运行时与示例包在 `seltranbox/`。

### 3.10 工具包 KaleidoBox

`:kaleidobox` 是一个**端侧工具包运行时**：第三方能力以"包"（manifest + 代码 + 资源）形式安装，在 App 内被加载、被 AI 调用。

- **能力边界靠 `Capability` 声明**，宿主按声明给桥接（`HostBridgeImpl`），不是"加载了就什么都能干"。
- **端侧编译**：`PluginCompiler` + 内置 `d8_dex.jar` / `ecj_dex.jar`，能把 Java 源码在设备上编成 dex 再装进包（ECJ 是 EPL-2.0，因此**跑在独立类加载器**里，避免与 App 自身的类空间纠缠）。
- **UI 也是数据**：`UiNode` + `KaleidoCompose` 把包声明的界面渲染成原生 Compose。
- **生态**：`PackageRegistry` 管安装源（目录 / ZIP），`DependencyResolver` 解依赖，`McpBridge` 可把 MCP 工具包装成包内工具，`HookMatrix` 管生命周期钩子。
- **AI 入口**：单工具 `kaleidobox`，动作 `list / install / info / call / remove / scaffold / inspect / catalog`（看目录 → 装包 → 看单元 → 调用，一次调用链完成）。
- **示例包**：`ApkToolToolkit`（APK 检查）、`WorldBookToolkit` / `LorebookEngine`（世界书 / 设定集）等。

### 3.11 自动化：定时任务与工作流

- **定时任务**：`once` / `recurring`（RFC5545 RRULE）/ 结束日期 / 目标会话 / 到点让 AI 真执行（不是只发一条静态通知）。账号侧落 `AutomationTaskStore`，系统侧用 `AlarmManager` + `ScheduleReceiver` / `ScheduleBootReceiver`（开机重排）。
- **工作流**：图引擎（`WorkflowEngine`）支持顺序 / 条件 / 多路 / 循环 / 并行 / `onError` 恢复，带变量与运行历史（`RunStore`）。触发器可来自定时、事件钩子或手动。
- **AI 入口**：`schedule_task` 系列 + `wf_*` 系列；界面上有 `ScheduleScreen`（列表/日历）与 `WorkflowScreen` + `NodeEditor`（拖节点）。
- **JS 沙箱**：`auto/JsSandbox.kt` 给节点脚本一个受限执行环境，与脚本匣的"零闸门"是两套语义（这里是流程节点，需要可预期）。

### 3.12 后台虚拟屏

在后台跑一个**独立进程的 Android 界面**，把画面以 H.264 流回传到悬浮窗 —— 用来在切走之后继续操作某个 App。

- 服务端是独立 `app_process` 进程（`assets/seltran-server.dex` + `shower-server.jar` 路径），用 Shizuku 式 binder 回传，**不注册进 ServiceManager**（避免污染系统服务表）。
- 客户端模块 `:showerclient`（自有代码，Apache-2.0）：`ShowerBinderReceiver` 收 binder、`ShowerScreen` 渲染、`SeltranShowerShellRunner` 起进程。
- 前台服务类型：`mediaProjection` + `specialUse`；`VirtualDisplayCompat` 处理各厂商对虚拟屏的差异。
- 工具面：`virtual_screen`（起停/交互）、`virtual_screen_capture`（取帧）。

### 3.13 网络与外联

| 能力 | 实现 |
|---|---|
| MCP 客户端 | `McpManager`：增删改、握手自愈（历史上"连上了但 0 个工具"的连接会自动补拉 `tools/list`）、工具名 `mcp_*` |
| MCP 服务端 | `McpHttpServerService`：把本机工具以 MCP over HTTP 暴露，供桌面端调用 |
| 连接器 | `ConnectorManager` + `assets/connectors/*.json`：声明式 REST 工具（鉴权头、参数映射、结果裁剪），名字 `conn_*` |
| 联网搜索 | `WebSearch.kt` + `SearchSource`：可切换搜索源，结果带来源 |
| 内网穿透 | `NatTraversal`：IPv6 / UPnP-IGD / NAT-PMP，把本机服务暴露到公网 |
| 无线调试 | `AdbDiscovery`（mDNS 自动发现配对/连接端口）+ `AdbManager` / `AdbBootstrap` / `UsbAdbManager` |
| 域名与远程连接 | `DomainManager`：自定义域名、证书（`BrowserCerts`）、访问白名单 |

### 3.14 多媒体、看屏与语音

- **看屏**（`vision/`）：`MediaProjection` 授权 → `ScreenCaptureService` 前台服务 → 单帧截图或连续取帧；`enable_screen_capture` 只负责弹系统授权框，`screen_capture_status` 只读状态，两者都不依赖模型配置（否则"看屏永远开不了"）。
- **视觉理解**：`vision` 工具把图片交给"功能模型"（可与对话模型不同）。
- **生图 / 生视频**：`image_gen` / `video_gen` 走功能模型配置，产物落工作区并可回传对话。
- **语音**（`voicepet/`）：TTS（系统 / 云端多音色，`CloudTtsCatalog` 有音色表）、STT（`SttRecorder` + 语音识别服务）、音频焦点管理（`AudioFocus`）、桌宠悬浮窗（`PetFloat` + `PetPack` 皮肤包，含逐帧 sheet 动画）。
- 语音链路也走 `ToolDispatch` —— 语音里能用工具，和对话框同一份实现。

### 3.15 文档与工作区

- **生成**：`DocumentTools` + Apache POI 写出真正的 `.docx` / `.xlsx`（不是 Markdown 改后缀），生成后作为附件回到对话。
- **预览**：`SeltranDocumentViewer` + `WebViewAssetLoader` 渲染 docx / xlsx / pptx / pdf（内置 mammoth / SheetJS / PDF.js）。
- **工作区**：`WorkspaceManager` 走 SAF，用户选的目录才是可读写范围；文件树、重命名、移动、删除都在 `workspace` 工具里。
- **附件**：`AttachmentStore` + `AttachmentViewer`，图片/文档/音频统一预览。

### 3.16 应用内更新检测

v1.0.0 新增，实现参考 ZorvAI 的 `UpdateManager` 但把它的三个问题都修掉了：

- **结论是类型，不是字符串**：`UpToDate` / `Available` / `NoRelease` / `Failed` 四个互斥状态，界面按类型分支 —— 不再靠 `text.startsWith("...")` 猜相位（旧实现会出现"先显示已是最新、半秒后满屏红字"）。
- **"还没有发布" ≠ "检查失败"**：前者是中性事实（刚重建仓库时就是这种），后者才需要重试；文案与配色都不同，不会把 404 说成"你的网络有问题"。
- **只信可校验的产物**：下载后按 GitHub 资产摘要 `digest: sha256:…` 校验；没有摘要的资产照旧下载但**明确标注"未校验"**，不假装安全。尺寸不符直接删残包（否则会出现"下载完成但装的是上一版"）。
- **不打扰**：不请求统计、不上报安装 ID、不静默检查。只在用户点「检查更新」时发一次 `GET /repos/…/releases/latest`（匿名 60 次/小时/IP，手动点根本用不完）。
- 版本比较是语义化的（`compareVersion`），忽略 `v` 前缀与预发布后缀；`1.9.9 < 1.10.0` 这种位数变化不会判错。

代码：`net/UpdateChecker.kt`（网络 + 解析 + 校验）、`ui/screens/UpdateScreen.kt`（四态界面 + 下载进度 + 交系统安装器）。入口：`设置 › 关于 Seltran › 检查更新`。

---

## 四、技术架构

### 4.1 分层与模块

```
┌──────────────────────────────────────────────────────────────┐
│  UI 层  ui/ (Compose)                                        │
│  ChatScreen · TerminalScreen · SeltranShellScreen ·          │
│  BrowserScreen · SkillsScreen · HooksScreen · UpdateScreen … │
│  components/ Markdown · A2UI 卡片 · MessageBubble · BrandMark │
├──────────────────────────────────────────────────────────────┤
│  状态层  ui/ChatViewModel · core/AppScope · data/Models      │
├──────────────────────────────────────────────────────────────┤
│  能力层（工具实现）                                           │
│  net/ (Tools Phone Media Voice Hook Notify Document Browser  │
│        Automation KaleidoBox SeltranBox Mcp Connector)       │
│  data/ (Soul Memory Skill Plugin Proactive Autonomous …)     │
│  shell/ · seltranbox/ · browser/ · auto/ · vision/ · voicepet/│
├──────────────────────────────────────────────────────────────┤
│  基础设施层                                                   │
│  core/ (AppScope CrashCatcher) · data/ (SettingsStore         │
│  WorkspaceManager CryptoBox AttachmentStore) · lib/          │
├──────────────────────────────────────────────────────────────┤
│  平台层  Android Framework / Binder / JNI (cpp/) / WebView    │
├──────────────────────────────────────────────────────────────┤
│  独立进程  app_process 服务端（虚拟屏）  ·  Linux rootfs(proot) │
└──────────────────────────────────────────────────────────────┘
```

Gradle 三个模块：

| 模块 | 职责 | 许可证 |
|---|---|---|
| `:app` | 应用主体（UI、工具、数据、服务） | GPL-3.0-or-later |
| `:showerclient` | 后台虚拟屏客户端（自有代码，独立可复用） | Apache-2.0 |
| `:kaleidobox` | 工具包运行时（manifest / 引擎 / 端侧编译 / 桥接） | GPL-3.0-or-later |

规模（当前分支）：`:app` 265 个 Kotlin 文件 ≈ 9.35 万行；`:kaleidobox` 39 文件 ≈ 9.7 千行；`:showerclient` 6 文件 ≈ 1.3 千行；另有 Java（`server/` 终端服务、`shell/` 权限网关）与 C（`cpp/pty.c`）。

### 4.2 一次对话的完整链路

```
用户输入
  → ChatViewModel.send()
      ├─ 拼系统提示词：灵魂分层 + 记忆 + 技能正文（仅此刻注入）
      ├─ ToolCatalog.defs()  聚合来源 → 按用户勾选过滤成白名单
      ├─ ReasoningEngine     按 model/provider 决定思考方言与参数
      └─ OpenAiClient.stream(messages, tools, allowed)
            ⇅ SSE
         模型返回 tool_calls
            → ToolDispatch.execute(name, args)   [Dispatchers.Default]
                 ├─ Tools / PhoneTools / MediaTools / …
                 ├─ HookTools → HookEngine / Autonomous
                 ├─ BrowserTools → BrowserHub → WebView
                 ├─ SeltranBoxTools → Rhino
                 ├─ McpManager / ConnectorManager / PluginManager
                 └─ 结果回灌为 tool 角色消息
            → 继续下一轮（直到无 tool_calls）
      ├─ 每轮 persist()：会话落盘，进程被杀也不丢
      └─ 渲染：Markdown / 卡片 / 工具事实条（名称、参数、耗时、结果）
```

### 4.3 进程模型

| 进程 / 组件 | 作用 | 关键点 |
|---|---|---|
| 主进程 | UI + 工具执行 + 网络 | `AppScope` 让长任务脱离 `viewModelScope` |
| `KeepAliveService` | 前台保活 | `specialUse` 类型，通知常驻 |
| `SeltranAccessibilityService` | 读屏、全局动作、前台应用推断 | 用户可随时关；不申请 `PACKAGE_USAGE_STATS` |
| `HookNotificationService` | 通知监听 | `NotificationListenerService`，环形缓冲 300 条 |
| `HookSmsReceiver` / `HookDeviceReceiver` | 短信与设备事件 | 短信校验 `BROADCAST_SMS`；隐式广播动态注册 |
| `ScreenCaptureService` | 看屏 | `mediaProjection` 前台服务 |
| `McpHttpServerService` | MCP 服务端 | 本机 HTTP，不默认对外 |
| `AdbPairingService` | 无线调试配对 | 前台服务持有配对会话 |
| `SeltranReminderActivity` | 提醒全屏页 | 息屏直拉，`USE_FULL_SCREEN_INTENT` |
| `app_process` 服务端 | 后台虚拟屏 | 独立 uid，binder 回传，不进 ServiceManager |

### 4.4 数据层

- **配置**：`SettingsStore`（DataStore Preferences）+ 少量 `SharedPreferences`（钩子规则、功能选择器）。模型配置、功能模型、域名、外观全部走结构化对象，不散落键值。
- **会话**：JSON 落 `filesDir`，`SessionProtocol` 定义消息结构（含工具调用与结果），支持增量写与压缩后重写。
- **附件与工作区**：`AttachmentStore`（私有目录）+ `WorkspaceManager`（SAF 授权目录）。路径一律经 canonical 校验。
- **密钥**：`CryptoBox` 用 Android Keystore 包装本地密钥，API Key 不明文落盘。
- **无数据库**：刻意不引 Room —— 数据量在"几百条会话"级别，JSON + 原子替换（写临时文件再 rename）足够，且便于用户直接备份/查看。

### 4.5 网络层

- `OpenAiClient`：OkHttp + SSE，自定义解析（不依赖 eventsource 库）；负责流式增量、`tool_calls` 分片拼装、400 自愈、取消传播。
- `ReasoningEngine`：方言推断与参数下发，UI 可预览实际 JSON。
- `McpManager` / `ConnectorManager`：两套外部工具来源，统一在 `ToolCatalog` 汇总。
- `NatTraversal` / `DomainManager` / `AdbManager`：把"本机服务可达性"当成一级功能，而不是让用户自己去折腾路由器。
- `UpdateChecker`：独立短超时 OkHttp 实例（connect 10s / read 15s / call 25s）—— 检查更新是"点一下就要有回执"的动作，不能挂在后台转圈。

### 4.6 UI 层

- **配色**：`ui/theme/Theme.kt` —— 单色体系。底 `Paper #ECEDEF` / `Paper2 #E4E6E9`（下沉）/ `Paper3 #F2F3F5`（提亮），字阶深墨四档 `Ink #17191C → Ink4 #9BA1A9`；强调色就是墨色本身（`Accent #17191C`，主按钮纯墨底近白字），彩色只出现在 `Ok / Err / Warn` 与三个**不透明**浅色面（`TintOk / TintErr / TintWarn`）—— 半透明叠色当"面"会随底色长成不同颜色，这里一律禁用。`Line2` 恒为全透明：0.4dp 的亮描边在雾面上就是"贴片轮廓"，也就是"双层感"的来源。
- **材质**：`ui/theme/Glass.kt` —— `AppBackdrop` 在全屏最外层只铺**一次**颗粒（`frostGrain`），`frost()` / `FrostCard` / `GlassSheet` / `GlassAlertDialog` / `GlassTag` / `GlassDivider` 共用 `GlassLevel` 三档：`Sunken`（输入槽、代码块，贴面不投影）、`Standard`（卡片、设置分组，离面 0.05）、`Raised`（对话框、弹层，悬空 0.11）。三档之间只差 4~9 个明度，配极柔投影（blur ≥14dp、α ≤12%）—— 差再多就浮成"另一块东西"，用 Material 硬阴影则显脏。
- **手感**：`ui/theme/Feel.kt` —— 所有动效只能从 `Motion` 取值：按下 70ms 到位、松手 `spring(0.72 / 520)`、状态层 55ms 渐入 / 200ms 渐出、指示块 220ms。按压用 `PressLayer` 4.5% 变暗代替 ripple（ripple 是液体语义，在磨砂面上不成立）。
- **形状**：圆角收敛到 4 / 6 / 8 / 10 / 12dp，不做药丸大圆角 —— 玻璃要"薄"。
- **组件库**：`components/` 自绘 —— `MessageBubble`、`Markdown`（含代码高亮/表格/公式）、`A2ui`（富卡片）、`ToolFacts`（工具调用事实条）、`SettingsKit`（设置项原子组件）、`MotionKit`（动效）、`ActivityStream`（工具/事件流）、`BrandMark`（品牌标记）。
- **导航**：`AppSettingsScreen` 内部维护页面栈（`stack.add("update")`），不引 Navigation 库 —— 设置页层级浅、需要"返回到指定页"（如从更新页跳关于页），手写栈更直观。
- **列表性能**：对话用 `LazyColumn` + 稳定 key（消息 id），流式增量只重绘当前气泡。

### 4.7 关键设计决策与踩过的坑

这些不是"最佳实践摘抄"，是这份代码里真实付过代价的判断：

| 决策 | 原因 |
|---|---|
| 工具注册收口到 `ToolCatalog` | 旧架构"来源 id"与"工具全名"双轨，只选内置工具会导致**整张工具表被清空**；空集合还被 `ifEmpty { null }` 兜底成"全量下发"，把最该报错的状态静默成另一个行为 |
| 工具执行收口到 `ToolDispatch` | 对话框与语音各写一份 if-链，导致"语音里能不能用工具"变成两份实现 |
| 浏览器/脚本匣/工具包只暴露一个工具名 | 十几个动作拆成十几个工具会撑爆 token 与选择器；单工具多动作让模型一次调完 |
| Rhino 锁 1.7.15 | 见 [3.9](#39-脚本匣-seltranbox)；升版本前先跑 `engineProbe()` |
| 主动发言"没有会话就自建" | 旧实现要求已存在会话与人格卡，导致全新安装/清空会话后永远不触发 |
| 长任务不自动续跑 | 进程被杀后重放有副作用的操作（已发出的消息、已提交的表单）比"没做完"更糟 |
| 更新检测把 404 与失败分开 | 仓库刚重建时 404 是正常状态，说成"检查失败请重试"会让用户去查自己的网络 |
| 磨砂玻璃当"背景本体"，不当"叠层" | 前几轮一直做"深色底 + 一层半透明白玻璃"，无论透明度调成 7% 还是 12%、有没有亮描边，看上去永远是**两层**。正解是整块屏就是玻璃：单色雾面 + 只亮 4 个明度的卡片 + 不画亮描边 + 颗粒全屏只铺一次 |
| 不用纯黑、不用阴影表达层级 | 纯黑没有"磨砂"可言，颗粒无处落脚；层级只由 4~10 个明度差表达。唯一允许的投影是磨砂层的极柔投影（blur ≥14dp、α ≤12%），Material 硬阴影在浅灰面上直接显脏 |
| `jniLibs.useLegacyPackaging = true` + `extractNativeLibs` | so 压缩进 APK、安装时解到 lib 目录，换任何设备/安装器都能 `dlopen`；体积大 ~1MB，换稳定性 |
| ABI 只出 `arm64-v8a` | 终端与 PTY 的原生二进制只交叉编译了这一套；多 ABI 会让包体翻倍而跑不起来 |
| 不引 Room / Navigation / DI 框架 | 数据量与页面深度都不需要；少一层抽象，构建更快，排查更直接 |

---

## 五、目录结构

```
app/src/main/java/com/seltran/
├── MainActivity.kt              入口（Compose 单 Activity）
├── core/                        基础设施：AppScope（进程级协程）、CrashCatcher、model/、network/
├── data/                        领域数据：Models、SettingsStore、Soul、SoulEvolution、SoulIncubator、
│                                MemoryBridge、UserProfile、SkillManager、PluginManager、Autonomous、
│                                Proactive、ProactiveAlarm、ReasoningEngine、WorkspaceManager、CryptoBox、
│                                AttachmentStore、SubAgent、A2uiParser、UiCard、LinuxBridge/TtyBridge
├── net/                         模型与工具：OpenAiClient、ToolCatalog、ToolDispatch、Tools、PhoneTools、
│                                MediaTools、VoiceTools、HookTools、NotifyTools、DocumentTools、
│                                BrowserTools、AutomationTools、KaleidoBoxTools、SeltranBoxTools、
│                                McpManager、ConnectorManager、Adb*、Shizuku*/RootBridge、NatTraversal、
│                                DomainManager、WebSearch、UpdateChecker
├── hooks/                       事件钩子：HookRule（模型）、HookStore、HookEngine（唯一入口）、HookListeners
├── browser/                     内置浏览器：BrowserCore/BrowserScreen/ChromiumEngine、BrowserDevTools、
│                                BrowserDevPanel、BrowserCrawler、BrowserNet、BrowserCerts、BrowserFloat
├── auto/                        自动化：schedule/（定时）、wf/（工作流引擎/触发器/运行历史）、ui/、JsSandbox
├── shell/                       SeltranShell：kit/（命令引擎）、ShellPrivilege、ShellPermission、Gateway
├── seltranbox/                  脚本匣端侧：SeltranBoxRuntime、SeltranBoxNet、SeltranBoxCapture
├── vision/                      看屏：MediaProjectionRequester、ScreenCaptureService/Controller/Host
├── voicepet/                    语音与桌宠：core/（TTS/STT/音频焦点/皮肤包）、service/、ui/
├── shower/                      后台虚拟屏客户端接入
├── kaleido/                     工具包引导与界面
├── service/                     前台保活、MCP 服务端、无线调试配对、无障碍、开机自启
├── permission/                  运行时权限申请页与自定义权限声明
├── server/                      Java：终端服务端（PTY / ELF / 类目标解析）
├── ui/                          Compose：screens/（30+ 屏）、components/、theme/
└── lib/                         通用工具与自绘控件

app/src/main/cpp/                pty.c（forkpty）、shellserver、CMakeLists
app/src/main/assets/             Alpine rootfs、linux_env、docs（离线文档 5.8M）、pets（桌宠素材 23M）、
                                 connectors（连接器清单）、mermaid.min.js、seltran-server.dex
app/src/main/res/                自适应图标（前景/背景/monochrome）、字体 Noto Sans SC、xml 配置

showerclient/                    后台虚拟屏客户端模块（Apache-2.0）
kaleidobox/                      工具包运行时：core/（引擎/manifest/registry/security）、android/（桥接/端侧编译）、
                                 samples/（示例包）、libs/（d8_dex.jar、ecj_dex.jar）
seltranbox/                      脚本匣：PC 侧 Python 运行时、docs/（6 篇引擎文档）、示例 .sbox 包
docs/releases/                   逐版本发布说明
scripts/                         图标生成（make_icons.py + 源图）、用户空间门禁脚本
LICENSES/                        第三方许可证全文
```

---

## 六、权限清单

Seltran 申请的权限很宽，但**每一条都对应一个具体功能，且都不影响普通对话**。按风险分三档：

**① 常规（安装即得）**
`INTERNET` `ACCESS_NETWORK_STATE` `ACCESS_WIFI_STATE` `CHANGE_WIFI_STATE` `CHANGE_WIFI_MULTICAST_STATE` `VIBRATE` `WAKE_LOCK` `RECEIVE_BOOT_COMPLETED` `POST_NOTIFICATIONS` `FOREGROUND_SERVICE`（及 `_DATA_SYNC` `_SPECIAL_USE` `_MEDIA_PROJECTION` `_MICROPHONE` `_LOCATION` `_CONNECTED_DEVICE` 子类型）`QUERY_ALL_PACKAGES` `SCHEDULE_EXACT_ALARM` `USE_FULL_SCREEN_INTENT` `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` `REQUEST_INSTALL_PACKAGES`（装插件 APK）`NFC` `BLUETOOTH*`

**② 运行时授权（用户点同意才生效）**
`CAMERA` `RECORD_AUDIO` `READ_CONTACTS` `WRITE_CONTACTS` `READ_SMS` `RECEIVE_SMS` `SEND_SMS` `RECEIVE_MMS` `READ_CALL_LOG` `WRITE_CALL_LOG` `CALL_PHONE` `READ_PHONE_STATE` `READ_PHONE_NUMBERS` `READ_CALENDAR` `WRITE_CALENDAR` `ACCESS_FINE_LOCATION` `ACCESS_COARSE_LOCATION` `ACCESS_BACKGROUND_LOCATION` `ACCESS_MEDIA_LOCATION` `ACTIVITY_RECOGNITION` `BODY_SENSORS` `READ_MEDIA_IMAGES` `READ_MEDIA_VIDEO` `READ_MEDIA_AUDIO` `MANAGE_EXTERNAL_STORAGE` `SYSTEM_ALERT_WINDOW`（悬浮窗）`PACKAGE_USAGE_STATS`（需在系统设置里单独开）

**③ 特权（manifest 声明，实际靠提权通道或 Shizuku 授予）**
`WRITE_SECURE_SETTINGS` `WRITE_SETTINGS` `READ_LOGS` `DUMP` `INJECT_EVENTS` `FORCE_STOP_PACKAGES` `KILL_BACKGROUND_PROCESSES` `CHANGE_COMPONENT_ENABLED_STATE` `GRANT_RUNTIME_PERMISSIONS` `REVOKE_RUNTIME_PERMISSIONS` `INSTALL_PACKAGES` `CLEAR_APP_USER_DATA` `READ_PRIVILEGED_PHONE_STATE` `MODIFY_PHONE_STATE` `DEVICE_POWER` `REBOOT` `MANAGE_USERS` `ACCESS_SUPERUSER` `STATUS_BAR_SERVICE` `SET_PROCESS_LIMIT` `CHANGE_DISPLAY_SIZE` `CHANGE_DISPLAY_DENSITY` `CONTROL_DISPLAY_BRIGHTNESS` `MODIFY_DAY_NIGHT_MODE` `DISABLE_STATUS_BAR` `DELETE_CACHE_FILES` `ACCESS_NOTIFICATION_POLICY`

提权通道**任选其一**，不需要同时开：

| 通道 | 身份 | 特点 |
|---|---|---|
| 常驻特权服务 | shell(2000) | 无线调试配对后固化，关 Wi-Fi / 关无线调试仍有效，直到手机重启 |
| Shizuku | shell(2000) | AIDL 用户服务优先，`newProcess` 兜底 |
| Root | root(0) | 打开 App 自动固化，不用配对 |
| 无线 ADB | shell(2000) | mDNS 自动发现配对/连接端口 |
| USB ADB | shell(2000) | 数据线直连 |

`exec` 会如实回报"这条命令是以 shell 还是 root 身份跑成的" —— 同一个 `rm` 在 uid 2000 与 uid 0 下结果可能不同，谎报身份会让人误判权限边界。

---

## 七、构建

```bash
# 发布包（必须带 BUILD_COMMIT，包内指纹与远端 commit 一一对应）
./gradlew :app:assembleRelease -PBUILD_COMMIT=$(git rev-parse --short HEAD)
# 产物：app/build/outputs/apk/release/app-release.apk

# 开发包
./gradlew :app:assembleDebug
```

| 项 | 值 |
|---|---|
| JDK | 17 |
| Gradle | 8.7（仓库带 wrapper，无需本机安装） |
| Android SDK | compileSdk / targetSdk 34，minSdk 26 |
| NDK / CMake | 用于 `cpp/pty.c`（`ANDROID_STL=none`，静态链接） |
| ABI | `arm64-v8a` |
| 签名 | `app/seltran-release.keystore`（alias `seltran`，口令见 `app/build.gradle.kts`）—— **fork 请换成自己的** |

注意事项：

- **国内网络**：`settings.gradle.kts` 已把阿里云镜像排在 `google()` / `mavenCentral()` 之前；直连 Maven Central 大概率超时。
- **需要联网**：依赖元数据校验要求在线，`--offline` 会因部分库元数据缺失失败。
- **`-PBUILD_COMMIT` 不传**会退回本地 `git rev-parse`；仅用于开发期，发布包必须传。
- **图标**：`scripts/make_icons.py` 从 `scripts/icon-source.jpg` 生成前景/背景/monochrome 三套密度的 PNG + 自适应 XML；源图固定在仓库内，避免"又拿错图"。
- **单测**：`./gradlew :app:testDebugUnitTest`（纯 JVM 逻辑：参数解析、版本比较、RRULE、A2UI 解析等）。

---

## 八、许可证

本项目**按作用域分模块授权**，不是单一协议：

| 范围 | 许可证 |
|---|---|
| 应用原创代码、构建脚本、技能/连接器数据 | **GPL-3.0-or-later**（[LICENSE](LICENSE)） |
| `showerclient/` 后台虚拟屏模块（自有代码） | **Apache-2.0** |
| 文档 | **CC BY 4.0** |
| 内嵌 Linux 二进制（bash / proot / Alpine / busybox…） | 各自原协议（GPL-3.0 / GPL-2.0 / MIT / X11） |
| 第三方依赖（AndroidX / Compose / OkHttp / Shizuku / Apache POI / Rhino / jsoup / Bouncy Castle…） | Apache-2.0 / MIT / MPL-2.0 / Bouncy Castle |
| 内置网页库与字体（PDF.js / Mammoth / SheetJS / Mermaid / R8 / ECJ / Noto Sans SC…） | Apache-2.0 / BSD / **EPL-2.0** / SIL OFL 1.1 |
| 「Seltran」名称与图标 | **保留商标权，不随代码授权** |

逐项清单与源码获取方式见 **[LICENSE-SCOPE.md](LICENSE-SCOPE.md)**（作用域判定依据）与 **[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)**（组件 × 版本 × 协议 × 获取地址），协议全文在 `LICENSES/`。

> 这两份文件是 **逐项审计的结论**（dex 包名 grep + `:app:dependencies` + assets 版本核对），已经落到仓库里，不需要重新查。新增依赖时按同一格式补一行即可。

为什么主体选 GPL-3.0：APK 内随包分发 `bash 5.3.9`（GPL-3.0-or-later）与 PRoot（GPL-2.0+），Apache-2.0 无法覆盖这一事实；而 Apache-2.0 依赖可单向并入 GPLv3，方向成立。

---

## 九、注意与免责

- **SeltranShell / 终端 / 脚本匣是高权限工具**，能力等同于"你这台手机上的 shell"。自定义权限只授予同签名应用；`pm grant` 出去的每一个包，都等于把设备 shell 交出去。
- **AI 会犯错**。工具调用权限越宽，误操作的后果越实在：请先备份，再从低风险能力开始试。
- **自动化与第三方平台规则**：抓包、爬虫、浏览器自动化以你的身份访问第三方服务，目标站点的服务条款与频率限制仍然适用。
- **模拟器**：访问本机 Ollama 用 `http://10.0.2.2:11434/v1`；真机用电脑局域网 IP。
- **Fork 必读**：GPL 允许你改，但「Seltran」名称与图标是保留商标 —— 分发衍生版本请改名换标。
- 应用内图标、配色、命名均为原创设计；第三方服务图标仅用于标识所对接的服务。

---

<sub>最近更新：2026-12-09 · v1.0.0 · 发布说明见 [docs/releases/](docs/releases/)</sub>
