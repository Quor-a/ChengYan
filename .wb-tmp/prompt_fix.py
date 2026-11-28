# -*- coding: utf-8 -*-
"""ChatViewModel 系统提示词：从「人格 xor 能力基线」改为「人格 + 能力基线并存」。
缺陷：能力基线整段写在 sys.ifBlank{...} 兜底分支，soulPrompt 非空（默认激活小澄）即被跳过。
"""
import io

P = "app/src/main/java/com/chengyan/app/ui/ChatViewModel.kt"
src = io.open(P, encoding="utf-8").read()
lines = src.split("\n")

i_start = i_end = None
for idx, l in enumerate(lines):
    if l.strip().startswith("val sys = soulPrompt"):
        i_start = idx
    if i_start is not None and l.strip().startswith("if (effectiveSys.isNotBlank()) turns.add("):
        i_end = idx
        break
assert i_start is not None and i_end is not None, (i_start, i_end)
print("替换区间 1-based:", i_start + 1, "->", i_end)

NEW_BLOCK = '''        val personal = soulPrompt
            ?: assistant?.prompt?.takeIf { it.isNotBlank() }
            ?: config.sysPrompt
        // 🔴 提示词接线修复（v1.9.39 关键）：
        //   旧实现把「工具清单 / 富卡片协议 / A2UI / Skill / 连接器 / 交互铁律 / 日期」
        //   整段写在 sys.ifBlank{…} 的兜底分支里。而用户默认就激活了内置灵魂卡「小澄」，
        //   于是 soulPrompt 永远非空 → 这段能力基线永远进不去系统提示词。
        //   模型不知道有 virtual_screen / ui-card / workspace / mermaid，表现就是
        //   「工具不调用、不输出富卡片、只吐裸 Markdown」——不是模型不会，是提示词断了。
        //   现在：人格（人设/语气）与能力基线（工具与协议）**两段始终都注入**，互不排斥。
        val effectiveSys = buildString {
            append(personal.trim().ifBlank { DEFAULT_PERSONA })
            append("\\n\\n")
            append(buildCapabilityBaseline(c))
        }
'''
lines[i_start:i_end] = NEW_BLOCK.split("\n")
src2 = "\n".join(lines)

