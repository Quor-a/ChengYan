# 第三方组件与许可证清单（THIRD-PARTY NOTICES）

本文件列出 Seltran **实际随包分发**与**编译期使用**的全部第三方构件，并交代各自许可证与合规义务。
作用域划分见 `LICENSE-SCOPE.md`；协议全文见 `LICENSES/`。
应用内同一份清单在「设置 → 关于 Seltran → 开源许可」里逐项可查（两处由同一份数据派生）。

对应版本：Seltran **v1.0.0**（versionCode 84）。清单本身是逐项审计的结论（审计时版本为 1.9.79 系列），
此后 `1.9.80 → 1.0.0` 未新增或移除任何第三方构件，因此内容原样保留、无需重新核对。

---

## 0. 核对方法与本版补录

清单不是照抄上一版改文案，而是**拆开 release APK 反查**：

1. `unzip` 出 `classes*.dex`，按包名前缀统计命中数（`Lorg/apache/poi/`、`Lorg/apache/xmlbeans/`、
   `Lcom/github/virtuald/`、`Lorg/eclipse/jdt/` …），确认「解析到」与「真进包」是两回事；
2. `assets/` 逐个读文件头（许可声明、版本常量），`lib/` 逐个看 `.so`，`res/font/` 检查自带字体；
3. 与 Gradle 依赖树（`:app:dependencies --configuration releaseRuntimeClasspath`）交叉比对。

**v1.9.79 补录 12 项此前完全没登记的构件**（都在包里，此前两份文档都漏了）：

| 构件 | 位置 | 协议 |
|---|---|---|
| PDF.js 3.11.174 | `assets/docs/pdf.min.js`、`pdf.worker.min.js`、`cmaps/`、`standard_fonts/` | Apache-2.0 |
| Mammoth.js | `assets/docs/mammoth.js` | BSD-2-Clause |
| SheetJS（xlsx） | `assets/docs/xlsx.full.min.js` | Apache-2.0 |
| Liberation Sans | `assets/docs/standard_fonts/` | SIL OFL 1.1 |
| Noto Sans SC | `res/font/notosanssc.otf`（8.3 MB） | SIL OFL 1.1 |
| R8 / D8 | `assets/libs/common/d8_dex.jar` | BSD-3-Clause |
| Eclipse JDT 编译器（ECJ） | `assets/libs/common/ecj_dex.jar` | EPL-2.0 |
| Apache POI / poi-ooxml / poi-ooxml-lite | dex | Apache-2.0 |
| Apache XMLBeans 5.2.0 | dex | Apache-2.0 |
| Apache Commons（io / compress / codec / math3 / collections4） | dex | Apache-2.0 |
| SparseBitSet / Log4j API / StAX API | dex | Apache-2.0 |
| androidx.webkit 1.9.0 | dex | Apache-2.0 |

同时确认 `com.github.virtuald:curvesapi` **不在包内**（依赖树里有，R8 已裁掉，dex 零命中）——
「依赖树有」不等于「随包分发」，这类条目写进清单反而是错的。

---

## 1. 自有 / 借鉴代码

| 构件 | 来源 | 协议 | 处理方式 |
|---|---|---|---|
| `:showerclient` 后台虚拟屏客户端（app_process 服务 + AIDL + H.264 视频流） | 本项目自有代码 | Apache-2.0 | 随模块内置，依赖已裁剪并集成到 `com.seltran` |
| `:kaleidobox` 万花筒沙盒 | 本项目自有代码 | GPL-3.0-or-later | 随主体授权 |
| 虚拟屏悬浮窗 / 内网穿透（UPnP IGD、NAT-PMP、mDNS）实现思路 | 同类公开实现与协议规范（UPnP-IGD、RFC 6886、RFC 6762） | 协议规范无版权限制 | 独立以 Kotlin 重写，未复制源码 |
| MCP 服务端（对外 HTTP 通道） | MCP 规范 2025-03-26 | 规范本身无版权限制 | 按规范自实现 |
| 技能剧本 / 连接器清单 / 图标内置方案 | 本项目原创 | GPL-3.0-or-later | — |

---

## 2. 运行库（编译进 dex，与应用同进程加载）

