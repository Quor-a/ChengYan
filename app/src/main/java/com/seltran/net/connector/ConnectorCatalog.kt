package com.seltran.net.connector

import android.content.Context

/**
 * 连接器目录（完整移植自 上游 SeltranConnectorCatalog，去品牌化）。
 *
 * 「连接器」是把外部服务的官方 MCP 端点做成商店式目录：用户浏览分类、点「连接」，
 * 完成 OAuth 2.0 + PKCE / API Key / 免登录 授权后，该服务即刻注册为真实 MCP 服务器
 *（写入 [com.seltran.net.McpManager]，与「设置 → MCP 服务」共用同一份存储），
 * AI 通过 mcp_ 前缀工具全链路直接调用。
 *
 * 与相邻功能的关系（分体不合并）：
 * - 设置 → MCP 服务：手动添加任意 MCP 服务器的技术入口（共用 McpManager 存储）；
 * - 应用中心：提示词级外部资料目录（web_search/read_url 查公开文档），不做真实授权。
 *
 * 纯 Kotlin + SharedPreferences，无 Android UI 依赖，可单测。
 */

/** 授权方式。 */
enum class SignInType {
    /** OAuth 2.0 + PKCE 浏览器授权。 */
    OAUTH,
    /** 用户粘贴 API Key（Bearer）。 */
    API_KEY,
    /** 免登录直连。 */
    NONE,
}

/** 目录里的一个连接器。 */
data class OfficialConnector(
    val id: String,
    val name: String,
    /** 分类 id（见 [ConnectorCatalog.categories]）。 */
    val category: String,
    /** 一句话说明（目录页副标题）。 */
    val desc: String,
    /** 官方 MCP 端点（Streamable HTTP）。 */
    val mcpUrl: String,
    /** 授权方式。 */
    val signIn: SignInType,
    /** 该服务对 AI 的使用说明（连接后注入 system prompt 的连接器段落）。 */
    val aiNote: String,
    /** 该服务最权威的文档域名（供 AI 查文档）。 */
    val docDomain: String = "",
    /**
     * 非空的「Token 备用通道」提示（通常是创建令牌的页面）。
     *
     * 有些服务的 OAuth 是**有条件**的：GitHub 的远程 MCP 端点要求先在 GitHub 侧
     * 同意 Copilot 授权，很多人走到一半就被组织策略挡住。这类服务同时接受
     * `Authorization: Bearer <PAT>`，所以必须留一条「直接用令牌连」的路，
     * 否则用户在 UI 上只会看到「授权失败」，然后以为连接器坏了。
     */
    val apiKeyHint: String = "",
    /**
     * 预置的 OAuth `client_id`（可选）。
     *
     * 有些授权服务器**不支持动态客户端注册**（没有 `registration_endpoint`），
     * 授权码流程走不通。它们通常同时提供**设备码授权**（RFC 8628），而设备码必须
     * 用预注册的 client_id。填了这个字段，[McpOAuth.begin] 就会在没有动态注册时
     * 自动改走设备码，而不是直接报「授权失败」。
     *
     * GitHub 就是这种：授权服务器 `https://github.com/login/oauth` 实测没有
     * `registration_endpoint`，却有 `device_authorization_endpoint`。
     */
    val oauthClientId: String = "",
    /**
     * 预置的作用域（空格分隔），留空则用端点 `scopes_supported` 声明值。
     *
     * 🔴 这是「GitHub OAuth 连不上」的第二个根因：授权流程曾把所有服务的作用域
     * 硬编码成 `openid profile email`（OIDC 三件套）。GitHub 是**经典 OAuth App**，
     * 不认识这三个作用域，`POST /login/device/code` 直接回
     * `{"error":"invalid_scope","error_description":"The scopes requested are invalid: email, openid, and profile."}`
     * —— 响应里没有 `device_code`，于是被报成「设备码响应缺少 device_code」，
     * 看起来像服务器坏了，其实只有作用域错了。实测换成
     * `repo read:org read:user notifications` 立刻正常返回 device_code。
     *
     * 这里给 GitHub 显式写死，另外两条兜底：端点声明的 scopes_supported、为空则不带 scope。
     */
    val oauthScope: String = "",
) {
    /** UI 徽标文字。 */
    val signInLabel: String
        get() = when (signIn) {
            SignInType.OAUTH -> "OAuth"
            SignInType.API_KEY -> "API Key"
            SignInType.NONE -> "免登录"
        }
}