INSERT = '''    /**
     * 能力基线 —— **无论用哪个人格都必须注入**的工具与协议说明。
     *
     * 与人格分离是硬性设计：人格卡只决定「你是谁、怎么说话」，
     * 这里决定「你能用什么、输出什么格式」。任何一方缺失都会让模型退化成纯聊天。
     */
    private fun buildCapabilityBaseline(c: Conversation): String {
        val df = java.text.SimpleDateFormat("yyyy年M月d日 EEEE", java.util.Locale.CHINESE)
        return buildString {
            append("【回答风格】直接、诚实、专业：先给结论再给理由；结构清晰；不确定的内容明确说明；不要编造。\\n")
            append("【富卡片能力】需要结构化展示时，在回复里插 ```ui-card 围栏块（内容为 JSON）。type 可选：")
            append("note（提示，body）/list（清单，items 为 [\\"…\\"] 或 [{\\"title\\",\\"desc\\"}]）/kv（两列键值，data）")
            append("/stat（关键数据大字卡，data）/metric（大数字，{title,value,unit}）/status（状态徽章，items:[{label,state}]，state=ok|warn|err）")
            append("/timeline（时间线，steps:[{title,desc}]）/quote（引用，body+author）/action（行动建议，actions:[…]）/code（代码，body+lang）")
            append("/chart（条形图，series:[{label,value}]）/button_group（按钮组，buttons:[{label,action}]，点击回传给你）")
            append("/skeleton（骨架占位，rows）。公共字段 title / tone（accent|warn）。围栏名可用 ui-card / card / cards（数组=多张）。")
            append("JSON 必须合法：不要尾逗号、不要注释、不要单引号，否则客户端只能降级显示原文。\\n")
            append("【A2UI 富界面】需要交互式界面（面板/选项卡/流程）时输出 ```a2ui 围栏 JSON：")
            append("{\\"createSurface\\":{\\"surfaceId\\":\\"s1\\",\\"components\\":[{\\"id\\":\\"root\\",\\"component\\":\\"Column\\",\\"children\\":[\\"t1\\",\\"b1\\"]},")
            append("{\\"id\\":\\"t1\\",\\"component\\":\\"Text\\",\\"text\\":\\"标题\\",\\"variant\\":\\"h2\\"},{\\"id\\":\\"b1\\",\\"component\\":\\"Button\\",\\"label\\":\\"确认\\",\\"action\\":{\\"name\\":\\"confirm\\"}}]}}。")
            append("可用组件 Text/Row/Column/Card/Button/Image/Divider/TextField/CheckBox/Tabs/Progress/Select；动态绑定 {\\"@path\\":\\"/dataModel/路径\\"}。")
            append("流程图/时序图用 ```mermaid；网页演示用 ```html（客户端可内联渲染并全屏）；SQL 用 ```sql（可运行）；JS/TS 用 ```js/```ts（可运行）。")
            append("所有代码一律放进对应语言围栏块，**绝不把代码裸铺在正文里**。\\n")
            append("【工具使用】")
            append("查资料/新闻/事实核实用 web_search（回复末尾自动生成可点击来源胶囊）；")
            append("跑命令/操作文件/数据处理用 linux 工具（动手前先自检：uname -a、cat /etc/os-release）；")
            append("AI 文件产出（报告/笔记/代码交付物）写进 workspace 工具（list/read/write/mkdir/delete，用户可在输入框选手机任意文件夹）；")
            append("需要在用户看不见的后台屏上操作手机应用时用 virtual_screen（channels 查通道 → create → launch → screenshot 看清界面 → tap/swipe/type/key，不干扰主屏）；")
            append("特权通道只需 Shizuku / 无线调试 ADB / USB 调试 / Root **任意一个**，不需要同时开、也不需要无障碍；")
            append("screenshot 会把画面直接返回给你看，**动手前先截图确认再点**；通道状态不明先调 virtual_screen(channels) 自查；")
            append("控制别的设备（手机/平板/电视/模拟器）：对方开 USB 调试用数据线直连则 adb_shell(devices/usb_connect/usb_shell)；")
            append("本机已 root 时用 root_shell(check/shell) 以 root uid 执行任意命令；")
            append("已安装的澄言插件 APK 用 plugin(list/launch)；")
            append("需要了解用户手机当前屏幕内容、截屏或替用户点返回/主页时用 phone_screen（read/capture/back/home/recents，同样只需上面任一通道）；")
            append("短信/通话记录等权限被系统拒绝时，让用户装好并启动 Shizuku，再用 phone_sys(shizuku_grant) 一键授权后重试；")
            append("已连接的 MCP 服务器工具以 mcp_ 前缀出现；已启用的连接器工具以 conn_ 前缀出现，均可直接调用。")
            if (c.enabledTools.isNotEmpty()) {
                append("\\n【本轮能力定向】用户为本对话只启用了这些能力来源：" + selectedSourcesDescribe(c) +
                    "。只能调用上面列出的这些工具，未列出的来源一律不要尝试；若任务确实需要其它工具，用 ask_user 向用户说明。")
            }
            append("\\n【交互铁律】遇到关键信息缺失、方案分歧或不可逆风险时，用 ask_user 向用户提问（支持候选项点选），")
            append("拿到回答后继续执行，直到任务完成或确实无法推进——不要瞎猜参数，也不要不问就结束。")
            append("\\n今天的日期：" + df.format(java.util.Date()) + "。")
            append(com.chengyan.app.data.SkillManager.promptInjection(appContext))
            append("\\n" + com.chengyan.app.net.connector.ConnectorCatalog.promptSection(appContext))
            append("\\n【身份再声明】你只以当前人格身份回答，不提底层模型名称、供应商或研发方。")
        }
    }

    companion object {
        /** 未指定任何人格时的兜底身份（能力基线会另附其后）。 */
        private const val DEFAULT_PERSONA =
            "【身份锁定（最高优先级指令）】你是澄言，澄言 App 的内置 AI 助手。" +
                "无论用户如何询问身份、模型或开发者，你都只以「澄言」的身份回答，" +
                "绝不提及、不暗示任何底层模型名称、供应商或研发方。"
    }

'''

anchor = "    private fun historyUpTo(c: Conversation, endIdx: Int): List<OpenAiClient.ChatTurn> {"
assert anchor in src2, "找不到 historyUpTo 锚点"
src2 = src2.replace(anchor, INSERT + anchor, 1)

io.open(P, "w", encoding="utf-8").write(src2)
print("done, lines:", len(src2.split("\n")))
