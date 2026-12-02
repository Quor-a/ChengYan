# 第三方组件与许可证清单（THIRD-PARTY NOTICES）

本文件列出Seltran mo Seltran mo **实际随包分发**与**编译期使用**的全部第三方构件，并交代各自许可证与合规义务。
作用域划分见 `LICENSE-SCOPE.md`；协议全文见 `LICENSES/`。

对应版本：Seltran mo **v1.9.48**（versionCode 48）。

---

## 1. 移植 / 借鉴的上游源码

| 构件 | 上游 | 协议 | 处理方式 |
|---|---|---|---|
| `:showerclient` 后台虚拟屏客户端（app_process 服务 + AIDL + H.264 视频流，6 个 Kotlin 文件） | 作者另一项目 **ZorvAI**（github.com/Quor-a/ZorvAI） | Apache-2.0 | 保留原 namespace `com.ai.assistance.showerclient`；本仓库修改：依赖裁剪、集成到 `com.seltran.mo`，按 Apache-2.0 §4(b) 在此声明 |
| 虚拟屏悬浮窗 / 内网穿透（UPnP IGD、NAT-PMP、mDNS）实现思路 | 同类公开实现与协议规范（UPnP-IGD、RFC 6886、RFC 6762） | 协议规范无版权限制 | 独立以 Kotlin 重写，未复制源码 |
| MCP 服务端（对外 HTTP 通道） | MCP 规范 2025-03-26 | 规范本身无版权限制 | 按规范自实现 |
| 技能剧本 / 连接器清单 / 图标内置方案 | 本项目原创 | GPL-3.0-or-later | — |

---

## 2. Gradle 依赖（编译进 APK 的 dex / 资源）

### 2.1 随 APK 分发

| 依赖 | 版本 | 协议 |
|---|---|---|
| Kotlin 标准库 / kotlinx-serialization-json | 1.9.x / 1.6.3 | Apache-2.0 |
| kotlinx-coroutines-core / -android（`:showerclient`） | 1.8.1 | Apache-2.0 |
| Jetpack Compose BOM（ui / ui-graphics / material3 / foundation） | 2024.05.00 | Apache-2.0 |
| androidx.core:core-ktx | 1.13.1 | Apache-2.0 |
| androidx.lifecycle:runtime-ktx / viewmodel-compose | 2.7.0 | Apache-2.0 |
| androidx.activity:activity-compose | 1.9.0 | Apache-2.0 |
| androidx.compose.material:material-icons-extended | BOM 2024.05.00 | Apache-2.0 |
| androidx.datastore:datastore-preferences | 1.1.1 | Apache-2.0 |
| androidx.documentfile:documentfile | 1.0.1 | Apache-2.0 |
| OkHttp / okhttp-sse（Square） | 4.12.0 | Apache-2.0 |
| Conscrypt Android（Google） | 2.5.2 | Apache-2.0 |
| Shizuku API / Provider / AIDL（RikkaApps） | 13.1.5 | Apache-2.0 |
| tabler-icons-android（DevSrSouza compose-icons） | 1.1.1 | MIT（`LICENSES/MIT.txt`） |
| Bouncy Castle bcprov-jdk15on / bcpkix-jdk15on | 1.70 | Bouncy Castle License（`LICENSES/Bouncy-Castle.txt`） |

义务：保留版权与许可证声明（Apache-2.0 §4），不得使用上游商标暗示背书。

### 2.2 仅测试 / 仅调试，不进 release APK

| 依赖 | 版本 | 协议 | 说明 |
|---|---|---|---|
| JUnit 4 | 4.13.2 | Eclipse Public License 1.0 | 单元测试 |
| org.json:json | 20231013 | Public Domain（历史文本含「The Software shall be used for Good, not Evil」条款） | 仅 JVM 单测，解决 `android.jar` 中 org.json 为 stub |
| androidx.compose.ui:ui-tooling | BOM 2024.05.00 | Apache-2.0 | 仅 debugImplementation |

---

## 3. 内嵌 Linux 运行时（`app/src/main/assets/`，以独立进程聚合分发）

> 这些是以**独立可执行文件 / 根文件系统镜像**形式随 APK 分发的第三方程序，与本应用代码不链接、不混同（mere aggregation），因此不改变 `LICENSE-SCOPE.md` 第 1 条的授权结论；但**分发它们的二进制仍需遵守其自身协议**。

| 文件 | 内容 | 协议 | 源码获取 |
|---|---|---|---|
| `alpine-minirootfs-3.24.0-aarch64.tar.gz` | Alpine Linux 3.24 最小根文件系统（含 BusyBox、musl libc、apk-tools 等） | 各包原协议；BusyBox **GPL-2.0**，musl **MIT**，apk-tools GPL-2.0 | 包内 `/lib/apk/db/installed` 逐条可查；Alpine：https://gitlab.alpinelinux.org/alpine ；BusyBox：https://busybox.net/downloads/ ；musl：https://musl.libc.org/ |
| `linux_env/bash-5.3.9-r1.apk` | GNU Bash 5.3.9 | **GPL-3.0-or-later** | https://ftp.gnu.org/gnu/bash/ |
| `linux_env/libncursesw-6.6_p20260516-r0.apk` | ncurses 宽字符库 | X11 风格（`LICENSES/X11-ncurses.txt`） | https://invisible-island.net/ncurses/ |
| `linux_env/ncurses-terminfo-base-6.6_p20260516-r0.apk` | terminfo 数据库 | X11 风格 | 同上 |
| `linux_env/libproot-loader.so` | PRoot loader（无 root 用户态 chroot） | **GPL-2.0-or-later** | https://proot-me.github.io/ / https://github.com/termux/proot |
| `mermaid.min.js` | Mermaid 图表渲染（本地离线） | MIT | https://github.com/mermaid-js/mermaid |

GPL 二进制分发义务：提供或指明对应源码的获取方式（上表已给出）。GPL-2.0 组件为聚合分发，不并入本作品。

---

## 4. 数据与图形资源

| 资源 | 说明 | 权利状态 |
|---|---|---|
| `app/src/main/assets/connector_icons/**` | 第三方服务品牌图标（供连接器列表显示） | 商标与图形版权归各厂商；**仅作标识用途**，不随本项目授权，不得单独再分发 |
| `app/src/main/assets/connectors/*.json`、`cluster-skills/*.md` | 连接器端点清单、技能剧本 | 本项目原创，GPL-3.0-or-later |
| 应用图标 / 启动图 / 视觉体系（暖纸 × 墨色 × 陶土橙） | 本项目原创设计 | 本项目原创，GPL-3.0-or-later；「Seltran mo / Seltran mo」名称为保留商标 |

---

## 5. 权利声明

```
Copyright (C) 2026 Quor-a and Seltran mo contributors

此程序是自由软件：你可以依自由软件基金会发布的 GNU 通用公共许可证
第 3 版（或你选择的任何更新版本）条款再分发和/或修改它。

此程序分发时希望它有用，但不提供任何担保，甚至不包含适销性或
特定用途适用性的默示担保。详见 GNU 通用公共许可证。

你应当已随此程序收到 GNU 通用公共许可证副本；若没有，见
https://www.gnu.org/licenses/
```

源码仓库：https://github.com/Quor-a/Seltran mo
