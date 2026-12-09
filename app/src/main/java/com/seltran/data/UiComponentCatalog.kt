package com.seltran.data

/**
 * 动态 UI 组件名册（从 CardSdk 能力面移植，只取"协议元数据"，不复用它的渲染实现）。
 * 为什么需要它：Seltran 原来只有十来个卡片类型 + A2UI 一套声明式画布，
 * 而 早期版本有 100+ 种组件（数据/布局/输入/动作/媒体/装饰/导航/流程…）。
 * 这层把它们的 **type 名、分类、说明、示例 JSON** 全套搬过来，作用是：
 *  1. 归一化：模型写的 `status`/`metric`/`line_chart`/`progress_bar` 这类同义名，
 *     先归到真实 type，再交给渲染层 —— 不再因为"名字不认"就退化成裸 JSON；
 *  2. 能力目录：提示词与 catalog 工具据此告诉 AI「哪些类型有原生长相、哪些只能降级」，
 *     让模型一次写对，而不是试探着写十几种叫法；
 *  3. 不认识的新类型也不丢内容：渲染层按通用卡（标题/正文/条目/键值/图表）兜底。
 */
object UiComponentCatalog {

    data class Spec(val type: String, val category: String, val desc: String, val sample: String)

    /** 全部分类名（用于分组展示与提示词分节）。 */
    val categoryLabels: Map<String, String> = mapOf(
        "input" to "输入交互",
        "layout" to "布局",
        "data" to "数据",
        "action" to "动作",
        "media" to "媒体",
        "decoration" to "装饰",
        "nav" to "导航",
        "flow" to "流程",
        "aiwrite" to "AI 生成",
    )