/** 分类定义（id + 展示名，顺序即展示顺序）。 */
data class ConnectorCategory(val id: String, val label: String)

object ConnectorCatalog {

    const val PREFS = "seltran_connector_catalog"
    const val K_CONNECTED = "connected_ids"

    /** 分类（顺序固定）。 */
    val categories: List<ConnectorCategory> = listOf(
        ConnectorCategory("knowledge", "文档与知识"),
        ConnectorCategory("productivity", "效率"),
        ConnectorCategory("code", "代码"),
        ConnectorCategory("data", "数据"),
        ConnectorCategory("design", "设计"),
        ConnectorCategory("communication", "通信"),
        ConnectorCategory("automation", "自动化"),
        ConnectorCategory("payments", "支付"),
        ConnectorCategory("daily-life", "生活与出行"),
    )

    /** 连接器目录（官方端点，全部经核实）。 */
    val connectors: List<OfficialConnector> = listOf(
        // ── 文档与知识（多数免登录）──
        OfficialConnector("deepwiki", "DeepWiki", "knowledge",
            "GitHub 开源仓库的结构化深度 Wiki", "https://mcp.deepwiki.com/mcp", SignInType.NONE,
            "查询 GitHub 开源仓库的结构化深度 Wiki（架构、模块、流程图），适合「这个库怎么用/怎么设计的」类问题。",
            "deepwiki.com"),
        OfficialConnector("context7", "Context7", "knowledge",
            "第三方库最新官方文档与代码示例", "https://mcp.context7.com/mcp", SignInType.NONE,
            "查询第三方库/框架的最新官方文档与代码示例。涉及库的具体 API 用法时优先查它，避免凭过时训练数据作答。",
            "context7.com"),
        OfficialConnector("huggingface", "Hugging Face", "knowledge",
            "模型、数据集与 Spaces 资料", "https://huggingface.co/mcp", SignInType.NONE,
            "查询 Hugging Face 上的模型卡、数据集与 Spaces 资料，适合定位模型/组件的用法说明。",
            "huggingface.co"),
        OfficialConnector("microsoft-learn", "Microsoft Learn", "knowledge",
            "微软官方技术文档", "https://learn.microsoft.com/api/mcp", SignInType.NONE,
            "查询 Microsoft 官方技术文档（Azure、.NET、MCP 协议等），内容权威且更新及时。",
            "learn.microsoft.com"),
        OfficialConnector("aws-knowledge", "AWS Knowledge", "knowledge",
            "AWS 官方技术文档", "https://knowledge-mcp.global.api.aws", SignInType.NONE,
            "查询 AWS 官方技术文档、API 参考与最佳实践指南。",
            "docs.aws.amazon.com"),
        OfficialConnector("gitmcp", "GitMCP", "knowledge",
            "任意 GitHub 仓库的即时文档问答", "https://gitmcp.io/docs", SignInType.NONE,
            "面向任意 GitHub 开源仓库的文档查询通道：不知道某开源项目怎么用、找它的官方文档时先走这里。",
            "gitmcp.io"),
        // ── 效率 ──
        OfficialConnector("notion", "Notion", "productivity",
            "页面与数据库读写", "https://mcp.notion.com/mcp", SignInType.OAUTH,
            "搜索、阅读、编辑 Notion 页面与数据库：整理会议纪要、更新任务状态、按模板新建页面。",
            "developers.notion.com"),
        OfficialConnector("linear", "Linear", "productivity",
            "问题、项目与排期管理", "https://mcp.linear.app/mcp", SignInType.OAUTH,
            "查询、创建、更新 Linear 的 issue / project / cycle，团队排期与工单跟踪。",
            "developers.linear.app"),
        OfficialConnector("atlassian", "Atlassian", "productivity",
            "Jira 工单 + Confluence 页面", "https://mcp.atlassian.com/v2/mcp", SignInType.OAUTH,
            "查询、创建、更新 Jira 工单与 Confluence 页面（Rovo MCP v2，一个端点覆盖 Jira+Confluence）。",
            "developer.atlassian.com"),
        OfficialConnector("monday", "monday.com", "productivity",
            "项目板与任务状态流转", "https://mcp.monday.com/mcp", SignInType.OAUTH,
            "查询、更新 monday.com 的 board / item / status，项目看板自动化。",
            "developer.monday.com"),
        OfficialConnector("asana", "Asana", "productivity",
            "项目、任务与组合管理", "https://mcp.asana.com/v2/mcp", SignInType.OAUTH,
            "查询、创建、更新 Asana 的项目/任务/子任务与组合视图。",
            "developers.asana.com"),
        // ── 代码 ──
        OfficialConnector("github", "GitHub", "code",
            "仓库、Issue/PR、Actions、代码搜索", "https://api.githubcopilot.com/mcp/", SignInType.OAUTH,
            "管理 GitHub：仓库与文件读写、issue / PR 的查改与评论、分支与提交、Actions 运行记录、代码搜索、" +
                "Release 发布。要精确控制某个仓库时优先用它；只想读开源仓库的文档可以先用 DeepWiki / GitMCP。",
            "docs.github.com",
            // OAuth 走不通（组织策略 / 非 Copilot 账号）时，PAT 一样能连：
            // 官方远程 MCP 端点接受 Authorization: Bearer <token>
            apiKeyHint = "github.com/settings/tokens",
            // GitHub 的授权服务器不支持动态客户端注册，走设备码授权（RFC 8628）。
            // client_id 与 assets/connectors/github.json 里的设备流配置保持一致。
            oauthClientId = "178c6fc778ccc68e1d6a",
            // 必须用 GitHub 自己的作用域名，不能用 OIDC 的 openid/profile/email，
            // 否则设备码接口回 invalid_scope（详见字段注释）。
            oauthScope = "repo read:org read:user notifications"),
        OfficialConnector("gitlab", "GitLab", "code",
            "项目、MR 与流水线", "https://gitlab.com/api/v4/mcp", SignInType.OAUTH,
            "管理 GitLab 项目：issue / merge request / 分支 / CI 流水线操作与查询。",
            "docs.gitlab.com"),
        OfficialConnector("sentry", "Sentry", "code",
            "错误监控与异常定位", "https://mcp.sentry.dev/mcp", SignInType.OAUTH,
            "查询 Sentry 的错误事件、issue 分组与性能 trace，定位线上异常来源。",
            "docs.sentry.io"),
        OfficialConnector("vercel", "Vercel", "code",
            "部署、域名与边缘函数", "https://mcp.vercel.com", SignInType.OAUTH,
            "管理 Vercel 部署列表、域名 DNS、环境变量与边缘函数日志。",
            "vercel.com/docs"),
        OfficialConnector("cloudflare", "Cloudflare Workers", "code",
            "Workers、KV、R2 与 DO", "https://bindings.mcp.cloudflare.com/mcp", SignInType.OAUTH,
            "管理 Cloudflare Workers/KV/R2/Durable Objects 的开发与部署。",
            "developers.cloudflare.com"),
        OfficialConnector("semgrep", "Semgrep", "code",
            "代码安全扫描", "https://mcp.semgrep.ai/mcp", SignInType.NONE,
            "对代码做静态安全扫描、查漏洞规则与扫描结果，安全审计辅助。",
            "semgrep.dev"),
        // ── 数据 ──
        OfficialConnector("supabase", "Supabase", "data",
            "Postgres 数据库、认证与存储", "https://mcp.supabase.com/mcp", SignInType.OAUTH,
            "查询/执行 Supabase（Postgres/认证/存储/RLS）操作，注意官方建议只读模式接非生产库。",
            "supabase.com/docs"),
        OfficialConnector("neon", "Neon", "data",
            "Serverless Postgres 分支", "https://mcp.neon.tech/mcp", SignInType.OAUTH,
            "管理 Neon serverless Postgres 的项目、数据库分支与连接。",
            "neon.tech/docs"),
        OfficialConnector("mongodb", "MongoDB", "data",
            "Atlas 集群与聚合查询", "https://mcp.mongodb.com/mcp", SignInType.OAUTH,
            "查询/操作 MongoDB Atlas：集合、文档、查询与聚合管道。",
            "mongodb.com/docs"),
        OfficialConnector("airtable", "Airtable", "data",
            "Base、表格与记录", "https://mcp.airtable.com/mcp", SignInType.OAUTH,
            "管理 Airtable 的 Base/Table/Record：查记录、建条目、改字段。",
            "airtable.com/developers"),
        OfficialConnector("posthog", "PostHog", "data",
            "产品分析与 Feature Flag", "https://mcp.posthog.com/mcp", SignInType.OAUTH,
            "查询 PostHog 产品分析数据、管理 feature flag / experiment、做 SQL 即席查询。",
            "posthog.com/docs"),
        OfficialConnector("amplitude", "Amplitude", "data",
            "产品分析与漏斗", "https://mcp.amplitude.com/mcp", SignInType.OAUTH,
            "查询 Amplitude 的产品分析图表、事件与漏斗数据。",
            "docs.amplitude.com"),
        // ── 设计 ──
        OfficialConnector("canva", "Canva", "design",
            "设计创建与导出", "https://mcp.canva.com/mcp", SignInType.OAUTH,
            "在 Canva 里创建、查找、编辑与导出设计（海报/文档/演示）。",
            "canva.dev/docs"),
        OfficialConnector("figma", "Figma", "design",
            "设计稿与节点读取", "https://mcp.figma.com/mcp", SignInType.OAUTH,
            "读取 Figma 文件结构、节点信息与设计变量，设计稿转代码辅助。",
            "developers.figma.com"),
        OfficialConnector("webflow", "Webflow", "design",
            "站点样式与 CMS", "https://mcp.webflow.com/mcp", SignInType.OAUTH,
            "管理 Webflow 的站点、页面样式与 CMS 集合内容。",
            "developers.webflow.com"),
        OfficialConnector("wix", "Wix", "design",
            "站点内容与业务数据", "https://mcp.wix.com/mcp", SignInType.OAUTH,
            "管理 Wix 站点的 CMS 集合、页面内容与业务数据。",
            "dev.wix.com"),
        // ── 通信 ──
        OfficialConnector("slack", "Slack", "communication",
            "频道、消息与搜索", "https://mcp.slack.com/mcp", SignInType.OAUTH,
            "读写 Slack：查频道历史、发消息、搜对话（需工作区管理员批准应用）。",
            "docs.slack.dev"),
        OfficialConnector("intercom", "Intercom", "communication",
            "客服会话管理", "https://mcp.intercom.com/mcp", SignInType.OAUTH,
            "管理 Intercom 的联系人、会话与客户消息，客服流程自动化。",
            "developers.intercom.com"),
        // ── 自动化 ──
        OfficialConnector("zapier", "Zapier", "automation",
            "8000+ 应用自动化", "https://mcp.zapier.com/api/mcp/mcp", SignInType.OAUTH,
            "调用 Zapier 的自动化工作流与跨应用动作（一个端点接通数千 App）。",
            "platform.zapier.com"),
        OfficialConnector("apify", "Apify", "automation",
            "爬虫与网页数据提取", "https://mcp.apify.com", SignInType.API_KEY,
            "运行 Apify 平台的爬虫 Actor、抓取与提取网页数据。",
            "docs.apify.com"),
        // ── 支付 ──
        OfficialConnector("stripe", "Stripe", "payments",
            "支付、订阅与账单", "https://mcp.stripe.com", SignInType.OAUTH,
            "查询/操作 Stripe 的支付、订阅、发票与客户（涉及资金，只开真正需要的时候）。",
            "docs.stripe.com"),
        OfficialConnector("paypal", "PayPal", "payments",
            "交易与争议管理", "https://mcp.paypal.com/mcp", SignInType.OAUTH,
            "查询/操作 PayPal 的交易、支付、订阅与争议处理。",
            "developer.paypal.com"),
        OfficialConnector("square", "Square", "payments",
            "付款与订单管理", "https://mcp.squareup.com/mcp", SignInType.OAUTH,
            "管理 Square 的付款、订单、目录与客户数据。",
            "developer.squareup.com"),
        // ── 生活与出行 ──
        OfficialConnector("exa", "Exa 搜索", "daily-life",
            "面向 AI 的语义搜索", "https://mcp.exa.ai/mcp", SignInType.NONE,
            "面向 AI 的语义搜索引擎：比通用搜索更适合「找某类网站/论文/公司」类查询。",
            "docs.exa.ai"),
        OfficialConnector("amap", "高德地图", "daily-life",
            "地点、路线与路况", "https://mcp.amap.com/mcp", SignInType.API_KEY,
            "查地点/POI、驾车·步行·公交路线规划、实时路况与周边搜索。",
            "lbs.amap.com"),
        OfficialConnector("didi", "滴滴出行", "daily-life",
            "打车路线与预估价", "https://mcp.didichuxing.com/mcp-servers", SignInType.API_KEY,
            "查询滴滴打车路线与预估价格（滴滴开放 MCP）。",
            "didichuxing.com"),
        OfficialConnector("mcdonalds", "麦当劳", "daily-life",
            "门店、菜单与活动", "https://mcp.mcd.cn", SignInType.API_KEY,
            "查询麦当劳中国门店、菜单与优惠活动（官方 MCP）。",
            "mcd.cn"),
        OfficialConnector("luckin", "瑞幸咖啡", "daily-life",
            "门店与点单优惠", "https://gwmcp.lkcoffee.com/order/user/mcp", SignInType.API_KEY,
            "查询瑞幸咖啡门店、菜单与优惠信息（官方 MCP）。",
            "lkcoffee.com"),
        // ── 第二批内置（官方公开端点）──
        OfficialConnector("cloudflare-docs", "Cloudflare 文档", "knowledge",
            "Cloudflare 产品与 API 文档", "https://docs.mcp.cloudflare.com/mcp", SignInType.NONE,
            "查询 Cloudflare Workers、R2、DNS、Zero Trust 等官方文档与 API 参数。",
            "developers.cloudflare.com"),
        OfficialConnector("playwright", "Playwright", "code",
            "浏览器自动化与端到端测试", "https://mcp.playwright.dev/mcp", SignInType.NONE,
            "用自然语言驱动浏览器自动化：打开页面、点击、填表、截图与断言。",
            "playwright.dev"),
        OfficialConnector("urlscan", "urlscan.io", "data",
            "网址安全与页面情报", "https://urlscan.io/mcp", SignInType.NONE,
            "查询 URL 的扫描报告、域名与页面情报，判断链接风险。",
            "urlscan.io"),
        OfficialConnector("browserbase", "Browserbase", "automation",
            "云端浏览器会话", "https://mcp.browserbase.com/mcp", SignInType.OAUTH,
            "启动云端浏览器会话、执行页面交互并取回结果，适合无人值守的网页任务。",
            "docs.browserbase.com"),
    )

