package com.seltran.auto.ui

/**
 * 定时任务 / 工作流的**成套模板**。
 * 为什么要有模板：定时任务的「到点让 AI 做什么」是一个自由文本框，而用户面对空框时
 * 根本不知道该写多细 —— 写一句「提醒我喝水」和写一段结构化的指令，模型跑出来的
 * 结果差别非常大。所以这里给一批**开箱就是完整指令**的模板：点一下就把名称、
 * 指令、推荐时刻、推荐频率一起填好，用户只需要改几个词。
 */

/** 一条定时任务模板：名称 + 完整指令 + 推荐时间 + 推荐频率。 */
data class ScheduleTemplate(
    val key: String,
    val label: String,
    val title: String,
    val prompt: String,
    val hour: Int,
    val minute: Int,
    /** 推荐频率：DAILY / WEEKLY（WEEKLY 默认只勾当天）。 */
    val freq: String = "DAILY",
)

object ScheduleTemplates {

    /**
     * 模板指令都写成**自包含、带结构**的一段话：告诉 AI 要产出什么、按什么顺序、
     * 多长、信息不够时怎么办 —— 这些正是散装一句话里最容易漏掉的部分。
     */
    val all: List<ScheduleTemplate> = listOf(
        ScheduleTemplate(
            key = "brief",
            label = "每日简报",
            title = "每日简报",
            prompt = "帮我做今天的简报，按下面三段写，尽量短（10 行以内）：\n" +
                "1. 今天要关注的事：从我们最近的对话、我给过的安排里找出还没完成的；\n" +
                "2. 每件事的时间点与优先级，标出互相冲突的；\n" +
                "3. 一句话结论：今天最该先做的那一件。\n" +
                "信息不够就直接问我一个最关键的问题，不要编。",
            hour = 8,
            minute = 0,
        ),
        ScheduleTemplate(
            key = "agenda",
            label = "日程安排",
            title = "今天的安排",
            prompt = "看一下我今天的安排，按时间顺序列出来；标出冲突和空档；" +
                "然后给建议：先做哪件、哪件可以推到明天、哪件必须今天收尾。" +
                "最后用一个清单收尾，我照着做就行。",
            hour = 7,
            minute = 30,
        ),
        ScheduleTemplate(
            key = "weather",
            label = "天气穿着",
            title = "天气与穿着",
            prompt = "查一下今天的天气：最高/最低温、降水概率、风力、空气质量。" +
                "按我所在城市给穿衣建议和出行建议（要不要带伞、要不要早出门）。" +
                "最后用一句话概括今天出门要注意什么。",
            hour = 7,
            minute = 0,
        ),
        ScheduleTemplate(
            key = "news",
            label = "行业新闻",
            title = "行业新闻速览",
            prompt = "汇总过去 24 小时最值得关注的 5 条科技/行业新闻。" +
                "每条写两行：发生了什么（一句话）+ 为什么重要（一句话）。" +
                "最后给我的判断：哪一条会影响我手头正在做的事，具体影响在哪。",
            hour = 8,
            minute = 30,
        ),
        ScheduleTemplate(
            key = "water",
            label = "喝水提醒",
            title = "喝水",
            prompt = "提醒我喝水，顺便报一下现在几点。" +
                "如果记得我今天还有没做完的事，用一句话点出最该接着干的那件；" +
                "没有就别多说，一句话就够。",
            hour = 10,
            minute = 0,
        ),
        ScheduleTemplate(
            key = "focus",
            label = "回到正事",
            title = "回到正事上",
            prompt = "提醒我回到正事上。先用一句话说清现在最该做的那件事（结合我今天说过要做的事），" +
                "然后问我一句：要不要把这件拆成三步、现在先做第一步。",
            hour = 14,
            minute = 30,
        ),
        ScheduleTemplate(
            key = "review",
            label = "日终复盘",
            title = "今日复盘",
            prompt = "帮我做今日复盘，三段：\n" +
                "1. 今天完成了哪些事（从今天的对话里找，别凭空补）；\n" +
                "2. 哪件事拖得最久、可能卡在哪一步；\n" +
                "3. 明天最重要的三件事，按优先级排。\n" +
                "最后把第 3 点整理成能直接照着做的清单。",
            hour = 21,
            minute = 30,
        ),
        ScheduleTemplate(
            key = "sleep",
            label = "睡前收尾",
            title = "睡前收尾",
            prompt = "用三句话总结今天；列出明天最重要的三件事；" +
                "然后提醒我放下手机去睡觉。语气简短，不要长篇大论。",
            hour = 22,
            minute = 30,
        ),
        ScheduleTemplate(
            key = "weekly",
            label = "周末安排",
            title = "周末安排",
            prompt = "给我一个周六、周日两天的安排：结合我最近的对话和待办；" +
                "最多 6 件事，留出休息时间，别排满；每件事写清大概几点做、做多久。" +
                "最后说明哪一件如果没做成也不影响。",
            hour = 9,
            minute = 0,
            freq = "WEEKLY",
        ),
    )