    val all: List<Spec> = listOf(
        Spec(
            "button", "input",
            """单个按钮，点击触发 command""",
            """{"type":"button","title":"开始","label":"点击我","command":"reply:你好","variant":"filled"}""",
        ),
        Spec(
            "toggle", "input",
            """开关，本地切换并回传 command""",
            """{"type":"toggle","label":"启用通知","checked":false,"command":"ui_toggle_notify"}""",
        ),
        Spec(
            "slider", "input",
            """滑块，拖动结束回传 command""",
            """{"type":"slider","label":"音量","value":50,"min":0,"max":100,"step":1,"unit":"%","command":"ui_set_volume"}""",
        ),
        Spec(
            "counter", "input",
            """计数器，±步进并持久化，回传 command""",
            """{"type":"counter","title":"计数","label":"数量","value":3,"min":0,"max":10,"step":1,"command":"ui_count"}""",
        ),
        Spec(
            "form", "input",
            """表单，填写后提交到 submitCommand""",
            """{"type":"form","fields":[{"key":"user","label":"用户名","placeholder":"输入"}],"submitCommand":"ui_submit"}""",
        ),
        Spec(
            "chips", "input",
            """标签多选/单选，变更回传 command""",
            """{"type":"chips","label":"选择","chips":["红","绿","蓝"],"selected":["红"],"multi":true,"command":"ui_chip"}""",
        ),
        Spec(
            "segmented", "input",
            """分段选择器，切换回传 command""",
            """{"type":"segmented","label":"主题","options":["浅色","深色"],"selectedIndex":0,"command":"ui_theme"}""",
        ),
        Spec(
            "rating", "input",
            """评分星，变更回传 command""",
            """{"type":"rating","label":"评分","max":5,"value":4,"command":"ui_rate"}""",
        ),
        Spec(
            "list", "input",
            """可选列表，选中回传 command""",
            """{"type":"list","items":[{"text":"选项A","sub":"说明","selected":false}],"selectable":true,"command":"ui_select"}""",
        ),
        Spec(
            "stat", "data",
            """关键指标卡（含涨跌趋势）""",
            """{"type":"stat","label":"用户","value":"1.2k","unit":"人","delta":"+5%","trend":"up"}""",
        ),
        Spec(
            "progress", "data",
            """进度条""",
            """{"type":"progress","label":"下载","value":60,"max":100,"suffix":"%"}""",
        ),
        Spec(
            "gauge", "data",
            """仪表盘（环形进度）""",
            """{"type":"gauge","label":"CPU","value":72,"max":100,"unit":"%"}""",
        ),
        Spec(
            "alert", "data",
            """告警横幅（info/warning/error/success）""",
            """{"type":"alert","severity":"warning","text":"磁盘空间不足 10%"}""",
        ),
        Spec(
            "table", "data",
            """表格""",
            """{"type":"table","headers":["名称","数量"],"rows":[["苹果","3"],["香蕉","5"]]}""",
        ),
        Spec(
            "chart", "data",
            """柱状/折线图（chart_type=bar|line）""",
            """{"type":"chart","chart_type":"bar","series":[{"label":"周一","value":3},{"label":"周二","value":5}]}""",
        ),
        Spec(
            "pie", "data",
            """饼图 / 占比环""",
            """{"type":"pie","segments":[{"name":"工作","value":40,"color":"#4CAF50"},{"name":"生活","value":60,"color":"#2196F3"}]}""",
        ),
        Spec(
            "radar", "data",
            """雷达图（多维 0~100）""",
            """{"type":"radar","axes":[{"name":"速度","value":80},{"name":"稳定","value":60}]}""",
        ),
        Spec(
            "heatmap", "data",
            """热力图（按周聚合）""",
            """{"type":"heatmap","values":[1,3,5,2,4,0,6],"weeks":12,"label":"活跃度"}""",
        ),
        Spec(
            "compare", "data",
            """左右对比""",
            """{"type":"compare","left_title":"方案A","left_points":["便宜","简单"],"left_positive":true,"right_title":"方案B","right_points":["强大"],"right_positive":false}""",
        ),
        Spec(
            "countdown", "data",
            """倒计时（目标时间）""",
            """{"type":"countdown","label":"距活动","target":"2026-12-31 23:59:59"}""",
        ),
        Spec(
            "timer", "data",
            """计时器，到点回传 command""",
            """{"type":"timer","seconds":30,"command":"ui_timer_done"}""",
        ),
        Spec(
            "media", "media",
            """图片/视频媒体""",
            """{"type":"media","mediaUrl":"https://example.com/a.png","mediaType":"image"}""",
        ),
        Spec(
            "mediaplay", "media",
            """音频/视频播放器""",
            """{"type":"mediaplay","mediaType":"audio","uri":"https://example.com/a.mp3","label":"播放"}""",
        ),
        Spec(
            "stream", "media",
            """流式日志行""",
            """{"type":"stream","lines":["第一行","第二行"]}""",
        ),
        Spec(
            "toolcall", "media",
            """工具调用状态卡""",
            """{"type":"toolcall","tool":"search","status":"running","progress":0.5,"message":"搜索中"}""",
        ),
        Spec(
            "carousel", "media",
            """轮播卡片""",
            """{"type":"carousel","slides":[{"title":"页1","body":"内容","color":"#FF9800"},{"title":"页2","body":"内容"}]}""",
        ),
        Spec(
            "note", "layout",
            """笔记 / 代码块（带语言高亮）""",
            """{"type":"note","body":"println(1)","lang":"kotlin"}""",
        ),
        Spec(
            "info", "layout",
            """信息文字块（可对齐）""",
            """{"type":"info","body":"这是一段说明文字","align":"start"}""",
        ),
        Spec(
            "expandable", "layout",
            """可折叠面板""",
            """{"type":"expandable","body":"展开内容","expanded":false}""",
        ),
        Spec(
            "tabs", "layout",
            """标签页""",
            """{"type":"tabs","tabs":[{"title":"概览","body":"内容"},{"title":"详情","body":"..."}],"selectedIndex":0}""",
        ),
        Spec(
            "steps", "layout",
            """步骤条""",
            """{"type":"steps","steps":[{"title":"下单","status":"done"},{"title":"发货","status":"active"}],"current":1}""",
        ),
        Spec(
            "timeline", "layout",
            """时间轴 / 时间线 / 历程：按时间顺序排列的事件节点（每个节点有时间 + 标题 + 状态）。用户说「时间线」「历程」「按时间排」「事件序列」「过程」都用这张；要排期跨度用 gantt，要倒计时用 countdown""",
            """{"type":"timeline","events":[{"time":"09:00","title":"起床","status":"done"},{"time":"12:00","title":"午饭","status":"active"}]}""",
        ),
        Spec(
            "kanban", "layout",
            """看板（多列）""",
            """{"type":"kanban","columns":[{"name":"待办","items":["任务1","任务2"]},{"name":"完成","items":["任务0"]}]}""",
        ),
        Spec(
            "todo", "layout",
            """待办清单（可勾选）""",
            """{"type":"todo","items":[{"text":"买菜","done":false}]}""",
        ),
        Spec(
            "actions", "action",
            """动作按钮组""",
            """{"type":"actions","actions":[{"label":"复制","command":"copy:文本"},{"label":"打开","command":"open:https://example.com"}]}""",
        ),
        Spec(
            "quickreply", "action",
            """快捷回复建议""",
            """{"type":"quickreply","replies":["好的","稍等","不行"],"multi":false}""",
        ),
        Spec(
            "quickaction", "action",
            """快捷动作（带图标）""",
            """{"type":"quickaction","actions":[{"label":"搜索","icon":"search","command":"ai:搜索最新新闻"}]}""",
        ),
        Spec(
            "yuanbao", "action",
            """链接回答跳转卡""",
            """{"type":"yuanbao","url":"https://yuanbao.tencent.com/abc"}""",
        ),
        Spec(
            "breadcrumb", "nav",
            """面包屑导航，点击层级触发 command""",
            """{"type":"breadcrumb","title":"路径","crumbs":[{"label":"首页","command":"screen:home"},{"label":"设置","command":"screen:settings"}]}""",
        ),
        Spec(
            "color", "decoration",
            """调色板，点击复制十六进制或触发 command""",
            """{"type":"color","title":"主题色","colors":["#FF5722","#2196F3","#4CAF50"],"label":"点击复制"}""",
        ),
        Spec(
            "tagcloud", "decoration",
            """标签云，按权重缩放字号""",
            """{"type":"tagcloud","title":"热门标签","tags":[{"label":"AI","weight":5,"command":"ai:讲讲AI"},{"label":"编程","weight":3,"command":"ai:编程技巧"}]}""",
        ),
        Spec(
            "badge", "decoration",
            """彩色徽章组""",
            """{"type":"badge","title":"成就","badges":[{"label":"新人","color":"#4CAF50","command":""},{"label":"活跃","color":"#FF9800"}]}""",
        ),
        Spec(
            "avatargroup", "decoration",
            """重叠头像组""",
            """{"type":"avatargroup","title":"在线成员","avatars":[{"name":"小明","url":"","command":"screen:profile"}]}""",
        ),
        Spec(
            "mermaid", "aiwrite",
            """AI 自写 Mermaid 图表（流程/时序/状态机/类图/思维导图/git 图等）""",
            """{"type":"mermaid","title":"流程图","source":"graph TD; A-->B; B-->C;"}""",
        ),
        Spec(
            "miniapp", "aiwrite",
            """AI 生成 Web 应用（HTML+JS+CSS）实时渲染为可交互页面""",
            """{"type":"miniapp","title":"计算器","html":"<button data-action='tap' data-bind='n'>点我</button>"}""",
        ),
        Spec(
            "htmlpreview", "aiwrite",
            """HTML 预览卡（气泡内渲染自写 HTML）""",
            """{"type":"htmlpreview","title":"预览","html":"<h3>你好</h3><p>这是 HTML 卡</p>"}""",
        ),
        Spec(
            "composite", "aiwrite",
            """组合卡：多子卡聚合（stack 堆叠 / tabs 标签页 / accordion 折叠）""",
            """{"type":"composite","layout":"stack","children":[{"type":"stat","label":"内存","value":"6G"},{"type":"progress","label":"下载","value":60}],"description":"系统概览"}""",
        ),
        Spec(
            "card", "layout",
            """通用卡片容器：多子卡聚合展示（等价 composite 的 stack 布局；与动态 UI 的 card 节点同名兼容，避免误写时落「未识别组件」）""",
            """{"type":"card","title":"系统概览","children":[{"type":"stat","label":"内存","value":"6G"},{"type":"progress","label":"下载","value":60}]}""",
        ),
        Spec(
            "keyvalue", "data",
            """键值对列表（详情页最常用，比表格更紧凑）""",
            """{"type":"keyvalue","title":"详情","items":[{"k":"版本","v":"1.1.3"},{"k":"大小","v":"385 MB"}]}""",
        ),
        Spec(
            "ring", "data",
            """环形进度（value/max，可带中心文案）""",
            """{"type":"ring","label":"完成度","value":0.68,"max":1,"caption":"68%","color":"#4CAF50"}""",
        ),
        Spec(
            "stackedbar", "data",
            """堆叠柱状图（多系列按分类堆叠）""",
            """{"type":"stackedbar","categories":["1月","2月"],"series":[{"name":"男","values":[20,30]},{"name":"女","values":[15,25]}]}""",
        ),
        Spec(
            "scatter", "data",
            """散点图（相关性分析）""",
            """{"type":"scatter","points":[{"x":1,"y":2,"label":"A"}],"xLabel":"X","yLabel":"Y"}""",
        ),
        Spec(
            "funnel", "data",
            """漏斗：有序多级的转化流失。与 gauge/progress 的区别：那俩是单值，funnel 是多级且能看每级掉多少。showRate 决定是否显示相对首级的留存率，hint 写本级流失原因；典型如注册漏斗、下单漏斗、招聘各环节通过率""",
            """{"type":"funnel","title":"注册转化","unit":"人","showRate":true,"steps":[{"name":"访问","value":10000},{"name":"注册","value":3200,"hint":"表单太长"},{"name":"验证","value":2800},{"name":"完成资料","value":1900},{"name":"激活","value":1450}]}""",
        ),
        Spec(
            "candlestick", "data",
            """K线图（金融行情）""",
            """{"type":"candlestick","candles":[{"o":10,"h":12,"l":9,"c":11,"t":"10-01"}]}""",
        ),
        Spec(
            "boxplot", "data",
            """箱线图（分布统计）""",
            """{"type":"boxplot","groups":[{"name":"A组","min":1,"q1":2,"median":3,"q3":4,"max":5}]}""",
        ),
        Spec(
            "speedometer", "data",
            """速度表（指针仪表 + 多区间配色）""",
            """{"type":"speedometer","value":85,"max":200,"label":"网速","unit":"Mbps","zones":["#4CAF50","#FFC107","#F44336"]}""",
        ),
        Spec(
            "sparkline", "data",
            """迷你趋势线（行内小图）""",
            """{"type":"sparkline","values":[1,4,2,7],"caption":"近 7 天","color":"#4CAF50"}""",
        ),
        Spec(
            "searchbox", "input",
            """搜索输入框，提交回传 command""",
            """{"type":"searchbox","label":"搜索","placeholder":"输入关键词","command":"ai:搜索","hint":"回车提交"}""",
        ),
        Spec(
            "poll", "input",
            """投票卡（选项 + 结果条 + 总数）""",
            """{"type":"poll","question":"选哪个？","options":[{"label":"A","count":10},{"label":"B","count":22}],"multi":false,"total":32,"command":"ui_vote"}""",
        ),
        Spec(
            "checklist", "input",
            """清单（勾选框 + 说明 + 完成度摘要）""",
            """{"type":"checklist","items":[{"text":"检查配置","done":true,"note":"已通过"}],"summary":"2/3 完成"}""",
        ),
        Spec(
            "accordion", "layout",
            """手风琴（多项各自独立展开）""",
            """{"type":"accordion","items":[{"title":"标题1","body":"内容1"}],"expandedIndex":0}""",
        ),
        Spec(
            "groupedlist", "layout",
            """分组列表（小标题分区）""",
            """{"type":"groupedlist","sections":[{"title":"今天","items":[{"text":"任务","sub":"说明","value":"3 项"}]}]}""",
        ),
        Spec(
            "tree", "layout",
            """树形层级（文件树 / 组织架构）""",
            """{"type":"tree","nodes":[{"label":"src","children":[{"label":"main.kt"}]}],"expandedDepth":2}""",
        ),
        Spec(
            "quote", "layout",
            """引述块（可署名、可标来源）""",
            """{"type":"quote","text":"引用内容","author":"某人","source":"某书"}""",
        ),
        Spec(
            "diff", "layout",
            """差异对比（增删行 + 统计）""",
            """{"type":"diff","file":"a.kt","additions":3,"deletions":1,"rows":[{"kind":"add","text":"新增行"},{"kind":"del","text":"删除行"}]}""",
        ),
        Spec(
            "flow", "flow",
            """流程图（节点 + 箭头，可点击）""",
            """{"type":"flow","direction":"vertical","nodes":[{"label":"开始","kind":"start"},{"label":"处理","kind":"process","desc":"执行中"},{"label":"结束","kind":"end"}]}""",
        ),
        Spec(
            "hierarchy", "flow",
            """层级流程（阶段分组）""",
            """{"type":"hierarchy","stages":[{"name":"准备","items":["调研","选型"],"color":"#4CAF50"},{"name":"执行","items":["开发","测试"]}]}""",
        ),
        Spec(
            "contact", "action",
            """联系人卡（头像 + 状态 + 快捷动作）""",
            """{"type":"contact","name":"小明","role":"后端工程师","status":"online","actions":[{"label":"发消息","icon":"chat","command":"ai:你好"}]}""",
        ),
        Spec(
            "product", "action",
            """商品卡（图 + 价 + 划线价 + 评分销量）""",
            """{"type":"product","name":"商品名","price":"99.00","originalPrice":"129.00","image":"https://a.png","rating":4.5,"sold":1234,"tag":"热销"}""",
        ),
        Spec(
            "schedule", "action",
            """日程卡（日期 + 时间 + 地点）""",
            """{"type":"schedule","event":"周会","date":"2026-10-06","time":"10:00-11:00","place":"3 楼会议室"}""",
        ),
        Spec(
            "filecard", "action",
            """文件卡（类型 + 大小 + 路径）""",
            """{"type":"filecard","name":"report.pdf","size":"2.4 MB","path":"/sdcard/report.pdf","mime":"application/pdf"}""",
        ),
        Spec(
            "achievement", "action",
            """成就卡（徽章 + 进度）""",
            """{"type":"achievement","name":"连续签到","desc":"已 7 天","icon":"🏆","progress":0.7}""",
        ),
        Spec(
            "weather", "action",
            """天气卡（当前 + 逐时预报）""",
            """{"type":"weather","city":"深圳","temp":"28","condition":"多云","icon":"⛅","humidity":"70%","hours":[{"t":"14时","v":"30℃","i":"☀️"}]}""",
        ),
        Spec(
            "map", "action",
            """地图卡（坐标 + 标记点）""",
            """{"type":"map","lat":22.54,"lng":114.05,"zoom":13,"markers":[{"lat":22.54,"lng":114.05,"label":"公司"}]}""",
        ),
        Spec(
            "qrcode", "media",
            """二维码（内容 + 尺寸 + 配色）""",
            """{"type":"qrcode","content":"https://example.com","size":180,"caption":"扫码打开","color":"#000000"}""",
        ),
        Spec(
            "gallery", "media",
            """图片网格（多图排列）""",
            """{"type":"gallery","images":[{"url":"https://a.png","caption":"图1"}],"columns":2,"aspectRatio":1.0}""",
        ),
        Spec(
            "terminal", "media",
            """终端输出（命令 + 行 + 退出码）""",
            """{"type":"terminal","command":"ls -la","lines":["total 32","drwxr-xr-x 2 root root"],"exitCode":0}""",
        ),
        Spec(
            "linklist", "nav",
            """链接列表（外链 / 文档）""",
            """{"type":"linklist","links":[{"label":"官方文档","url":"https://x.com","desc":"说明","icon":"link"}]}""",
        ),
        Spec(
            "pagination", "nav",
            """分页器（点页码触发 command）""",
            """{"type":"pagination","page":1,"total":5,"command":"ai:第 2 页"}""",
        ),
        Spec(
            "divider", "decoration",
            """分隔线（可带居中文字）""",
            """{"type":"divider","text":"或者","dashed":false}""",
        ),
        Spec(
            "gantt", "data",
            """甘特图：任务排期与跨度重叠（table 看值、gantt 看时间长度）""",
            """{"type":"gantt","title":"项目排期","unit":"day","total":7,"axisStart":"10/01","tasks":[{"name":"设计","start":1,"duration":2,"progress":100,"owner":"设计"},{"name":"开发","start":3,"duration":4,"progress":40}]}""",
        ),
        Spec(
            "invoice", "data",
            """账单/小票：明细 + 小计/折扣/合计（table 是中性表格，invoice 有金额语义）""",
            """{"type":"invoice","title":"10月账单","merchant":"云主机","currency":"¥","items":[{"name":"CPU 实例","qty":2,"price":"99.00","amount":"198.00"}],"subtotal":"198.00","discount":"-20.00","total":"178.00","paid":false}""",
        ),
        Spec(
            "currency", "data",
            """多币种换算：基准额 + 各币种汇率与涨跌（keyvalue 是属性表，currency 是换算表）""",
            """{"type":"currency","title":"1 元能换多少","base":"CNY","value":"1","rates":[{"code":"USD","symbol":"\$","rate":"0.1392","change":"up"},{"code":"EUR","symbol":"€","rate":"0.1281"}]}""",
        ),
        Spec(
            "clock", "data",
            """跨时区时刻对照：本地区刻 + 各城市偏移（回答「纽约现在几点」）""",
            """{"type":"clock","title":"此刻","current":"2026-10-05 14:30","format":"24h","zones":[{"city":"北京","offset":"+08:00","diff":"本机"},{"city":"纽约","offset":"-04:00","diff":"-12h"}]}""",
        ),
        Spec(
            "tracker", "data",
            """习惯打卡：逐天格子 + 连续天数（checklist 是待办清单，tracker 是已成 history 的格子）""",
            """{"type":"tracker","title":"10月阅读打卡","name":"阅读","days":["1","1","0","1","1","1","1"],"target":21,"streak":5}""",
        ),
        Spec(
            "scoreboard", "data",
            """体育比分板：主客队 + 比分 + 节次/时间/比赛状态。仅限体育比赛比分（用户说「比分」「几比几」「谁赢了」「主队客队」）；要「排名 / 排行 / top N」用 ranking，要「分组对比」用 compare""",
            """{"type":"scoreboard","title":"小组赛","home":"主队","homeScore":"2","away":"客队","awayScore":"1","period":"上半场","time":"45:00","status":"live"}""",
        ),
        Spec(
            "vocab", "aiwrite",
            """词汇卡：单词 + 音标 + 词性 + 释义 + 中英例句（背单词场景）""",
            """{"type":"vocab","title":"resilient","word":"resilient","phonetic":"/rɪˈzɪliənt/","pos":"adj","meaning":"有韧性的；受冲击后能快速恢复的","examples":[{"en":"She is resilient under pressure.","zh":"她在压力下很有韧性。"}],"tags":["性格","高频"]}""",
        ),
        Spec(
            "formula", "aiwrite",
            """公式卡：公式 + 变量释义（项目无 KaTeX，[^] 上标与 _下标_ 做极简渲染，其余原样）""",
            """{"type":"formula","title":"质能方程","expr":"E = m c^2","vars":[{"name":"E","desc":"能量"},{"name":"m","desc":"质量"}],"note":"光速平方约为 9e16"}""",
        ),
        Spec(
            "translate", "aiwrite",
            """翻译对照：源文/译文上下对照 + 备选译法（compare 是方案取舍，不是上下对照）""",
            """{"type":"translate","title":"翻译","srcLang":"英文","dstLang":"中文","src":"Good morning, everyone.","dst":"大家早上好。","alt":["各位早安。"]}""",
        ),
        Spec(
            "palette", "decoration",
            """色卡：一组色 + 每色用途名（color 是单色块，palette 是一整套配色）""",
            """{"type":"palette","title":"秋季配色","name":"陶土","colors":[{"name":"主色","hex":"#C96F4A"},{"name":"辅色","hex":"#E8C39E"},{"name":"底色","hex":"#F5EFE6"}],"copyable":true}""",
        ),
        Spec(
            "stopwatch", "input",
            """秒表（正计时累加，与 timer 的倒计时互补）""",
            """{"type":"stopwatch","title":"耗时","label":"本次翻页耗时","seconds":0,"command":"ui_stopwatch"}""",
        ),
        Spec(
            "barcode", "media",
            """条码卡：一维码观感 + 码字可复制（项目无条码库，只给原文不画假码）""",
            """{"type":"barcode","title":"商品条码","code":"6901234567892","format":"EAN13","caption":"扫码支付可识别"}""",
        ),
        Spec(
            "spacer", "decoration",
            """垂直间隔（调整节奏）""",
            """{"type":"spacer","height":16}""",
        ),
        Spec(
            "decision", "action",
            """AI 卡住时征询用户拍一个决定（收集约束，非推进对话）。与 quickreply 的区别：这个是解除 AI 的阻塞，allowCustom 必须为 true 以免用户被逼在给定选项里；典型如「退款退原卡还是余额」「要不要覆盖文件」""",
            """{"type":"decision","title":"需要你确认","question":"这笔 \$86.40 退到哪里？","context":"订单 #4821 已通过审核，退款方式会影响到账时间","required":true,"allowCustom":true,"customHint":"或者直接输入你的选择","options":[{"label":"退原卡","value":"refund_card","detail":"Visa ····4242，3-5 个工作日","recommended":true},{"label":"存账户余额","value":"store_credit","detail":"即时到账，不可提现"}]}""",
        ),
        Spec(
            "confirm", "action",
            """危险或不可逆操作前的最后一道闸（做/不做二元确认，默认焦点在取消）。与 decision 的区别：decision 是多选一的选择题，confirm 是安全闸门；删除文件、清空数据、付款这类操作都该用它""",
            """{"type":"confirm","title":"确认删除","message":"将永久删除 3 个文件，此操作不可撤销。","detail":"docs/a.md、docs/b.md、docs/c.md","confirmLabel":"删除","cancelLabel":"再想想","danger":true}""",
        ),
        Spec(
            "sankey", "data",
            """桑基图：表达流向（A 到 B 的量，可跨多层）。与 pie 的区别：pie 是占比无流向，sankey 有流向与链路；典型如用户来源→页面→转化行为、预算从部门到科目""",
            """{"type":"sankey","title":"用户流向","unit":"人","nodes":[{"id":"src","label":"搜索"},{"id":"home","label":"首页"},{"id":"pay","label":"支付"},{"id":"exit","label":"跳出"}],"links":[{"from":"src","to":"home","value":1200},{"from":"src","to":"exit","value":300},{"from":"home","to":"pay","value":420},{"from":"home","to":"exit","value":780}]}""",
        ),
        Spec(
            "waterfall", "data",
            """瀑布图：变化归因（从起点累加，每根柱是一个可正可负的增量）。与 bar/stackedbar 的区别：那俩是并列比较，waterfall 是累加推导；典型如预算vs实际差异拆解、利润变动归因、增长来源""",
            """{"type":"waterfall","title":"Q2 利润归因","unit":"万元","start":100,"steps":[{"label":"Q1","value":100,"isTotal":true},{"label":"新增客户","delta":35},{"label":"流失","delta":-18},{"label":"涨价","delta":12},{"label":"成本上涨","delta":-9},{"label":"Q2","value":120,"isTotal":true}]}""",
        ),
        Spec(
            "quadrant", "data",
            """四象限决策矩阵：两轴分档定位。与 radar 的区别：radar 是同维度多指标轮廓，quadrant 是两个维度分档；典型如优先级矩阵（影响×成本）、用户分群、风险评级""",
            """{"type":"quadrant","title":"功能优先级","xLabel":"开发成本","yLabel":"用户影响","axisMax":100,"quadrants":["低优先","快赢","战略","谨慎投入"],"items":[{"label":"离线模式","x":20,"y":90,"tag":"快赢"},{"label":"社交登录","x":35,"y":70,"tag":"快赢"},{"label":"AI 助手","x":85,"y":95,"tag":"战略"},{"label":"主题皮肤","x":25,"y":15,"tag":"低优先"}]}""",
        ),
        Spec(
            "matrix", "data",
            """逐维对照打分表（两个方案/实体在同一批指标上比高低，差值自动着色）。与 compare 的区别：compare 是左右两张卡并列（结构可不同），matrix 是同维度逐行打分；better 字段说明哪方向为优（high/low/null）""",
            """{"type":"matrix","title":"方案对比","leftLabel":"方案 A","rightLabel":"方案 B","showDiff":true,"unit":"ms","rows":[{"label":"平均延迟","left":"120","right":"80","better":"low"},{"label":"月费","left":"免费","right":"¥99","better":"low"},{"label":"可用区","left":"1","right":"3","better":"high"},{"label":"上线时间","left":"2026-01","right":"2026-04","better":null}]}""",
        ),
        Spec(
            "feed", "data",
            """事件流水：带时间戳的已发生事实（level: info/success/warning/error 决定圆点颜色，出错项一眼可见）。与 timeline 的区别：timeline 是计划里程碑（未来），feed 是已发生的事实流（日志/提交/账单变动）""",
            """{"type":"feed","title":"部署日志","source":"服务器","items":[{"time":"12:03:41","text":"构建成功","level":"success","actor":"ci"},{"time":"12:04:02","text":"拉取镜像耗时 8.2s","level":"info"},{"time":"12:04:15","text":"数据库迁移超时","level":"error","actor":"migrate"},{"time":"12:05:00","text":"已回滚到上一版本","level":"warning"}]}""",
        ),
        Spec(
            "graph", "data",
            """关系图：可多父可成环的任意图（与 tree/cardui 的树不同）。节点用显式网格坐标 col/row 摆放（缺省按出现顺序顺排），不做力导向布局以保证结果可预期；shape: node/service/db/queue；edge kind: flow/dep/back""",
            """{"type":"graph","title":"服务依赖","nodes":[{"label":"网关","col":0,"row":1,"shape":"service"},{"label":"订单","col":1,"row":0,"shape":"service"},{"label":"库存","col":1,"row":2,"shape":"db"},{"label":"消息队列","col":2,"row":1,"shape":"queue"}],"edges":[{"from":"网关","to":"订单","label":"HTTP"},{"from":"订单","to":"库存","label":"扣减","kind":"dep"},{"from":"订单","to":"消息队列","label":"投递","kind":"dep"}]}""",
        ),
        Spec(
            "section", "data",
            """分区明细：分组展示结构化内容（每组有小标题，组内才是键值对）。与 keyvalue 的区别：keyvalue 是单层平铺，本卡是多组分区（订单的商品/收货/支付三段明细）""",
            """{"type":"section","title":"订单 #4821","sections":[{"title":"商品","rows":[["机械键盘","¥499"],["键帽套装","¥159"]]},{"title":"收货","rows":[["收件人","张三"],["地址","杭州市西湖区…"]]},{"title":"支付","rows":[["方式","余额"],["实付","¥658"]]}]}""",
        ),
    )