    fun byId(id: String): OfficialConnector? = connectors.find { it.id == id }

    fun inCategory(categoryId: String): List<OfficialConnector> =
        connectors.filter { it.category == categoryId }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 已连接（真实授权过）的连接器 id 集合。 */
    fun connectedIds(ctx: Context): Set<String> =
        prefs(ctx).getStringSet(K_CONNECTED, emptySet()).orEmpty()

    fun isConnected(ctx: Context, id: String): Boolean = connectedIds(ctx).contains(id)

    /** 标记连接 / 断开（真实授权完成后由 UI 调用）。 */
    fun setConnected(ctx: Context, id: String, on: Boolean) {
        val cur = connectedIds(ctx).toMutableSet()
        if (on) cur.add(id) else cur.remove(id)
        prefs(ctx).edit().putStringSet(K_CONNECTED, cur).apply()
    }

    /**
     * 生成注入 system prompt 的「已连接连接器」段落。
     *
     * 这里列出的连接器都有真实工具调用能力（mcp_call 已可直达），
     * 措辞据此引导 AI 优先用工具。
     */
    fun promptSection(ctx: Context): String {
        val connected = connectedIds(ctx).mapNotNull { byId(it) }
        if (connected.isEmpty()) return ""
        return buildString {
            append("## 已连接的连接器（真实 MCP 工具）\n")
            append("用户已在「连接器」页授权以下外部服务，它们的能力经 mcp_ 前缀工具直接可调")
            append("（先用 mcp 工具列表查看该连接器暴露的工具，再按工具名调用）：\n")
            connected.forEach { c ->
                append("- ").append(c.name)
                if (c.docDomain.isNotBlank()) append("（文档域 ").append(c.docDomain).append("）")
                append("：").append(c.aiNote)
                append('\n')
            }
            append("注意：连接器以用户授权的身份运行，只能做该服务 MCP 暴露的操作；")
            append("涉及资金（Stripe/PayPal/Square）与对外发送消息（Slack/Intercom）时先向用户确认。\n")
        }
    }
}
