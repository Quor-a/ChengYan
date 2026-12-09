package com.seltran.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seltran.ui.components.SeltranMark
import com.seltran.ui.components.SettingsCard
import com.seltran.ui.components.SettingsGroupTitle
import com.seltran.ui.components.SettingDivider
import com.seltran.ui.components.SettingNavRow
import com.seltran.ui.theme.AccentInk
import com.seltran.ui.theme.AccentSoft
import com.seltran.ui.theme.Card
import com.seltran.ui.theme.Ink
import com.seltran.ui.theme.Ink2
import com.seltran.ui.theme.Ink3
import com.seltran.ui.theme.Ink4

/**
 * 「关于」中心页 —— v1.9.76 重做。
 *
 * 为什么拆：旧版把「关于 + 许可范围 + 构建信息 + 27 个开源组件」全塞在一屏里，
 * 用户的原话是「整块屏幕全部把开源占了」—— 想看的版本号被埋在顶部，
 * 想签的协议根本没有入口。许可清单是**合规证据**，需要，但不该跟"关于"抢同一个屏幕。
 *
 * 现在：这一页只回答「这是什么版本、有哪些协议入口、去哪看源码」；
 * 开源许可、用户协议、隐私说明各自是子页，各自滚动。
 */
@Composable
fun AboutSeltranContent(
    onOpenTerms: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenUpdate: () -> Unit,
) {
    val ctx = LocalContext.current
    val pm = ctx.packageManager
    val ver = remember { runCatching { pm.getPackageInfo(ctx.packageName, 0) }.getOrNull() }
    val appInfo = remember { runCatching { pm.getApplicationInfo(ctx.packageName, 0) }.getOrNull() }
    val abi = remember { android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty() }
    val lic = remember { licenseCatalog() }

    fun open(url: String) {
        runCatching {
            ctx.startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {

        // ═══ 品牌卡：图标 + 名称 + 版本，一屏之内必须看到 ═══
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = Card) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SeltranMark(72.dp)
                Spacer(Modifier.height(12.dp))
                Text("Seltran", fontSize = 20.sp, color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(3.dp))
                Text(
                    "v${ver?.versionName ?: "?"}",
                    fontSize = 11.sp, color = Ink3,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        // ═══ 版本与更新：v1.0.0 起有在线更新检测（GitHub Releases 公开接口） ═══
        SettingsGroupTitle("版本")
        SettingsCard {
            SettingNavRow(
                "检查更新",
                "当前 v${ver?.versionName ?: "?"} · 发布渠道 GitHub Releases",
                onClick = onOpenUpdate,
            )
        }

        // ═══ 协议与许可：三个入口，各自独立成页 ═══
        SettingsGroupTitle("协议与许可")
        SettingsCard {
            SettingNavRow("用户协议", "使用条款、AI 输出与设备权限的责任边界", onClick = onOpenTerms)
            SettingDivider()
            SettingNavRow("隐私说明", "数据存在哪、会发给谁、怎么删", onClick = onOpenPrivacy)
            SettingDivider()
            SettingNavRow(
                "开源许可",
                "${lic.inApkCount} 个组件 · ${lic.licenseKinds} 种许可证",
                onClick = onOpenLicenses,
            )
        }

        // ═══ 本机信息：排查问题用，三条就够 ═══
        SettingsGroupTitle("本机信息")
        SettingsCard {
            BuildRow("包名", ctx.packageName)
            SettingDivider()
            BuildRow("目标 SDK", (appInfo?.targetSdkVersion ?: 0).toString())
            SettingDivider()
            BuildRow("设备 ABI", abi.ifBlank { "通用" })
        }

        // ═══ 源码与授权：合规义务的出口，放最下面但必须存在 ═══
        SettingsGroupTitle("源码与授权")
        SettingsCard {
            SettingNavRow(
                "GitHub 仓库", "github.com/Quor-a/ChengYan",
                onClick = { open("https://github.com/Quor-a/ChengYan") },
            )
            SettingDivider()
            SettingNavRow(
                "许可证清单文件", "LICENSE-SCOPE.md · THIRD-PARTY-NOTICES.md",
                onClick = { open("https://github.com/Quor-a/ChengYan/blob/main/LICENSE-SCOPE.md") },
            )
        }

        Spacer(Modifier.height(18.dp))
        Text(
            "应用代码以 GPL-3.0-or-later 授权，虚拟屏模块为 Apache-2.0，文档为 CC BY 4.0。\n" +
                "「Seltran」名称与图标为保留商标权，不随代码许可证授权 —— fork 请改名换标。",
            fontSize = 10.sp, color = Ink4, lineHeight = 15.sp,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Text(
            "© 2026 Quor-a",
            fontSize = 10.sp, color = Ink4,
            modifier = Modifier.padding(start = 4.dp, top = 6.dp),
        )
        Spacer(Modifier.height(24.dp))
    }
}

/* ==================== 用户协议 ==================== */

/** 用户协议正文版本与日期：条款实质变化时改这两行，并同步 docs/ 里的 md。 */
private const val TERMS_VERSION = "1.0"
private const val TERMS_DATE = "2026-12-09"

/**
 * 用户协议页。
 *
 * 写法取向：**先说清这个 App 到底替你做了什么、哪些事必须你自己负责**，
 * 不堆「本公司保留最终解释权」这类空话。真正需要用户知道的有三条：
 *  ① 没有我方服务器，模型调用直接连你配的服务商；
 *  ② Shizuku / root / 无障碍 / 脚本匣 这类能力的权限等级等同于设备 shell；
 *  ③ AI 输出不保证正确，专业领域必须自行核验。
 */
@Composable
fun TermsContent() {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 2.dp),
    ) {
        Text("Seltran 用户协议", fontSize = 17.sp, color = Ink, fontWeight = FontWeight.SemiBold)
        Text(
            "版本 $TERMS_VERSION · 生效日期 $TERMS_DATE",
            fontSize = 11.sp, color = Ink4,
            modifier = Modifier.padding(top = 3.dp),
        )

        // 摘要：三条必须被看见的
        Spacer(Modifier.height(12.dp))
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = AccentSoft) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                Text("三句话版本", fontSize = 11.sp, color = AccentInk, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                listOf(
                    "Seltran 是本地客户端，没有我方服务器；模型请求直接发给你自己配置的服务商。",
                    "Shizuku / root / 无障碍 / 终端 / 脚本匣 的权限等级等同于设备 shell，误用可能丢数据。",
                    "AI 输出不保证正确，医疗、法律、金融等专业判断必须由你或专业人士复核。",
                ).forEach { line ->
                    Row(Modifier.padding(top = 3.dp)) {
                        Box(
                            Modifier.padding(top = 7.dp).size(4.dp)
                                .background(AccentInk, CircleShape),
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(line, fontSize = 11.sp, color = Ink2, lineHeight = 17.sp)
                    }
                }
            }
        }

        DocSection(
            "1", "协议的范围",
            "本协议是你与 Seltran 作者（下称「我们」）之间关于使用本应用的约定。安装、启动或继续使用即视为接受；" +
                "不接受请停止使用并卸载。" +
                "本应用以自由软件形式发布，源代码以 GPL-3.0-or-later 授权（见「开源许可」），" +
                "**该许可证授予你的权利不因本协议而减少**；本协议约束的是使用行为与责任分配，不改变授权。",
        )
        DocSection(
            "2", "服务性质：本地应用，没有我方服务器",
            "本应用是安装在你设备上的客户端，我们不运营任何中转或存储你对话内容的服务器。" +
                "对话、文件、脚本产物默认保存在本机应用私有目录。" +
                "AI 能力由你自行配置的第三方服务（如 DeepSeek、OpenAI、硅基流动、自建 Ollama 等）提供，" +
                "你与该服务商之间另成立服务关系，适用其条款与隐私政策。",
        )
        DocSection(
            "3", "账号、密钥与费用",
            "本应用不设账号体系，不收集你的手机号或邮箱。API Key 由你自备并保存在本机。" +
                "模型调用产生的费用由对应服务商按其计费规则向你收取，与我们无关；" +
                "请自行留意用量，本应用显示的 token / 费用仅为估算。",
        )
        DocSection(
            "4", "AI 输出的性质",
            "生成内容由模型产生，**可能存在事实错误、过时信息或看似合理的编造**。" +
                "你应自行核验后再使用。" +
                "本应用不构成医疗、法律、税务、投资等专业服务，相关决策请咨询持牌专业人士。" +
                "涉及人身安全、财产处置、医疗用药等后果严重的场景，不得仅依赖 AI 输出。",
        )
        DocSection(
            "5", "设备权限与高风险能力（请重点阅读）",
            "为了把系统能力接进对话，本应用提供多条高权限通道：\n" +
                "· Shizuku / root / 无线或 USB ADB：以 shell(2000) 或 root(0) 身份执行命令；\n" +
                "· 无障碍服务、悬浮窗、后台虚拟屏：读取屏幕内容、代替你点击与跳转；\n" +
                "· 终端（Alpine + PRoot）、SeltranShell、脚本匣（seltranbox 的 shell.exec / files / net）：" +
                "可在设备上执行任意命令、读写任意路径、发起任意网络请求。\n" +
                "这些能力的权限等级**等同于这台设备上的 shell**。AI 生成的命令、脚本或自动化流程" +
                "可能删除文件、改坏系统设置、触发封号或产生费用，且不一定每次都能被你及时拦住。" +
                "请自行备份重要数据，并在授权前确认你理解该能力的作用范围。" +
                "因使用这些能力造成的设备损坏、数据丢失或第三方纠纷，由你自行承担。",
        )
        DocSection(
            "6", "自动化与第三方平台规则",
            "抓包、爬虫、浏览器自动化等功能会以你的身份访问第三方服务。" +
                "目标站点的服务条款、robots 约定、访问频率限制与账号规则仍然适用，" +
                "是否合规由你判断并承担后果。请勿用于绕过付费墙、风控或访问控制。",
        )
        DocSection(
            "7", "禁止用途",
            "你不得利用本应用从事违法活动，包括但不限于：侵害他人合法权益、未经授权访问他人设备或数据、" +
                "制作传播违法信息、攻击或干扰网络服务、规避技术保护措施、" +
                "以及其他违反你所在司法辖区强制性规定的行为。",
        )
        DocSection(
            "8", "内容与知识产权",
            "你输入的内容归你所有；你需保证有权将其提供给所选的模型服务商处理。" +
                "本应用代码按 GPL-3.0-or-later 授权，第三方组件按各自许可证授权（见「开源许可」）。" +
                "「Seltran」名称与图标为保留商标权：分发衍生版本时必须改名换标。",
        )
        DocSection(
            "9", "免责与责任限制",
            "本应用按「现状」提供，不作任何明示或默示担保，包括适销性、特定用途适用性与不侵权。" +
                "在法律允许的最大范围内，对于因使用或无法使用本应用导致的间接损失、数据丢失、" +
                "利润损失或第三方索赔，我们不承担责任。" +
                "本条不排除依法不得排除的责任。",
        )
        DocSection(
            "10", "协议变更与终止",
            "条款随版本更新调整，实质性变更会更新上方的版本号与生效日期，并在版本说明中标注。" +
                "变更后继续使用视为接受；你可以随时卸载以终止本协议。",
        )
        DocSection(
            "11", "联系我们",
            "问题、漏洞与授权疑问请走仓库 Issues：github.com/Quor-a/ChengYan/issues。" +
                "涉及安全漏洞请勿公开提交，先在 Issue 里说明以取得私下联系方式。",
        )

        Spacer(Modifier.height(20.dp))
        Text(
            "本文档与仓库 docs/ 目录下的协议文本同源，如有出入以应用内版本为准。",
            fontSize = 10.sp, color = Ink4, lineHeight = 15.sp,
        )
        Spacer(Modifier.height(24.dp))
    }
}