    /** 同义名 → 真实 type（手滑写法 / 另一个通道的叫法）。 */
    val aliases: Map<String, String> = mapOf(
        "accordion_group" to "accordion",
        "achievements" to "achievement",
        "action_group" to "actions",
        "alert_banner" to "alert",
        "attachment" to "filecard",
        "audio" to "media",
        "avatars" to "avatargroup",
        "award" to "achievement",
        "badge_list" to "badge",
        "banner" to "alert",
        "bar_chart" to "chart",
        "barchart" to "chart",
        "board" to "kanban",
        "box" to "card",
        "button_group" to "actions",
        "buttongroup" to "actions",
        "buttons" to "actions",
        "calendar" to "schedule",
        "callout" to "info",
        "candlestick_chart" to "candlestick",
        "cards" to "card",
        "carousel_slides" to "carousel",
        "check_box" to "checklist",
        "checklist_items" to "checklist",
        "chip_list" to "chips",
        "clock_time" to "clock",
        "code_diff" to "diff",
        "code_qr" to "qrcode",
        "color_palette" to "palette",
        "color_picker" to "color",
        "compare_table" to "compare",
        "confirm_card" to "confirm",
        "contact_card" to "contact",
        "container" to "card",
        "count_down" to "countdown",
        "currency_exchange" to "currency",
        "custom" to "composite",
        "datatable" to "table",
        "decision_card" to "decision",
        "diff_view" to "diff",
        "divider_line" to "divider",
        "error" to "alert",
        "feed_list" to "feed",
        "file" to "filecard",
        "flow_chart" to "flow",
        "flowchart" to "flow",
        "formula_math" to "formula",
        "function_call" to "toolcall",
        "funnel_chart" to "funnel",
        "gallery_images" to "gallery",
        "gantt_chart" to "gantt",
        "gauge_chart" to "gauge",
        "graph_view" to "graph",
        "group" to "card",
        "habit" to "tracker",
        "heat_map" to "heatmap",
        "hierarchy_chart" to "hierarchy",
        "hr" to "divider",
        "image" to "media",
        "img" to "media",
        "info_box" to "info",
        "input" to "form",
        "invoice_bill" to "invoice",
        "kanban_board" to "kanban",
        "kpi" to "stat",
        "layout" to "card",
        "leaderboard" to "ranking",
        "leaderboard_table" to "scoreboard",
        "line_chart" to "chart",
        "linechart" to "chart",
        "link_list" to "linklist",
        "links" to "linklist",
        "list_view" to "list",
        "listview" to "list",
        "map_view" to "map",
        "math" to "formula",
        "matrix_table" to "matrix",
        "mermaid_chart" to "mermaid",
        "metric" to "stat",
        "number" to "stat",
        "ordering" to "ranking",
        "panel" to "card",
        "people" to "avatargroup",
        "photo_gallery" to "gallery",
        "pie_chart" to "pie",
        "piechart" to "pie",
        "polls" to "poll",
        "product_card" to "product",
        "progress_bar" to "progress",
        "progressbar" to "progress",
        "qr" to "qrcode",
        "quadrant_chart" to "quadrant",
        "quick_action" to "quickaction",
        "quick_reply" to "quickreply",
        "quote_block" to "quote",
        "radar_chart" to "radar",
        "radarchart" to "radar",
        "radio" to "segmented",
        "range" to "slider",
        "rating_stars" to "rating",
        "sankey_chart" to "sankey",
        "scatter_chart" to "scatter",
        "schedule_list" to "schedule",
        "score_board" to "scoreboard",
        "search" to "searchbox",
        "search_bar" to "searchbox",
        "section_card" to "section",
        "select" to "segmented",
        "slider_gallery" to "carousel",
        "slider_input" to "slider",
        "spark_line" to "sparkline",
        "speedometer_chart" to "speedometer",
        "stack" to "composite",
        "stars" to "rating",
        "status" to "stat",
        "step_list" to "steps",
        "stepper" to "steps",
        "stopwatch_timer" to "stopwatch",
        "success" to "alert",
        "tab" to "tabs",
        "tab_list" to "tabs",
        "table_view" to "table",
        "tag_cloud" to "tagcloud",
        "tag_list" to "chips",
        "terms" to "vocab",
        "text_field" to "form",
        "textfield" to "form",
        "time_countdown" to "countdown",
        "timeline_list" to "timeline",
        "todo_list" to "todo",
        "toggle_list" to "checklist",
        "tool_call" to "toolcall",
        "tracker_list" to "tracker",
        "translate_text" to "translate",
        "translation" to "translate",
        "tree_map" to "hierarchy",
        "tree_view" to "tree",
        "video" to "media",
        "vocabulary" to "vocab",
        "vote" to "poll",
        "warning" to "alert",
        "waterfall_chart" to "waterfall",
        "weather_card" to "weather",
    )