| 依赖 | 版本 | 协议 |
|---|---|---|
| Kotlin 标准库 / kotlinx-coroutines | 1.9.24 / 1.8.1 | Apache-2.0 |
| kotlinx-serialization-json | 1.6.3 | Apache-2.0 |
| Jetpack Compose（ui / foundation / material3 / graphics） | BOM 2024.05.00 | Apache-2.0 |
| androidx.compose.material:material-icons-extended | BOM 2024.05.00 | Apache-2.0 |
| AndroidX core-ktx / annotation / lifecycle / activity-compose | 1.13.1 · 1.7.1 · 2.7.0 · 1.9.0 | Apache-2.0 |
| AndroidX datastore / documentfile / webkit | 1.1.1 · 1.0.1 · 1.9.0 | Apache-2.0 |
| OkHttp / okhttp-sse / Okio（Square） | 4.12.0 | Apache-2.0 |
| Conscrypt Android（Google） | 2.5.2 | Apache-2.0 |
| Shizuku API / Provider / AIDL（RikkaApps） | 13.1.5 | Apache-2.0 |
| tabler-icons-android（DevSrSouza compose-icons） | 1.1.1 | MIT（`LICENSES/MIT.txt`） |
| Bouncy Castle bcprov / bcpkix | 1.70 | Bouncy Castle License（`LICENSES/Bouncy-Castle.txt`） |
| Rhino JavaScript 引擎（Mozilla） | 1.7.15 | MPL-2.0 |
| jsoup | 1.17.2 | MIT |
| Apache POI / poi-ooxml / poi-ooxml-lite | 5.2.5 | Apache-2.0 |
| Apache XMLBeans | 5.2.0 | Apache-2.0 |
| Apache Commons io / compress / codec / math3 / collections4 | 2.15.0 · 1.25.0 · 1.16.0 · 3.6.1 · 4.4 | Apache-2.0 |
| SparseBitSet | 1.3 | Apache-2.0 |
| Log4j API | 2.21.1 | Apache-2.0 |
| StAX API（JSR-173，`javax.xml.stream`） | 1.0.1 | Apache-2.0 |

义务：保留版权与许可证声明（Apache-2.0 §4），不得使用上游商标暗示背书。
MPL-2.0（Rhino）：对其**文件**的修改须以 MPL 公开；本项目未改动 Rhino 源码。

> **Rhino 版本注释（踩过的坑）**：rhino 1.7.14 的 `JavaMembers` 在类初始化阶段直接引用
> `javax.lang.model.SourceVersion`（Java SE 的 `java.compiler`），Android Dex 无此类，且常量池是
> 直接 Methodref，`try/catch` 兜不住 —— 任何脚本一进 `Context.enter()` 就
> `NoClassDefFoundError`。1.7.13 虽无该引用但模板字符串不插值。故锁 1.7.15。

---

## 3. 内置网页库与字体（assets / res，WebView 内运行，不进 dex）

| 构件 | 位置 | 版本 | 协议 |
|---|---|---|---|
| PDF.js（Mozilla） | `assets/docs/pdf.min.js`、`pdf.worker.min.js`、`cmaps/` | 3.11.174 | Apache-2.0 |
| Mammoth.js | `assets/docs/mammoth.js` | — | BSD-2-Clause |
| SheetJS（xlsx） | `assets/docs/xlsx.full.min.js` | — | Apache-2.0 |
| Mermaid | `assets/mermaid.min.js` | 10.9.1 | MIT |
| Liberation Sans | `assets/docs/standard_fonts/` | — | SIL OFL 1.1 |
| Noto Sans SC | `res/font/notosanssc.otf` | — | SIL OFL 1.1 |
| R8 / D8（Android SDK 构建工具） | `assets/libs/common/d8_dex.jar` | — | BSD-3-Clause |
| Eclipse JDT 编译器（ECJ） | `assets/libs/common/ecj_dex.jar` | 3.33.0 | EPL-2.0 |

**版本留空的原因**：这几项是上游的构建产物，包内没有可读的版本常量。填一个猜的数字比留空更糟。

**OFL 义务**：保留字体版权与许可声明；不得单独售卖字体；原作者保留字体名时，修改版本须改名。
本项目未修改字体文件。

**ECJ 的隔离方式（重要）**：EPL-2.0 与 GPL-3.0 **不兼容**，因此 ECJ 不编进 dex：
它以独立 jar 放在 `assets/libs/common/ecj_dex.jar`，运行时由独立类加载器载入、经封装接口调用，
不与主体代码静态链接（dex 内 `Lorg/eclipse/jdt/` 零命中，可自行验证）。
若你要做商用或闭源分发，这一条建议单独做法务确认。