    fun byKey(key: String): ScheduleTemplate? = all.firstOrNull { it.key == key }
}

/**
 * 一条工作流模板：给「新建」一条能直接跑的最小闭环（而不是一个空壳工作流）。
 * 之前点「新建」只得到「一个没有节点的工作流」，必须再让 AI 用 wf_create 生成节点，
 * 等于界面只能建壳。这里给几条带完整节点链的模板，选完就能点运行。
 */
data class WorkflowTemplate(
    val key: String,
    val label: String,
    val name: String,
    val trigger: String,
    val schedule: String,
    /** 节点 JSON（数组），交给 Workflow.fromJson 走同一条解析路径。 */
    val nodesJson: String,
)

object WorkflowTemplates {

    /** 顺序链的 next 全部自动串好；变量用 ${'$'}{...} 传递。 */
    private fun chain(vararg nodes: String): String = nodes.joinToString(",", "[", "]")

    val all: List<WorkflowTemplate> = listOf(
        WorkflowTemplate(
            key = "ai_notify",
            label = "AI 生成 + 通知",
            name = "AI 生成后推送通知",
            trigger = "manual",
            schedule = "",
            nodesJson = chain(
                """{"id":"n1","type":"ai","prompt":"用三句话总结今天最值得记住的一件事","out":"summary","next":"n2"}""",
                """{"id":"n2","type":"notify","title":"今日一句话","body":"${'$'}{summary}"}""",
            ),
        ),
        WorkflowTemplate(
            key = "http_notify",
            label = "取接口 + 通知",
            name = "接口数据变化提醒",
            trigger = "time",
            schedule = "daily:09:00",
            nodesJson = chain(
                """{"id":"n1","type":"http","url":"https://api.github.com/repos/torvalds/linux","method":"GET","out":"resp","next":"n2"}""",
                """{"id":"n2","type":"extract","op":"regex","text":"${'$'}{resp}","pattern":"stargazers_count[^0-9]+([0-9]+)","out":"stars","next":"n3"}""",
                """{"id":"n3","type":"notify","title":"仓库星数","body":"现在 ${'$'}{stars} 颗星"}""",
            ),
        ),
        WorkflowTemplate(
            key = "note_wait",
            label = "记录 + 延时 + 通知",
            name = "记一条备注再提醒",
            trigger = "manual",
            schedule = "",
            nodesJson = chain(
                """{"id":"n1","type":"note","text":"开始执行：记一条备注","next":"n2"}""",
                """{"id":"n2","type":"wait","ms":"1500","next":"n3"}""",
                """{"id":"n3","type":"notify","title":"已完成","body":"备忘记好了"}""",
            ),
        ),
    )

    fun byKey(key: String): WorkflowTemplate? = all.firstOrNull { it.key == key }
}
