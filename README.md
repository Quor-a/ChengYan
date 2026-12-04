# Seltran — Android AI 助手

原创设计的原生 Android AI 对话客户端：暖纸 × 墨色 × 陶土橙视觉体系，纯 Kotlin / Jetpack Compose 实现，不依赖任何 WebView 外壳。

支持任意 OpenAI 兼容接口（DeepSeek / 硅基流动 / 通义千问 / OpenAI / Ollama 等），并把终端、后台虚拟屏、SeltranShell 系统命令台、MCP、插件、技能等本地能力接进同一套对话里。

**当前版本：v1.9.50（versionCode 50）** · 包名 `com.seltran` · minSdk 26 / targetSdk 34 / compileSdk 34 · release 签名 `CN=Seltran`

## 安装

- APK 见 **[Releases](https://github.com/Quor-a/ChengYan/releases)**。
- release 签名固定为 `CN=Seltran`（SHA-256 `063b982f…19c7`），**可直接覆盖升级**，不需要卸载重装、不丢数据。
- 包内 `BuildConfig.BUILD_STAMP` 形如 `build-<时间戳> commit-<短哈希>`，与仓库 tag / commit 一一对应 —— GPL 分发义务里的「对应源码」就靠它核对。
- 首启后按需授权。普通命令不需要任何提权；要跑 shell / root 级命令，Shizuku / root / 无线调试 ADB **任选一条**即可（见下文「提权通道」）。

## 构建

```bash
./gradlew :app:assembleRelease -PBUILD_COMMIT=$(git rev-parse --short HEAD)
# 产物：app/build/outputs/apk/release/app-release.apk
```

- 需要 JDK 17、Android SDK 34、Gradle 8.7（仓库已带 wrapper）
- release keystore 在 `app/seltran-release.keystore`（alias `seltran`，口令写在 `app/build.gradle.kts`）。**fork 后请务必换成自己的**
- `-PBUILD_COMMIT` 不传会退回本地 `git rev-parse`；**发布包必须传**，否则包内指纹与远端代码对不上
- 国内网络：`settings.gradle.kts` 已把阿里云镜像排在 google() / mavenCentral() 之前，直连 Maven Central 大概率超时
- 构建需联网（依赖元数据校验），`--offline` 会因部分库元数据缺失而失败

## 功能

### 对话与模型
- SSE 流式对话：可中途停止（立即生效，不残留「最后一行还没收尾」的状态）、失败一键重试、400 错误自愈重发
- 多服务商预设 + 自定义 Base URL / API Key / 模型 / 系统提示词 / 温度 / topP
- **真思考强度引擎**：6 种方言（effort / enable_thinking / thinking 对象 / Anthropic / OpenRouter / 自定义 JSON）+ 五档亮度（auto·off·low·medium·high），按模型名与 provider 自动推断方言，改动即时预览**实际下发的 JSON**，可实测是否存在、可强制指定、可填自定义 JSON
- 上下文窗口环形占用表、自动压缩、按 token 计费式用量统计
- Markdown / 代码高亮 / 表格 / Mermaid / 公式渲染，完整消息操作条
- 界面卡片（A2UI 富卡片）与「反问用户」桥接：模型可以让 App 弹选择项，而不是把选项写死在正文里

### 灵魂与记忆
- 分层灵魂提示词：身份认知 → 角色设定 → 灵魂动态画像（beliefs / despises / standards）→ 聊天设定 → 标签 → 语音 → 记忆
- 灵魂自动进化：自动沉淀内容写在注释块里隔离，绝不覆盖手写部分
- 记忆开关与长期记忆注入；用户画像单独存储

### 技能与插件
- **技能整目录落地**：GitHub 仓库走 codeload zipball 整包下载（`references/`、`scripts/`、资源文件齐全，且不计 API 配额），不再逐文件拉 contents API —— 后者既拿不到内容（`has_content=false`）又会迅速耗尽匿名配额，这是过去「下载失败／不完整」的来源
- 本地导入三种通道：`SKILL.md` 文件、技能 ZIP 包、仓库链接；ZIP 按包根相对路径全量落地并做路径穿越校验
- 双库合并读取：`filesDir/skills/`（文件式）与功能选择器（SharedPreferences）原本互不相通，现双读合并，`fs_` 前缀区分来源，同名以 prefs 为准
- 技能正文只在**发给模型那一刻**注入，不落库、不上屏；历史消息按结尾定界串精确剥离
- **APK 插件架构**：第三方 App 通过 meta-data + ContentProvider（`list_tools` / `invoke`）把工具注册进 Seltran，工具名自动命名空间化

### 本地能力
- 内置 **Alpine + PRoot** 无 root Linux 终端（bash / busybox / 真 PTY：静态 busybox 用 `forkpty` 直挂 PTY，这条路径不走 proot）
- **后台虚拟屏**：悬浮窗 + H.264 视频流，服务端是独立 `app_process` 进程（Shizuku 式 binder 回传，不注册进 ServiceManager）
- 内网穿透：IPv6 / UPnP-IGD / NAT-PMP；无线调试端口用 mDNS 自动发现，免手抄
- 对外可连的 **MCP HTTP 服务端**；MCP 客户端支持增删改与握手自愈（历史上「连了但 0 个工具」的连接会自动补拉工具表）
- 无障碍服务（屏幕文本读取 + 返回 / 主页等全局动作）、主屏截图、媒体与电话工具、工作区文件管理

### SeltranShell（系统能力命令台）
进程内直调 Binder / AIDL 的 shell，回答的是「这台机器现在到底是什么状态」；要真去改系统，用 `exec` 借通道跑真实命令。

- 命令族：`sysprop` `settings` `service` `dumpsys` `binder` `pm` `am` `appops` `provider` `intent` `reflect` `hidden` `svcdeep` `diag` `propwatch` `watch` `death` `iface` `reach` `shelluid` `ssaid` `solib` `sig` `parcel` `keys` `find` `grep` …（`help` 看全部）
- **服务名解析链**：精确 → 忽略大小写 → 20 组别名（如 `battery` → `batteryproperties`）→ 唯一模糊匹配（并列就不猜）→ 提权通道 `dumpsys` 兜底
- **`perm faces`**：45 面 × 23 权限 × 30 OPSTR 的能力面表，落点全部对齐本 App 的真实命令；声明状态**运行时从 manifest 读**（不写死在表里），未声明的直接标 `DENIED(必然)`；`perm self` 真查 `protectionLevel`
- **`diag` 可写性只认实测**：写唯一临时键 → 读回比对 → 删。权限位 GRANTED 但写不进去会显式告警，不拿「有权限」当「能用」
- 超时按服务名分档：一般 30s / 重型 90s（`activity` `package` `window` `meminfo` 等）/ 批量探测 8s；一条卡死不会拖垮整页
- `intent` 支持 `d:` / `t:` / `F:`，data 与 type 同现走 `setDataAndType()`（`setData` 会清 type、`setType` 会清 data）
- `save` 有路径穿越校验：拒 `/` `\` `..` 与控制字符，再加 canonical 前缀复核

### 提权通道（任选其一，不需要同时开）

| 通道 | 身份 | 特点 |
|---|---|---|
| 常驻特权服务 | shell(2000) | 无线调试配对后固化，关 Wi-Fi / 关无线调试仍有效，直到手机重启 |
| Shizuku | shell(2000) | AIDL 用户服务优先，`newProcess` 兜底 |
| Root | root(0) | 打开 App 自动固化，连配对都不用 |
| 无线 ADB | shell(2000) | mDNS 自动发现配对 / 连接端口 |
| USB ADB | shell(2000) | 数据线直连 |

`exec` 会如实回报「这条命令是以 shell 还是 root 身份跑成的」—— 同一个 `rm` 在 uid 2000 和 uid 0 下结果可能不同，谎报身份会让人误判权限边界。

`priv status | grant | perms | check | custom`：通道状态 / 经通道补授宿主权限 / 宿主权限现状 / 进程内权限自检 / 自定义权限现状。

### SeltranShell 自定义权限（v1.9.50 新增）
在此之前 SeltranShell 的身份全是借来的：manifest 里躺着的多是 signature 级 AOSP 权限（其实拿不到），真正执行靠通道身份。系统层面没有任何开关能回答「别的应用能不能用 SeltranShell」。

- manifest 声明 `com.seltran.permission.SHELL`（查通道 / 状态）与 `com.seltran.permission.SHELL_EXEC`（执行命令），保护级别 `signature|development`
  - `signature`：同签名（`CN=Seltran`）应用安装即自动授予，别人签不出这个名字
  - `development`：让 `adb shell pm grant` 可用。纯 `signature` 级是 grant 不了的（报 `not a changeable permission type`），这个位是给跨签名联调留的明路口子
- 对外入口 `content://com.seltran.shell.gateway`（`ContentProvider.call`）：`ping` 自检 / `status` 通道快照 / `exec` 执行命令。不持权者在 AMS 的 IPC 入口就被拒，连 provider 实例都拿不到；provider 内再按方法二次校验（`exec` 要 `SHELL_EXEC`）
- **没有**给 `MainActivity`（launcher 要 `startActivity`）和 `ShowerBinderReceiver`（发送方是 `shower-server.jar` 里 uid=shell/root 的 `app_process` 进程，不持签名权限）挂 manifest 权限 —— 挂了就断链

## 结构

```
app/src/main/java/com/seltran/
├── MainActivity.kt            入口
├── core/                      崩溃捕获与基础设施
├── data/                      模型配置、灵魂与记忆、推理方言、技能、插件、会话持久化、Linux 桥
├── net/                       OpenAI SSE 客户端、工具目录、MCP、ADB / Shizuku / root 提权、域名与内网穿透
├── shell/                     SeltranShell：命令引擎（kit/engine）、提权通道、自定义权限与 gateway
├── shower/                    后台虚拟屏客户端接入
├── service/                   前台保活、MCP HTTP 服务端、无线调试配对、无障碍、开机自启
├── ui/                        Compose 界面：对话、设置、终端、SeltranShell、灵魂、思考强度…
└── lib/                       通用工具与自绘组件
showerclient/                  后台虚拟屏客户端模块（Apache-2.0，见许可证）
app/src/main/assets/           Alpine 根文件系统、Linux 运行时、连接器端点清单、图标
app/src/main/cpp/              原生 PTY 与探针
```

## 许可证（多协议）

本项目**按作用域分模块授权**，不是单一协议，详见 **[LICENSE-SCOPE.md](LICENSE-SCOPE.md)**：

| 范围 | 许可证 |
|---|---|
| 应用原创代码、构建脚本、技能/连接器数据 | **GPL-3.0-or-later**（[LICENSE](LICENSE)） |
| `showerclient/` 后台虚拟屏模块（自有代码） | **Apache-2.0** |
| 文档 | **CC BY-4.0** |
| 内嵌 Linux 二进制（bash / proot / Alpine / busybox…） | **各自原协议**（GPL-3.0 / GPL-2.0 / MIT / X11） |
| 第三方依赖（AndroidX / Compose / OkHttp / Shizuku / Bouncy Castle…） | **Apache-2.0 / MIT / Bouncy Castle** |
| 「Seltran」名称与图标 | **保留商标权，不随代码授权** |

全部第三方组件、版本、协议与源码获取方式见 **[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)**；协议全文在 `LICENSES/`。

选择 GPL-3.0 作为主体，是因为 APK 内随包分发 `bash 5.3.9`（GPL-3.0-or-later）与 PRoot（GPL-2.0+），Apache-2.0 无法覆盖这一事实；而 Apache-2.0 依赖可单向并入 GPLv3，方向成立。

## 注意

- SeltranShell 是高权限工具，能力等同于「你这台手机上的 shell」。自定义权限只授予同签名应用；`pm grant` 出去的每一个包，都等于把设备 shell 交出去
- 模拟器访问本机 Ollama 用 `http://10.0.2.2:11434/v1`；真机用电脑局域网 IP
- App 内图标、配色、命名均为原创设计；第三方服务图标仅用于标识所对接的服务
- Fork 后必须更换应用名与图标（商标不在 GPL 授权范围内）