    /** 归一化：未知名字原样返回（渲染层会走降级）。 */
    fun normalize(type: String): String {
        val t = type.trim().lowercase().replace('-', '_')
        return aliases[t] ?: aliases[t.replace("_", "")] ?: t
    }

    fun specOf(type: String): Spec? = all.firstOrNull { it.type == normalize(type) }

    /** 按分类分组（保持名册里的顺序）。 */
    fun grouped(): List<Pair<String, List<Spec>>> =
        all.groupBy { it.category }.map { (cat, list) ->
            (categoryLabels[cat] ?: cat) to list
        }

    /**
     * 给提示词/工具用的目录文本。
     * @param withSample 只给前 N 个带示例（示例很占 token，模型通常看两三个就懂格式了）。
     */
    fun catalogText(withSample: Int = 6): String = buildString {
        appendLine("动态 UI 组件名册：共 ${all.size} 种（写进 ```ui-card / ```card 围栏，type 用下列名字）")
        grouped().forEach { (label, list) ->
            appendLine("【" + label + "】" + list.joinToString("、") { it.type })
        }
        appendLine("同义名自动归一，例如 status→stat、metric→stat、line_chart→chart、progress_bar→progress、buttons→actions、tag_cloud→tagcloud。")
        if (withSample > 0) {
            appendLine("示例：")
            all.take(withSample).forEach { appendLine(it.sample) }
        }
    }
}