---

## 4. 独立运行时（`app/src/main/assets/linux_env/`，聚合分发）

> 这些是以**独立可执行文件 / 根文件系统镜像**形式随 APK 分发的第三方程序，与本应用代码不链接、
> 不混同（mere aggregation），因此不改变 `LICENSE-SCOPE.md` 第 1 条的授权结论；
> 但**分发它们的二进制仍需遵守其自身协议**。

| 文件 | 内容 | 协议 | 源码获取 |
|---|---|---|---|
| `alpine-minirootfs-3.24.0-aarch64.tar` | Alpine Linux 3.24 最小根文件系统（含 BusyBox、musl libc、apk-tools 等） | 各包原协议；BusyBox **GPL-2.0**，musl **MIT**，apk-tools GPL-2.0 | 包内 `/lib/apk/db/installed` 逐条可查；Alpine：https://gitlab.alpinelinux.org/alpine ；BusyBox：https://busybox.net/downloads/ ；musl：https://musl.libc.org/ |
| `bash-5.3.9-r1.apk` | GNU Bash 5.3.9 | **GPL-3.0-or-later** | https://ftp.gnu.org/gnu/bash/ |
| `readline-8.3.3-r1.apk` | GNU Readline 8.3.3（bash 的行编辑依赖） | **GPL-3.0-or-later** | https://ftp.gnu.org/gnu/readline/ |
| `libncursesw-6.6_*.apk`、`ncurses-terminfo-base-6.6_*.apk` | ncurses 宽字符库与 terminfo 数据库 | X11 风格（`LICENSES/X11-ncurses.txt`） | https://invisible-island.net/ncurses/ |
| `libproot-loader.so` | PRoot loader（无 root 用户态 chroot） | **GPL-2.0-or-later** | https://proot-me.github.io/ · https://github.com/termux/proot |

GPL 二进制分发义务：提供或指明对应源码的获取方式（上表已给出）。GPL-2.0 组件为聚合分发，不并入本作品。

---

## 5. 素材（著作权与商标，不走代码许可）

| 资源 | 说明 | 权利状态 |
|---|---|---|
| 内置宠物形象「大肥鱼」（dsh-pet） | 悬浮宠物默认形象，经抽帧 / 缩放对齐 / spritesheet 合成 | **CC BY-NC-SA 4.0**（形象）/ MIT（代码）。作者 PC2005-cloud；原型「溟月」设计 上善无形；DeepSeek 版设计 ZipZipPipe。**不得商用**，衍生须署名并同协议共享：https://github.com/PC2005-cloud/dsh-pet |
| `assets/connector_icons/**` | 第三方服务品牌图标（连接器列表显示） | 商标与图形版权归各厂商；**仅作标识用途**，不随本项目授权，不得单独再分发 |
| `assets/connectors/*.json`、`app/src/main/java/com/seltran/data/skills/*.kt` | 连接器端点清单、技能实现 | 本项目原创，GPL-3.0-or-later |
| 应用图标 / 启动图 / 视觉体系（暖纸 × 墨色） | 本项目原创设计 | 本项目原创，GPL-3.0-or-later；「Seltran」名称为保留商标 |

---

## 6. 仅测试 / 仅调试，不进 release APK

| 依赖 | 版本 | 协议 | 说明 |
|---|---|---|---|
| JUnit 4 | 4.13.2 | EPL-1.0 | 单元测试 |
| org.json:json | 20231013 | JSON License（含「The Software shall be used for Good, not Evil」条款） | 仅 JVM 单测；`android.jar` 里 org.json 是 stub |
| androidx.compose.ui:ui-tooling | BOM 2024.05.00 | Apache-2.0 | 仅 `debugImplementation` |

---

## 7. 权利声明

```
Copyright (C) 2026 Quor-a and Seltran contributors

此程序是自由软件：你可以依自由软件基金会发布的 GNU 通用公共许可证
第 3 版（或你选择的任何更新版本）条款再分发和/或修改它。

此程序分发时希望它有用，但不提供任何担保，甚至不包含适销性或
特定用途适用性的默示担保。详见 GNU 通用公共许可证。

你应当已随此程序收到 GNU 通用公共许可证副本；若没有，见
https://www.gnu.org/licenses/
```

源码仓库：https://github.com/Quor-a/ChengYan
