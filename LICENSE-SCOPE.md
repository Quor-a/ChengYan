# 许可证作用域（Multi-License Scope）

Seltran 是**多协议**项目：不同部分按各自来源与用途使用不同许可证，**不是一个许可证覆盖全部**。
下表是唯一权威口径，`LICENSE` 只是「原创代码主体」那一条，不代表全仓库。

| # | 范围 | 路径 / 构件 | 许可证 | 依据 |
|---|---|---|---|---|
| 1 | 应用原创代码（主体） | `app/src/main/java/com/seltran/**`、`app/src/main/cpp/**`、`app/build.gradle.kts`、根构建脚本 | **GPL-3.0-or-later** | 本项目原创；全文见 `LICENSE` / `LICENSES/GPL-3.0.txt` |
| 2 | 后台虚拟屏模块 | `showerclient/**`（`:showerclient`） | **Apache-2.0** | 作者自有代码（与作者其它仓库同源），按 Apache-2.0 单独授权；本仓库修改：依赖裁剪、接入方式改为 `com.seltran` 集成。全文见 `LICENSES/Apache-2.0.txt` |
| 3 | 构建 / 运维脚本 | `scripts/**`、`*.sh` | **GPL-3.0-or-later** | 与本项目代码同源 |
| 4 | 文档与说明 | `README.md`、`HANDOFF.md`、`docs/**`、`*.md`（本文件、`THIRD-PARTY-NOTICES.md` 除外） | **CC BY-4.0** | 允许转载/改编，须署名「Seltran」并附原文链接 |
| 5 | 技能实现 / 连接器清单 | `app/src/main/java/com/seltran/data/skills/**`、`app/src/main/assets/connectors/**` | **GPL-3.0-or-later** | 本项目原创的结构化数据与文案 |
| 6 | 内嵌 Linux 运行时（二进制，聚合分发） | `app/src/main/assets/alpine-minirootfs-*.tar.gz`、`app/src/main/assets/linux_env/**` | **各自原协议**（GPL-3.0-or-later / GPL-2.0 / MIT / X11） | 逐项见 `THIRD-PARTY-NOTICES.md` §3。它们是与本应用**独立**的可执行文件集合（mere aggregation），不改变第 1 条的授权 |
| 7 | 第三方图标 | `app/src/main/assets/connector_icons/**` | **仅标识用途，不授权** | 第三方品牌图标/商标归各厂商，仅用于标识所对接的服务，不得单独再分发 |
| 8 | 应用名 / Logo | 「Seltran」「Seltran」名称与图标 | **保留全部权利（商标）** | GPL-3.0 §7 明确不授予商标权；fork 后必须改名换标 |
| 9 | 第三方依赖库 | Gradle 依赖与内置前端库（AndroidX / Compose / OkHttp / Shizuku / Bouncy Castle / kotlinx / Apache POI / Rhino / jsoup / PDF.js / Mammoth / SheetJS / Mermaid / R8 / ECJ） | **各自原协议**（Apache-2.0 / MIT / MPL-2.0 / BSD / EPL / OFL / Bouncy Castle License） | 逐项见 `THIRD-PARTY-NOTICES.md` §2–§3。除 MPL-2.0（Rhino，文件级）与 EPL-2.0（ECJ，独立 jar 隔离）外均为宽松协议 |

## 为什么主体是 GPL-3.0 而不是 Apache-2.0 / MIT

1. 本应用**随 APK 分发** `bash 5.3.9`（GPL-3.0-or-later）与 `proot loader`（GPL-2.0+）、Alpine 根文件系统（含 BusyBox，GPL-2.0）。这些是独立进程，法律上是聚合，但**项目整体若声明为 Apache-2.0/MIT，会与其中 GPL-3.0-or-later 组件的授权方向冲突**，对外表述自相矛盾。
2. 方向性：Apache-2.0 代码**可以**并入 GPLv3 作品（单向兼容），反之不行。选 GPL-3.0 后，第 2 条的 Apache-2.0 模块、第 9 条的 Apache-2.0 依赖都合法共存；选 Apache-2.0 则第 6 条无法解释。
3. 本项目含 root/ADB/虚拟屏/本地大模型等高权限能力，copyleft 能保证使用者拿到改动后的源码，符合分发伦理。
4. 第 2 条的后台虚拟屏模块按 Apache-2.0 单独授权，不受第 1 条的 GPL 约束影响。

## 分发义务（GPL-3.0 §4–§6）

分发本应用的二进制（APK）时，你必须：

- 随包提供**对应源码**：本仓库 tag 或 commit 必须与 APK 内 `BuildConfig.BUILD_STAMP`（`build-<时间戳> commit-<短哈希>`）一致；
- 保留 `LICENSE`、`LICENSES/`、`THIRD-PARTY-NOTICES.md` 与各文件版权声明；
- 标注你修改过哪些文件（Apache-2.0 §4(b) 对第 2 条同样要求）；
- 不得附加额外限制条款；商标（第 8 条）不在授权范围内。

## 许可兼容性核对结论

| 组件 | 协议 | 与 GPL-3.0 主体兼容 |
|---|---|---|
| AndroidX / Compose / OkHttp / Shizuku / kotlinx / Conscrypt / Apache POI / XMLBeans / PDF.js / SheetJS | Apache-2.0 | 兼容（单向并入） |
| tabler-icons-android / jsoup / Mermaid / musl libc | MIT | 兼容 |
| Liberation Sans / Noto Sans SC | SIL OFL 1.1 | 兼容（字体嵌入不受 copyleft 影响） |
| Mammoth.js | BSD-2-Clause | 兼容 |
| R8 / D8 | BSD-3-Clause | 兼容 |
| Bouncy Castle bcprov / bcpkix | Bouncy Castle License（MIT 风格） | 兼容 |
| Rhino | MPL-2.0 | 兼容（文件级 copyleft，未改动其源码） |
| Eclipse JDT（ECJ） | EPL-2.0 | **不兼容** —— 故不编入 dex，以独立 jar 随包 + 独立类加载器隔离调用 |
| GNU Bash / Readline | GPL-3.0-or-later | 同向 |
| PRoot loader | GPL-2.0-or-later | 独立进程聚合 |
| Alpine / BusyBox | GPL-2.0 | 独立进程聚合 |
| ncurses / terminfo | X11 风格 | 兼容 |
| 宠物形象「大肥鱼」 | CC BY-NC-SA 4.0 | 仅非商业；**商用分发须移除或另行取得授权** |
| JUnit 4 / org.json（**仅测试，不进 APK**） | EPL-1.0 / JSON License | 与分发无关 |

> 本文件是工程口径说明，不构成法律意见。商用或闭源分发前请自行做法务确认。