/* ==================== 隐私说明 ==================== */

/**
 * 隐私说明。
 *
 * 关键是把「数据到底去哪了」讲成可核对的事实：本机路径、请求目标、留存期限，
 * 而不是「我们重视您的隐私」这类无法验证的表述。没有服务器这件事本身就是最强的隐私设计。
 */
@Composable
fun PrivacyContent() {
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 2.dp),
    ) {
        Text("隐私说明", fontSize = 17.sp, color = Ink, fontWeight = FontWeight.SemiBold)
        Text(
            "适用于 v1.0.0 及以后版本",
            fontSize = 11.sp, color = Ink4,
            modifier = Modifier.padding(top = 3.dp),
        )

        Spacer(Modifier.height(12.dp))
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp), color = AccentSoft) {
            Text(
                "一句话：我们没有服务器。你的对话只会发给你自己填的那个模型服务商；" +
                    "其余数据都在这台设备上，卸载即消失。",
                fontSize = 12.sp, color = Ink2, lineHeight = 19.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            )
        }

        DocSection(
            "1", "只存在本机的数据",
            "以下内容写入应用私有目录（/data/user/0/${ctx.packageName}/），其他应用无法读取，" +
                "也不会自动上传：\n" +
                "· 模型配置与 API Key（SharedPreferences / DataStore）\n" +
                "· 对话记录、灵魂与记忆、用户画像\n" +
                "· 工作区文件、文档产物、脚本包与运行产物\n" +
                "· 抓包 HAR、调试日志、崩溃记录",
        )
        DocSection(
            "2", "会离开设备的数据",
            "只有三类，且都由你的操作触发：\n" +
                "① 你发送的对话内容与工具定义 → 发给你配置的模型服务商；\n" +
                "② 你或 AI 主动调用的联网工具（网页搜索、HTTP 请求、连接器、MCP）→ 发给对应站点；\n" +
                "③ 你开启了「域名与远程连接」并对外发布服务时，访问者会连到你的设备。\n" +
                "除此之外没有遥测、没有埋点、没有崩溃上报服务。",
        )
        DocSection(
            "3", "权限与用途",
            "每个权限都只为一件具体的事申请：\n" +
                "· 网络：调用模型与你指定的接口\n" +
                "· 通知：AI 回复完成、提醒到点\n" +
                "· 无障碍：读取屏幕文本、执行返回/主页等全局动作（可在设置里随时关）\n" +
                "· 悬浮窗 / 前台服务：后台虚拟屏、悬浮宠物、保活\n" +
                "· 存储（SAF）：读写你明确选择的工作区目录\n" +
                "· Shizuku / root / ADB：仅在你主动授权并配置后使用，不授权不影响普通对话",
        )
        DocSection(
            "4", "日志与抓包",
            "抓包代理只监听本机 127.0.0.1，HAR 文件保存在应用私有目录，不会自动外发；" +
                "你可以随时在抓包面板清空，或直接删除文件。" +
                "HAR 里包含完整请求头与正文（这是它有用的前提），其中可能有 Cookie 与令牌，" +
                "分享前请自行脱敏。",
        )
        DocSection(
            "5", "第三方",
            "模型服务商、连接器与 MCP 服务各自按其隐私政策处理你的数据，" +
                "本应用无法替它们承诺。使用前请阅读对应服务的条款。" +
                "内置的开源组件清单见「开源许可」。",
        )
        DocSection(
            "6", "删除与导出",
            "卸载应用即删除全部本地数据（含 API Key 与对话）。" +
                "只想清聊天记录可在对话列表删除会话；工作区文件可在文件管理里删除；" +
                "备份与恢复入口在「外观与对话」。",
        )
        DocSection(
            "7", "未成年人",
            "本应用面向具备完全民事行为能力的用户。未成年人应在监护人指导下使用，" +
                "尤其不要自行开启 shell / root 类高权限通道。",
        )
        DocSection(
            "8", "变更",
            "隐私实践发生变化时会更新本页与版本说明。",
        )

        Spacer(Modifier.height(20.dp))
        Text(
            "上述路径与行为都能在源码中核对：本应用以 GPL-3.0-or-later 发布，" +
                "仓库地址 github.com/Quor-a/ChengYan。",
            fontSize = 10.sp, color = Ink4, lineHeight = 15.sp,
        )
        Spacer(Modifier.height(24.dp))
    }
}

/** 条款小节：序号 + 标题 + 正文（正文允许换行分段）。 */
@Composable
private fun DocSection(no: String, title: String, body: String) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Text(
            no, fontSize = 11.sp, color = AccentInk, fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.widthIn(min = 18.dp).padding(top = 2.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = Ink, fontWeight = FontWeight.Medium)
            Text(
                body, fontSize = 12.sp, color = Ink2, lineHeight = 19.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}
