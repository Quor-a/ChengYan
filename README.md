# Seltran mo Seltran mo — Android AI 助手

原创设计的原生 Android AI 对话客户端：暖纸 × 墨色 × 陶土橙视觉体系，纯 Kotlin / Jetpack Compose 实现，不依赖任何 WebView 外壳。

支持任意 OpenAI 兼容接口（DeepSeek / 硅基流动 / 通义千问 / OpenAI / Ollama 等），并内置终端、虚拟屏、MCP、插件等本地能力。

**当前版本：v1.9.48（versionCode 48）** · 包名 `com.seltran.mo` · minSdk 26 / targetSdk 34

## 构建

```bash
./gradlew :app:assembleRelease        # 产物 app/build/outputs/apk/release/
```

- 需要 JDK 17、Android SDK 34、Gradle 8.7（根目录已带 wrapper）
- 国内网络建议把 `settings.gradle.kts` 里仓库顺序改为阿里云镜像优先
- Release 包需自备 `local.properties` 中的 keystore 配置；未配置时只能出 debug 包（debug 签名不可覆盖安装正式版）

## 功能

**对话与模型**
- SSE 流式对话，可中途停止、失败一键重试、400 错误自愈重发
- 多服务商预设 + 自定义 Base URL / API Key / 模型 / 系统提示词 / 温度 / topP
- **真思考强度引擎**：6 种方言（effort / enable_thinking / thinking 对象 / Anthropic / OpenRouter / 自定义 JSON）+ 五档亮度（auto·off·low·medium·high），按模型名与 provider 自动推断方言，改动即时预览实际下发的 JSON，可实测是否存在、可强制指定、可填自定义 JSON
- 上下文窗口环形占用表、自动压缩、按 token 计费式用量统计
- Markdown / 代码高亮 / 表格 / Mermaid / 公式渲染，完整消息操作条

**灵魂与记忆**
- 分层灵魂提示词：身份认知 → 角色设定 → 灵魂动态画像（beliefs / despises / standards）→ 聊天设定 → 标签 → 语音 → 记忆
- 灵魂自动进化（以注释块隔离自动沉淀内容，绝不覆盖手写部分）
- 记忆开关与长期记忆注入

**本地能力**
- 内置 Alpine + PRoot 无 root Linux 终端（bash / busybox / PTY）
- 后台虚拟屏（悬浮窗 + H.264 流）、内网穿透（IPv6 / UPnP-IGD / NAT-PMP）
- 对外可连的 MCP HTTP 服务端，MCP 客户端支持增删改与握手
- **APK 插件架构**：第三方 App 通过 meta-data + ContentProvider（`list_tools` / `invoke`）把工具注册进Seltran mo，工具名自动命名空间化
- Root / Shizuku 高权限通道，12 项运行时权限可视化开关

## 结构

```
app/src/main/java/com/seltran/app/
├── MainActivity.kt            入口
├── data/                      模型配置、灵魂、记忆、推理方言引擎、插件管理、会话持久化
├── net/                       OpenAI SSE 客户端、工具目录、MCP、域名与远程访问、电话/设备工具
├── service/                   前台服务、MCP HTTP 服务端、终端与虚拟屏服务
└── ui/                        Compose 界面：对话、设置、灵魂、思考强度、上下文、连接器、域名…
showerclient/                  后台虚拟屏客户端模块（移植，Apache-2.0，见许可证）
```

## 许可证（多协议）

本项目**按作用域分模块授权**，不是单一协议，详见 **[LICENSE-SCOPE.md](LICENSE-SCOPE.md)**：

| 范围 | 许可证 |
|---|---|
| 应用原创代码、构建脚本、技能/连接器数据 | **GPL-3.0-or-later**（[LICENSE](LICENSE)） |
| `showerclient/` 移植模块（源自 ZorvAI） | **Apache-2.0** |
| 文档 | **CC BY-4.0** |
| 内嵌 Linux 二进制（bash / proot / Alpine / busybox…） | **各自原协议**（GPL-3.0 / GPL-2.0 / MIT / X11） |
| 第三方依赖（AndroidX / Compose / OkHttp / Shizuku / Bouncy Castle…） | **Apache-2.0 / MIT / Bouncy Castle** |
| 「Seltran mo / Seltran mo」名称与图标 | **保留商标权，不随代码授权** |

全部第三方组件、版本、协议与源码获取方式见 **[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)**；协议全文在 `LICENSES/`。

选择 GPL-3.0 作为主体，是因为 APK 内随包分发 `bash 5.3.9`（GPL-3.0-or-later）与 PRoot（GPL-2.0+），Apache-2.0 无法覆盖这一事实；而 Apache-2.0 依赖可单向并入 GPLv3，方向成立。

## 注意

- 模拟器访问本机 Ollama 用 `http://10.0.2.2:11434/v1`；真机用电脑局域网 IP
- App 内图标、配色、命名均为原创设计；第三方服务图标仅用于标识所对接的服务
- Fork 后必须更换应用名与图标（商标不在 GPL 授权范围内）
