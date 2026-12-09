package com.seltran.net

/*
 * 手机能力工具层（Seltran原创实现，权限面完整对齐 上游 的手机权限清单）。
 * 设计原则（用户拍板）：按领域聚合 —— 一个领域 = 一个工具 + action 参数，
 * 避免每个权限一个工具导致工具列表爆炸、模型选择困难。
 *
 *   phone_info      设备状态域：电量/充电/网络/内存/存储/时间/时区/剪贴板/计步/勿扰/音量（部分无需敏感权限）
 *   phone_contacts  联系人域：search / recent / add              （READ/WRITE_CONTACTS）
 *   phone_sms       短信域：inbox / thread / send                （READ_SMS/SEND_SMS；RECEIVE_SMS/MMS 声明备能力扩展）
 *   phone_calls     通话域：recent / call                        （READ_CALL_LOG/CALL_PHONE）
 *   phone_calendar  日历域：upcoming / add                       （READ/WRITE_CALENDAR）
 *   phone_media     媒体域：photos / videos / audios / get_image（READ_MEDIA_IMAGES/VIDEO/AUDIO + ACCESS_MEDIA_LOCATION）
 *   phone_location  位置域：current（最近已知位置）              （FINE/COARSE_LOCATION；BACKGROUND 已声明备扩展）
 *   phone_alarm     闹钟域：alarm / timer（走系统时钟应用）      （SET_ALARM/SCHEDULE_EXACT_ALARM）
 *   phone_apps      应用域：list / launch / open_details / uninstall（QUERY_ALL_PACKAGES）
 *   phone_device    控制域：volume / flashlight / vibrate / dnd / brightness / panel（CAMERA/WRITE_SETTINGS/ACCESS_NOTIFICATION_POLICY）
 *   phone_files     文件域：save_downloads / app_read / app_write（媒体下载集合；MANAGE_EXTERNAL_STORAGE 特殊授权路由）
 *
 * 特殊权限（勿扰/亮度/精确闹钟/全部文件）授予后走系统设置页，工具会在未授予时返回带指引的提示。
 * 所有读取只返回文本摘要（限条数/截断），图片降采样 ≤1024px JPEG。
 */

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.provider.Telephony
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.text.format.Formatter
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 一次手机工具执行的结果；imageBase64/attachment 非空时会附加到当前 AI 消息（用户可见、可浏览保存）。 */
data class ToolOutcome(
    val result: String,
    val imageBase64: String? = null,
    val attachment: com.seltran.data.Attachment? = null,
    /**
     * 这次调用真实产生的文件级事实（写入的字节数、删了哪个、读的哪个）。
     *
     * 为什么不让界面去解析 [result] 文本：文案是写给模型看的，不是给 UI 看的 ——
     * `已写入 x（120 字符）` 没有字节数，`已删除 x` 更没有。界面要显示「写了多少、
     * 删了几个」只能靠猜。工具在执行点明明知道真值，就该顺手报上来。
     * 调用方（ChatViewModel / SubAgent / VoicePetService）把它序列化进
     * `ToolCallInfo.filesJson`，界面优先用它，文本解析只当老记录的兜底。
     */
    val files: List<com.seltran.data.FileOp> = emptyList(),
)

private val Context.phoneStore by preferencesDataStore(name = "seltran_phone")
private val PHONE_ASKED_KEY = booleanPreferencesKey("asked")

/** 授权引导状态记忆（问过一次就不再打扰）。 */
class PhonePrefs(private val context: Context) {
    suspend fun asked(): Boolean = context.phoneStore.data.first()[PHONE_ASKED_KEY] ?: false
    suspend fun setAsked() { context.phoneStore.edit { it[PHONE_ASKED_KEY] = true } }
}

object PhoneTools {

    private val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    private const val MAX_TEXT = 1200
    private const val ACTION_BATTERY_CHANGED = "android.intent.action.BATTERY_CHANGED"

    /* ---------- 权限声明 ---------- */

    /** 运行时需要请求的危险权限（33+ 与旧版本自动区分媒体权限）。 */
    val allPermissions: List<String> = listOf(
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.WRITE_CONTACTS,
        Manifest.permission.READ_SMS,
        Manifest.permission.SEND_SMS,
        Manifest.permission.RECEIVE_SMS,
        Manifest.permission.RECEIVE_MMS,
        Manifest.permission.READ_CALL_LOG,
        Manifest.permission.WRITE_CALL_LOG,
        Manifest.permission.CALL_PHONE,
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.READ_PHONE_NUMBERS,
        Manifest.permission.READ_CALENDAR,
        Manifest.permission.WRITE_CALENDAR,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        Manifest.permission.CAMERA,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.BODY_SENSORS,
        Manifest.permission.ACTIVITY_RECOGNITION,
    ) + if (Build.VERSION.SDK_INT >= 33) listOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_AUDIO,
        Manifest.permission.POST_NOTIFICATIONS,
        Manifest.permission.SCHEDULE_EXACT_ALARM,
    ) else listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)

    /** 工具名 → 其领域要求的权限（用于执行前检查）。 */
    private val domainPermissions: Map<String, List<String>> = mapOf(
        "phone_info" to emptyList(),
        "phone_contacts" to listOf(Manifest.permission.READ_CONTACTS),
        "phone_sms" to listOf(Manifest.permission.READ_SMS),
        "phone_calls" to listOf(Manifest.permission.READ_CALL_LOG),
        "phone_calendar" to listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR),
        "phone_media" to emptyList(), // 特殊：按系统版本判断
        "phone_location" to listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        "phone_alarm" to emptyList(), // 走系统时钟应用
        "phone_apps" to emptyList(),
        "phone_device" to emptyList(), // 各 action 单独判断
        "phone_files" to emptyList(),  // 特殊：按系统版本判断
    )

    /**
     * 本模块声明的全部工具名。
     *
     * 🔴 存在的意义（v1.9.39 关键修复）：调用方旧逻辑用 `name.startsWith("phone_")`
     * 判断「是不是手机工具」，于是 `virtual_screen` / `adb_shell` / `root_shell` /
     * `plugin` / `workspace` 这五个**不以 phone_ 开头**的工具全部落到内置工具分发，
     * 返回「未知工具：virtual_screen」—— 模型明明收到了工具定义，一调就被拒。
     * 现在调用方必须用 [owns] 判断，本集合与 [definitionsJson] 保持一致。
     */
    val OWNED_TOOLS: Set<String> = setOf(
        "phone_info", "phone_contacts", "phone_sms", "phone_calls", "phone_calendar",
        "phone_media", "phone_location", "phone_alarm", "phone_apps", "phone_device",
        "phone_files", "phone_screen", "phone_sys",
        "workspace", "adb_shell", "root_shell", "plugin", "virtual_screen",
        "virtual_screen_capture", "user_profile",
    )

    /** 该工具名是否由本模块负责执行（分发前必须调这个）。 */
    fun owns(name: String): Boolean = name in OWNED_TOOLS

    fun missingPermissions(context: Context, tool: String): List<String> {
        if (tool == "phone_media" || tool == "phone_files") {
            val perms = if (Build.VERSION.SDK_INT >= 33)
                listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
            else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            return perms.filter { context.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        }
        if (tool == "phone_device") return emptyList() // 各 action 内部判断
        return (domainPermissions[tool] ?: emptyList()).filter {
            context.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    /* ---------- 工具定义（一个领域一个工具 + action） ---------- */

    fun definitionsJson(): JsonArray = buildJsonArray {
        fun domain(name: String, desc: String, actions: List<String>, props: JsonObject) {
            add(buildJsonObject {
                put("type", "function")
                put("function", buildJsonObject {
                    put("name", name)
                    put("description", desc)
                    put("parameters", buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject {
                            put("action", buildJsonObject {
                                put("type", "string")
                                put("enum", JsonArray(actions.map { JsonPrimitive(it) }))
                                put("description", "要执行的操作")
                            })
                            // 🔴 必须**摊平**进顶层 properties，不能 put("properties", props)：
                            //    旧写法把「参数名→schema」裸 map 塞进 "properties" 键，参数名全变成
                            //    schema 关键字 —— phone_device 的参数恰好叫 "type"，产出 "type":{...}
                            //    非法 schema，严格上游（MiMo）整轮 400「Invalid request parameters」。
                            //    且运行时 needArg(args, "name") 是扁平读参，摊平后模型调用形态
                            //    （{action, name, phone}）才与运行时契约一致。
                            props.forEach { (k, v) -> put(k, v) }
                        })
                    })
                })
            })
        }

        domain("phone_info", "查询设备状态：电量、充电、网络、内存、存储、当前时间、时区、剪贴板文本、今日步数、勿扰状态、音量", listOf("status"), buildJsonObject { })
        domain("phone_contacts", "联系人：search 搜索 / recent 最近更新 / add 新建联系人（add 需 name 与 phone）", listOf("search", "recent", "add"), buildJsonObject {
            put("query", buildJsonObject { put("type", "string"); put("description", "search 时按姓名或号码模糊匹配") })
            put("name", buildJsonObject { put("type", "string"); put("description", "add 时联系人姓名") })
            put("phone", buildJsonObject { put("type", "string"); put("description", "add 时手机号码") })
        })
        domain("phone_sms", "短信：inbox 最近收件 / thread 指定号码往来 / send 发短信（send 需 address 与 body）", listOf("inbox", "thread", "send"), buildJsonObject {
            put("address", buildJsonObject { put("type", "string") })
            put("body", buildJsonObject { put("type", "string") })
        })
        domain("phone_calls", "通话：recent 最近通话记录 / call 拨打电话（call 需 number，走系统拨号确认）", listOf("recent", "call"), buildJsonObject {
            put("number", buildJsonObject { put("type", "string") })
        })
        domain("phone_calendar", "日历：upcoming 即将到来的日程 / add 创建日程（add 需 title 与 start_millis）", listOf("upcoming", "add"), buildJsonObject {
            put("title", buildJsonObject { put("type", "string") })
            put("start_millis", buildJsonObject { put("type", "number"); put("description", "开始时间毫秒时间戳") })
            put("duration_min", buildJsonObject { put("type", "number"); put("description", "持续分钟数，默认 30") })
        })
        domain("phone_media", "媒体库：photos 最近照片 / videos 最近视频 / audios 最近音频 / get_image 把某张照片发给模型看（需多模态）", listOf("photos", "videos", "audios", "get_image"), buildJsonObject {
            put("id", buildJsonObject { put("type", "number"); put("description", "get_image 时照片的媒体 id") })
        })
        domain("phone_location", "位置：current 返回最近已知位置（经纬度与精度，来自 GPS/网络/被动提供者）", listOf("current"), buildJsonObject { })
        domain("phone_alarm", "闹钟：alarm 设置系统闹钟 / timer 设置计时器（走系统时钟应用，需 hour/minute 或 seconds）", listOf("alarm", "timer"), buildJsonObject {
            put("hour", buildJsonObject { put("type", "number") })
            put("minute", buildJsonObject { put("type", "number") })
            put("seconds", buildJsonObject { put("type", "number"); put("description", "timer 时倒计时秒数") })
            put("label", buildJsonObject { put("type", "string") })
        })
        domain("phone_apps", "应用：list 已安装应用 / launch 启动（需 package）/ open_details 打开应用详情 / uninstall 卸载（需 package，走系统确认）", listOf("list", "launch", "open_details", "uninstall"), buildJsonObject {
            put("package", buildJsonObject { put("type", "string") })
            put("query", buildJsonObject { put("type", "string"); put("description", "list 时按应用名/包名过滤") })
        })
        domain("phone_device", "设备控制：volume 设置音量（type=music/ring，percent 0-100）/ flashlight 手电筒（on）/ vibrate 震动（ms）/ dnd 勿扰开关（on）/ brightness 亮度（percent）/ panel 打开网络面板", listOf("volume", "flashlight", "vibrate", "dnd", "brightness", "panel"), buildJsonObject {
            put("type", buildJsonObject { put("type", "string"); put("description", "volume: music 或 ring") })
            put("percent", buildJsonObject { put("type", "number") })
            put("on", buildJsonObject { put("type", "boolean") })
            put("ms", buildJsonObject { put("type", "number"); put("description", "vibrate 毫秒，默认 300") })
        })
        domain("phone_files", "文件：save_downloads 保存文本到下载目录（需 filename 与 content）/ app_read 读应用私有笔记（需 path）/ app_write 写应用私有笔记（需 path 与 content）", listOf("save_downloads", "app_read", "app_write"), buildJsonObject {
            put("filename", buildJsonObject { put("type", "string") })
            put("path", buildJsonObject { put("type", "string"); put("description", "应用私有文件相对路径，如 notes/todo.md") })
            put("content", buildJsonObject { put("type", "string") })
        })
        domain("phone_screen", "屏幕：read 读前台应用与屏幕可见文本 / capture 截取当前屏幕（画面直接返回给你看）/ back 返回 / home 主页 / recents 最近任务。走 Shizuku 或无线调试任一通道，**不需要无障碍**", listOf("read", "capture", "back", "home", "recents"), buildJsonObject { })
        domain("phone_sys", "系统能力：shizuku_grant 通过 Shizuku（shell 级）授予本应用被系统限制的权限，如 READ_SMS/SEND_SMS/READ_CALL_LOG（需已安装并授权 Shizuku）", listOf("shizuku_grant"), buildJsonObject { })
        domain("workspace", "工作区：AI 文件根目录（用户可在输入框选择手机任意文件夹，默认应用内）。list 列目录 / read 读文件 / write 写文件 / mkdir 建目录 / delete 删除，path 为相对工作区路径", listOf("list", "read", "write", "mkdir", "delete"), buildJsonObject {
            put("path", buildJsonObject { put("type", "string"); put("description", "相对路径，如 reports/周报.md；read 默认 index.md 可省略") })
            put("content", buildJsonObject { put("type", "string"); put("description", "write 时必需") })
        })
        domain(
            "adb_shell",
            "ADB 特权与设备控制。" +
                "self_connect 自动扫描并连本机无线调试（免手抄端口，连上自动固化权限）；" +
                "bootstrap 把当前 adb/root 权限固化成常驻进程（之后关 Wi-Fi、关无线调试都还有权限，直到重启）；" +
                "status 看所有通道；shell 在**本机**以 shell uid 执行命令（需任一通道）；" +
                "devices 列出 USB 设备与已知远程设备；usb_connect 连 USB 设备（需 id）；usb_shell 在 USB 连接的**那台设备**上执行（需 cmd）——这是「控制被连接设备」；" +
                "remote_pair 与局域网另一台设备的无线调试配对（需 host/pair_port/code）；remote_connect 连它的连接端口（需 host/port）；remote_shell 在它上面执行（需 cmd，target 可选）；remote_list 已连远程设备；remote_close 断开。",
            listOf(
                "status", "self_connect", "bootstrap", "shell", "devices",
                "usb_connect", "usb_shell",
                "remote_pair", "remote_connect", "remote_shell", "remote_list", "remote_close",
            ),
            buildJsonObject {
                put("cmd", buildJsonObject { put("type", "string"); put("description", "要执行的 shell 命令") })
                put("id", buildJsonObject { put("type", "number"); put("description", "usb_connect 的设备 id（devices 返回）") })
                put("host", buildJsonObject { put("type", "string"); put("description", "远程设备 IP，如 192.168.1.8") })
                put("port", buildJsonObject { put("type", "number"); put("description", "远程设备的无线调试连接端口") })
                put("pair_port", buildJsonObject { put("type", "number"); put("description", "配对端口（配对页显示）") })
                put("code", buildJsonObject { put("type", "string"); put("description", "6 位配对码") })
                put("target", buildJsonObject { put("type", "string"); put("description", "remote_shell 目标 host:port，省略=最近一条") })
            },
        )
        domain("root_shell", "Root：check 检测是否已 root；shell 以 root uid 执行任意命令（可改系统配置、读写 /data）；bootstrap 用 root 固化常驻特权（开机后自动可用）", listOf("shell", "check", "bootstrap"), buildJsonObject {
            put("cmd", buildJsonObject { put("type", "string") })
        })
        domain("plugin", "APK 插件管理：list 列出已装插件及其能力 / tools 看某插件提供了哪些工具与参数 / launch 拉起 / enable·disable 启停 / install 从 APK 路径安装 / uninstall 卸载 / contract 获取插件开发契约。插件提供的工具本身以 plugin_ 前缀直接出现在你的工具表里，可直接调用。", listOf("list", "tools", "launch", "enable", "disable", "install", "uninstall", "contract"), buildJsonObject {
            put("pkg", buildJsonObject {
                put("type", "string")
                put("description", "插件包名；launch / tools / enable / disable / uninstall 时必需")
            })
            put("path", buildJsonObject {
                put("type", "string")
                put("description", "install 时必需，本机 APK 绝对路径，如 /sdcard/Download/demo.apk")
            })
        })
        domain("virtual_screen", "后台虚拟屏：一块 AI 专用的独立屏，在用户看不见的地方运行**真实应用**（微信、设置、浏览器…），不干扰主屏。正确用法是「create 建屏 → apps 看能拉哪个 → launch 把应用拉进去 → screenshot 看清界面 → tap/swipe/type/key 操作」。🔴 这块屏不是「手机投屏电脑」的桌面模式：create 会临时关掉开发者选项的强制桌面模式，正确形态是应用铺满整块屏，不是壁纸+自由小窗；如果建完仍是桌面/壁纸，说明 ROM 需要重启才生效，请让用户关掉开发者选项「强制使用桌面模式」后重启。必须 launch 后看返回的「成功/未成功 + 顶层 Activity」再下结论。launch 会用 am start --display N --window-mode fullscreen 强制全屏并回读落点；如果返回未成功，说明应用仍在主屏或只开了小窗，先 key HOME 再 launch 重试，别假装已打开。screenshot 优先 screencap -d <displayId> 按屏抓原尺寸；若返回写 overlay-preview，说明只拿到悬浮窗缩略图，**点击坐标必须先乘返回比例换算成虚拟屏像素**。tap/swipe/key 优先 input -d <displayId>，结果里会写明注入方式。create/status/screenshot 零特权；launch/tap/swipe/type/key 需要 Shizuku、无线调试 ADB、USB 调试、Root 任一（不需要无障碍，也不用同时开）。坐标基于**该屏自身像素**（先 status 看宽高）。", listOf("create", "status", "channels", "apps", "top", "launch", "tap", "swipe", "type", "key", "screenshot", "destroy"), buildJsonObject {
            put("pkg", buildJsonObject { put("type", "string"); put("description", "launch 时必需，如 com.android.settings；不知道包名先调 apps") })
            put("activity", buildJsonObject { put("type", "string"); put("description", "launch 可选，完整组件名（省略则自动解析 launcher 组件）") })
            put("x", buildJsonObject { put("type", "number") })
            put("y", buildJsonObject { put("type", "number") })
            put("x2", buildJsonObject { put("type", "number"); put("description", "swipe 终点 x") })
            put("y2", buildJsonObject { put("type", "number"); put("description", "swipe 终点 y") })
            put("text", buildJsonObject { put("type", "string") })
            put("keycode", buildJsonObject { put("type", "string"); put("description", "key 时按键名，如 BACK/HOME/4(KEYCODE_BACK)——用数字码或大写名") })
            put("w", buildJsonObject { put("type", "number") })
            put("h", buildJsonObject { put("type", "number") })
            put("dpi", buildJsonObject { put("type", "number"); put("description", "create 时的屏幕密度，省略按真机比例") })
        })
        domain(
            "virtual_screen_capture",
            "【后台虚拟屏专用截图】只截后台虚拟屏当前画面并把图直接返回给你，绝不截手机主屏。先 virtual_screen(create) 再 launch(pkg)。无额外参数，action 填 capture。结果会写明截图来源和真实宽高；若来源是 overlay-preview，点击坐标必须按返回比例换算。画面是 PNG，客户端会按真实格式发给模型。",
            listOf("capture"), buildJsonObject {},
        )
        domain(
            "user_profile",
            "用户画像：read 读取用户自己填写的资料与 AI 已记住的事实；remember 记住一条关于用户的新事实（fact 必填，如「用户在杭州工作」「喜欢深色主题」）；forget 删除一条已记住的事实。用户没填名字时绝不要臆造称呼。",
            listOf("read", "remember", "forget"), buildJsonObject {
                put("fact", buildJsonObject { put("type", "string"); put("description", "要记住/删除的事实，一句话") })
            },
        )
    }

    /* ---------- 执行入口 ---------- */

    fun execute(context: Context, name: String, argsJson: String): ToolOutcome {
        val missing = missingPermissions(context, name)
        if (missing.isNotEmpty()) {
            return ToolOutcome("手机权限未授予（需要：${missing.joinToString()}）。请告知用户在应用顶栏 ⋮ 菜单「手机能力授权」中授予权限后重试。")
        }
        val args = runCatching { Json.parseToJsonElement(argsJson.ifBlank { "{}" }).jsonObject }.getOrDefault(buildJsonObject { })
        val action = args["action"]?.jsonPrimitive?.contentOrNull ?: defaultAction(name)
        return runCatching {
            when (name) {
                "phone_info" -> info(context, action)
                "phone_contacts" -> contacts(context, action, args)
                "phone_sms" -> sms(context, action, args)
                "phone_calls" -> calls(context, action, args)
                "phone_calendar" -> calendar(context, action, args)
                "phone_media" -> media(context, action, args)
                "phone_location" -> location(context, action)
                "phone_alarm" -> alarm(context, action, args)
                "phone_apps" -> apps(context, action, args)
                "phone_device" -> device(context, action, args)
                "phone_files" -> files(context, action, args)
                "phone_screen" -> screen(context, action)
                "phone_sys" -> sys(context, action)
                "workspace" -> workspace(action, args)
                "adb_shell" -> adbShell(action, args)
                "root_shell" -> rootShell(action, args)
                "plugin" -> plugin(context, action, args)
                "virtual_screen" -> virtualScreen(context, action, args)
                "virtual_screen_capture" -> virtualScreenCapture(context)
                "user_profile" -> userProfileTool(context, action, args)
                else -> ToolOutcome("未知手机工具：$name")
            }
        }.getOrElse { ToolOutcome("执行失败：${it.message}") }
    }

    private fun defaultAction(name: String) = when (name) {
        "phone_info" -> "status"
        "phone_media" -> "photos"
        "phone_location" -> "current"
        "workspace" -> "list"
        "virtual_screen" -> "status"
        else -> name.removePrefix("phone_") // contacts/calls/calendar/alarm 等首动作
    }

    private fun needArg(args: JsonObject, key: String): String? =
        args[key]?.jsonPrimitive?.contentOrNull

    private fun specialDenied(msg: String) = ToolOutcome("$msg\n该功能需要用户在系统设置中手动授予特殊权限。")

    /* ---------- phone_info：设备状态 ---------- */

    private fun info(context: Context, action: String): ToolOutcome {
        if (action != "status") return ToolOutcome("phone_info 仅支持 action=status")
        val sb = StringBuilder()
        runCatching {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val intent = context.registerReceiver(null, android.content.IntentFilter(ACTION_BATTERY_CHANGED))
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
            sb.appendLine("电量：$level%")
            sb.appendLine("充电：" + when {
                status == BatteryManager.BATTERY_STATUS_CHARGING && plugged == BatteryManager.BATTERY_PLUGGED_AC -> "交流充电中"
                status == BatteryManager.BATTERY_STATUS_CHARGING -> "充电中"
                status == BatteryManager.BATTERY_STATUS_FULL -> "已充满"
                else -> "未充电"
            })
        }
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            sb.appendLine("网络：" + when {
                caps == null -> "未连接"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动数据"
                else -> "已连接"
            })
        }
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            sb.appendLine("可用内存：${Formatter.formatFileSize(context, mi.availMem)} / 总 ${Formatter.formatFileSize(context, mi.totalMem)}")
            val st = android.os.StatFs(Environment.getDataDirectory().path)
            sb.appendLine("可用存储：${Formatter.formatFileSize(context, st.availableBytes)} / 总 ${Formatter.formatFileSize(context, st.totalBytes)}")
        }
        val now = System.currentTimeMillis()
        sb.appendLine("当前时间：${df.format(Date(now))}（时区 ${java.util.TimeZone.getDefault().id}）")
        // 今日步数（TYPE_STEP_COUNTER：开机以来累计，今日近似需自己累积；这里给出累计值）
        runCatching {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager
            sm.getDefaultSensor(android.hardware.Sensor.TYPE_STEP_COUNTER)?.let {
                sb.appendLine("步数传感器：可用（开机累计计步）")
            }
        }
        // 勿扰状态
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            sb.appendLine("勿扰：" + when (nm.currentInterruptionFilter) {
                NotificationManager.INTERRUPTION_FILTER_NONE -> "关闭"
                NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "仅优先提醒"
                NotificationManager.INTERRUPTION_FILTER_ALARMS -> "仅闹钟"
                else -> "未知"
            })
        }
        // 音量
        runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxM = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val maxR = am.getStreamMaxVolume(AudioManager.STREAM_RING)
            sb.appendLine("音量：媒体 ${am.getStreamVolume(AudioManager.STREAM_MUSIC)}/$maxM，铃声 ${am.getStreamVolume(AudioManager.STREAM_RING)}/$maxR")
        }
        // 剪贴板
        runCatching {
            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.primaryClip?.getItemAt(0)?.text?.let {
                if (it.isNotBlank()) sb.appendLine("剪贴板文本：${it.take(200)}")
            }
        }
        // 传感器计步
        return ToolOutcome(sb.toString().trim().take(MAX_TEXT))
    }

    /* ---------- phone_contacts：联系人 ---------- */

    private fun contacts(context: Context, action: String, args: JsonObject): ToolOutcome {
        val resolver = context.contentResolver
        if (action == "add") {
            val name = needArg(args, "name") ?: return ToolOutcome("add 需要 name 参数")
            val phone = needArg(args, "phone") ?: return ToolOutcome("add 需要 phone 参数")
            if (context.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                return ToolOutcome("写联系人需要 WRITE_CONTACTS 权限，请在「手机能力授权」中授予。")
            val op = android.content.ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build()
            val op2 = android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name).build()
            val op3 = android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)
                .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE).build()
            resolver.applyBatch(ContactsContract.AUTHORITY, arrayListOf(op, op2, op3))
            return ToolOutcome("已新建联系人「$name」（$phone）")
        }
        val query = needArg(args, "query") ?: ""
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val sel = when (action) {
            "search" -> "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR REPLACE(${ContactsContract.CommonDataKinds.Phone.NUMBER}, ' ', '') LIKE ?"
            else -> null
        }
        val selArgs = when (action) {
            "search" -> arrayOf("%$query%", "%${query.replace(" ", "")}%")
            else -> null
        }
        resolver.query(uri, arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        ), sel, selArgs, if (action == "search") null else "${ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP} DESC")?.use { c ->
            val out = StringBuilder(if (action == "search") "搜索「$query」的联系人：\n" else "最近更新联系人：\n")
            var n = 0
            while (c.moveToNext() && n < 20) {
                out.appendLine("${n + 1}. ${c.getString(0)}：${c.getString(1)}")
                n++
            }
            if (n == 0) return ToolOutcome("没有找到匹配的联系人")
            return ToolOutcome(out.toString().trim().take(MAX_TEXT))
        } ?: return ToolOutcome("无法读取通讯录")
    }

    /* ---------- phone_sms：短信 ---------- */

    private fun sms(context: Context, action: String, args: JsonObject): ToolOutcome {
        if (action == "send") {
            val address = needArg(args, "address") ?: return ToolOutcome("send 需要 address 参数")
            val body = needArg(args, "body") ?: return ToolOutcome("send 需要 body 参数")
            if (context.checkSelfPermission(Manifest.permission.SEND_SMS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                return ToolOutcome("发送短信需要 SEND_SMS 权限，请在「手机能力授权」中授予。")
            // 🔴 安全：AI 不能静默发短信——走系统确认界面（用户点发送才真正发出）
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$address")).apply {
                putExtra("sms_body", body)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
            return ToolOutcome("已打开系统短信确认界面（等待用户确认发送）：$address")
        }
        val address = needArg(args, "address")
        val resolver = context.contentResolver
        val sel: String?; val selArgs: Array<String>?
        when {
            action == "thread" && !address.isNullOrBlank() -> { sel = "${Telephony.Sms.ADDRESS}=?"; selArgs = arrayOf(address) }
            else -> { sel = "${Telephony.Sms.TYPE}<>?"; selArgs = arrayOf("3") }
        }
        resolver.query(Telephony.Sms.CONTENT_URI, arrayOf(
            Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE,
        ), sel, selArgs, "${Telephony.Sms.DATE} DESC")?.use { c ->
            val out = StringBuilder(if (address != null) "与 $address 的短信往来：\n" else "最近短信：\n")
            var n = 0
            while (c.moveToNext() && n < 20) {
                val dir = if (c.getInt(3) == Telephony.Sms.MESSAGE_TYPE_SENT) "我→" else "→我"
                out.appendLine("[${df.format(Date(c.getLong(2)))}] $dir ${c.getString(0)}：${c.getString(1).take(120)}")
                n++
            }
            if (n == 0) return ToolOutcome("没有读取到短信")
            return ToolOutcome(out.toString().trim().take(MAX_TEXT))
        } ?: return ToolOutcome("无法读取短信")
    }

    /* ---------- phone_calls：通话 ---------- */

    private fun calls(context: Context, action: String, args: JsonObject): ToolOutcome {
        if (action == "call") {
            val number = needArg(args, "number") ?: return ToolOutcome("call 需要 number 参数")
            if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                return ToolOutcome("直接拨号需要 CALL_PHONE 权限。未授予时可改用系统拨号盘。")
            // 🔴 安全：ACTION_CALL 直接拨出；改 ACTION_DIAL 走系统拨号盘由用户确认
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return ToolOutcome("已发起对 $number 的拨号（系统会显示通话界面）。")
        }
        context.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(
            CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE,
            CallLog.Calls.DATE, CallLog.Calls.DURATION,
        ), null, null, "${CallLog.Calls.DATE} DESC")?.use { c ->
            val out = StringBuilder("最近通话：\n")
            var n = 0
            while (c.moveToNext() && n < 20) {
                val type = when (c.getInt(2)) {
                    CallLog.Calls.OUTGOING_TYPE -> "呼出"
                    CallLog.Calls.INCOMING_TYPE -> "呼入"
                    CallLog.Calls.MISSED_TYPE -> "未接"
                    else -> "其他"
                }
                val dur = c.getLong(4)
                out.appendLine("[${df.format(Date(c.getLong(3)))}] $type ${c.getString(1)?.takeIf { it.isNotBlank() } ?: c.getString(0)}" +
                    if (dur > 0) "（${dur}s）" else "")
                n++
            }
            if (n == 0) return ToolOutcome("通话记录为空")
            return ToolOutcome(out.toString().trim().take(MAX_TEXT))
        } ?: return ToolOutcome("无法读取通话记录")
    }

    /* ---------- phone_calendar：日历 ---------- */

    private fun calendar(context: Context, action: String, args: JsonObject): ToolOutcome {
        val resolver = context.contentResolver
        if (action == "add") {
            val title = needArg(args, "title") ?: return ToolOutcome("add 需要 title 参数")
            val start = args["start_millis"]?.jsonPrimitive?.longOrNull ?: return ToolOutcome("add 需要 start_millis（毫秒时间戳）")
            val dur = args["duration_min"]?.jsonPrimitive?.longOrNull ?: 30L
            val calId = resolver.query(CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else null
            } ?: return ToolOutcome("设备上没有可用日历账户")
            val values = android.content.ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calId)
                put(CalendarContract.Events.TITLE, title)
                put(CalendarContract.Events.DTSTART, start)
                put(CalendarContract.Events.DTEND, start + dur * 60_000)
                put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id)
            }
            val uri = resolver.insert(CalendarContract.Events.CONTENT_URI, values)
            return if (uri != null) ToolOutcome("已创建日程「$title」：${df.format(Date(start))}，持续 $dur 分钟")
            else ToolOutcome("写入日程失败")
        }
        val now = System.currentTimeMillis()
        resolver.query(CalendarContract.Events.CONTENT_URI, arrayOf(
            CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART,
        ), "${CalendarContract.Events.DTSTART}>=?", arrayOf("$now"), "${CalendarContract.Events.DTSTART} ASC")?.use { c ->
            val out = StringBuilder("接下来的日程：\n")
            var n = 0
            while (c.moveToNext() && n < 15) {
                out.appendLine("[${df.format(Date(c.getLong(1)))}] ${c.getString(0).take(40)}")
                n++
            }
            if (n == 0) return ToolOutcome("日历上没有即将到来的日程")
            return ToolOutcome(out.toString().trim().take(MAX_TEXT))
        } ?: return ToolOutcome("无法读取日历")
    }

    /* ---------- phone_media：媒体库 ---------- */

    private fun media(context: Context, action: String, args: JsonObject): ToolOutcome {
        val resolver = context.contentResolver
        if (action == "get_image") {
            val id = args["id"]?.jsonPrimitive?.longOrNull ?: return ToolOutcome("get_image 需要 id 参数")
            val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "$id")
            val b64 = resolver.openInputStream(uri)?.use { input ->
                val bytes = input.readBytes()
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                var sample = 1
                while (maxOf(opts.outWidth, opts.outHeight) / sample > 1024) sample *= 2
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?: return ToolOutcome("照片解码失败")
                val out = java.io.ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                bmp.recycle()
                android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
            } ?: return ToolOutcome("找不到该照片（可能已被删除）")
            return ToolOutcome("已附上照片（id=$id）缩略图，请用多模态视觉能力直接查看。", imageBase64 = b64)
        }
        val collection: Uri = when (action) {
            "videos" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "audios" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val label = when (action) { "videos" -> "视频"; "audios" -> "音频"; else -> "照片" }
        resolver.query(collection, arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED,
        ), null, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
            val out = StringBuilder("最近$label" + (if (action == "photos") "（get_image(id) 可把某张发给模型看）" else "") + "：\n")
            var n = 0
            while (c.moveToNext() && n < 10) {
                out.appendLine("id=${c.getLong(0)}｜${c.getString(1)}｜${df.format(Date(c.getLong(2) * 1000))}")
                n++
            }
            if (n == 0) return ToolOutcome("媒体库中没有$label")
            return ToolOutcome(out.toString().trim().take(MAX_TEXT))
        } ?: return ToolOutcome("无法读取媒体库")
    }

    /* ---------- phone_location：位置 ---------- */

    private fun location(context: Context, action: String): ToolOutcome {
        if (action != "current") return ToolOutcome("phone_location 仅支持 action=current")
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        val best = listOf(android.location.LocationManager.GPS_PROVIDER,
            android.location.LocationManager.NETWORK_PROVIDER,
            android.location.LocationManager.PASSIVE_PROVIDER
        ).mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }.maxByOrNull { it.time }
        return if (best != null) {
            val age = (System.currentTimeMillis() - best.time) / 1000
            ToolOutcome("最近已知位置（${age}s 前，精度 ±${best.accuracy.toInt()}m）：lat=${best.latitude}, lon=${best.longitude}" +
                (best.altitude.takeIf { it != 0.0 }?.let { "，海拔=${it.toInt()}m" } ?: "") +
                "\n这是「最近已知」位置；实时定位需要应用在前台持续请求，精度以 GPS 为准。")
        } else ToolOutcome("设备还没有任何已知位置记录（定位服务可能关闭，或应用从未定位过）。")
    }

    /* ---------- phone_alarm：闹钟/计时器 ---------- */

    private fun alarm(context: Context, action: String, args: JsonObject): ToolOutcome {
        val label = needArg(args, "label")
        when (action) {
            "alarm" -> {
                val hour = args["hour"]?.jsonPrimitive?.intOrNull
                val minute = args["minute"]?.jsonPrimitive?.intOrNull
                if (hour == null || minute == null) return ToolOutcome("alarm 需要 hour 与 minute（24 小时制）")
                val intent = Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
                    putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
                    putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                    label?.let { putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, it) }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return ToolOutcome("已通过系统时钟设置闹钟 ${"%02d".format(hour)}:${"%02d".format(minute)}${label?.let { "（$it）" } ?: ""}。")
            }
            "timer" -> {
                val seconds = args["seconds"]?.jsonPrimitive?.intOrNull ?: return ToolOutcome("timer 需要 seconds 参数")
                val intent = Intent(android.provider.AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(android.provider.AlarmClock.EXTRA_LENGTH, seconds)
                    putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                    label?.let { putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, it) }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return ToolOutcome("已通过系统时钟设置 ${seconds}s 计时器${label?.let { "（$it）" } ?: ""}。")
            }
            else -> return ToolOutcome("phone_alarm 支持 alarm / timer")
        }
    }

    /* ---------- phone_apps：应用 ---------- */

    private fun apps(context: Context, action: String, args: JsonObject): ToolOutcome {
        val pm = context.packageManager
        when (action) {
            "launch" -> {
                val pkg = needArg(args, "package") ?: return ToolOutcome("launch 需要 package 参数")
                val intent = pm.getLaunchIntentForPackage(pkg)
                return if (intent != null) {
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    ToolOutcome("已启动应用 $pkg")
                } else ToolOutcome("应用 $pkg 不存在或没有可启动入口")
            }
            "open_details" -> {
                val pkg = needArg(args, "package") ?: return ToolOutcome("open_details 需要 package 参数")
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return ToolOutcome("已打开 $pkg 的应用详情页")
            }
            "uninstall" -> {
                val pkg = needArg(args, "package") ?: return ToolOutcome("uninstall 需要 package 参数")
                context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return ToolOutcome("已请求卸载 $pkg（系统会弹出确认，由用户决定）")
            }
            else -> {
                val q = (needArg(args, "query") ?: "").lowercase()
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val apps = pm.queryIntentActivities(intent, 0)
                    .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
                    .distinctBy { it.second }
                    .filter { q.isBlank() || it.first.lowercase().contains(q) || it.second.lowercase().contains(q) }
                    .sortedBy { it.first }
                    .take(25)
                val out = StringBuilder("已安装应用${if (q.isNotBlank()) "（匹配「$q」）" else ""}：\n")
                apps.forEach { out.appendLine("${it.first}（${it.second}）") }
                return ToolOutcome(out.toString().trim().take(MAX_TEXT))
            }
        }
    }

    /* ---------- phone_device：设备控制 ---------- */

    private fun device(context: Context, action: String, args: JsonObject): ToolOutcome {
        when (action) {
            "volume" -> {
                val type = needArg(args, "type") ?: "music"
                val percent = args["percent"]?.jsonPrimitive?.intOrNull
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val stream = if (type == "ring") AudioManager.STREAM_RING else AudioManager.STREAM_MUSIC
                val max = am.getStreamMaxVolume(stream)
                if (percent != null) {
                    am.setStreamVolume(stream, (max * percent.coerceIn(0, 100)) / 100, 0)
                    return ToolOutcome("已将${if (type == "ring") "铃声" else "媒体"}音量设为 $percent%")
                }
                return ToolOutcome("${if (type == "ring") "铃声" else "媒体"}音量当前 ${am.getStreamVolume(stream)}/$max")
            }
            "flashlight" -> {
                if (context.checkSelfPermission(Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    return ToolOutcome("手电筒需要 CAMERA 权限，请在「手机能力授权」中授予。")
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val torchCam = cm.cameraIdList.firstOrNull {
                    cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: return ToolOutcome("设备没有闪光灯")
                val on = args["on"]?.jsonPrimitive?.booleanOrNull ?: true
                cm.setTorchMode(torchCam, on)
                return ToolOutcome(if (on) "手电筒已打开" else "手电筒已关闭")
            }
            "vibrate" -> {
                val ms = args["ms"]?.jsonPrimitive?.longOrNull ?: 300L
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
                else @Suppress("DEPRECATION") v.vibrate(ms)
                return ToolOutcome("已震动 ${ms}ms")
            }
            "dnd" -> {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (!nm.isNotificationPolicyAccessGranted)
                    return specialDenied("勿扰开关需要「勿扰访问」特殊权限。")
                val on = args["on"]?.jsonPrimitive?.booleanOrNull ?: true
                nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_NONE)
                return ToolOutcome(if (on) "勿扰已开启（仅优先提醒）" else "勿扰已关闭")
            }
            "brightness" -> {
                if (!Settings.System.canWrite(context))
                    return specialDenied("修改亮度需要「修改系统设置」特殊权限。")
                val percent = args["percent"]?.jsonPrimitive?.intOrNull ?: return ToolOutcome("brightness 需要 percent 参数")
                Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, percent.coerceIn(1, 100) * 255 / 100)
                return ToolOutcome("亮度已设为 $percent%")
            }
            "panel" -> {
                val panel = needArg(args, "type") ?: "internet"
                val i = when (panel) {
                    "wifi" -> Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                    "volume" -> Intent(Settings.Panel.ACTION_VOLUME)
                    else -> Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
                return ToolOutcome("已打开系统${
                    when (panel) { "wifi" -> "网络连接"; "volume" -> "音量"; else -> "网络连接" } }面板")
            }
            else -> return ToolOutcome("phone_device 支持 volume/flashlight/vibrate/dnd/brightness/panel")
        }
    }

    /* ---------- phone_files：文件 ---------- */

    private fun files(context: Context, action: String, args: JsonObject): ToolOutcome {
        val resolver = context.contentResolver
        when (action) {
            "save_downloads" -> {
                val filename = needArg(args, "filename") ?: return ToolOutcome("save_downloads 需要 filename 参数")
                val content = needArg(args, "content") ?: return ToolOutcome("save_downloads 需要 content 参数")
                val values = android.content.ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                    put(MediaStore.MediaColumns.MIME_TYPE,
                        if (filename.endsWith(".md")) "text/markdown" else "text/plain")
                    if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = resolver.insert(
                    if (Build.VERSION.SDK_INT >= 29) MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    else MediaStore.Files.getContentUri("external"), values)
                    ?: return ToolOutcome("写入下载目录失败")
                resolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                return ToolOutcome("已保存到 下载/$filename（${content.length} 字符）")
            }
            "app_read" -> {
                val path = needArg(args, "path") ?: return ToolOutcome("app_read 需要 path 参数")
                // 🔴 路径穿越校验（与 app_write 一致）：canonical path 必须留在 filesDir 内
                if (path.contains("..")) return ToolOutcome("非法路径")
                val f = java.io.File(context.filesDir, path)
                if (runCatching { f.canonicalPath.startsWith(context.filesDir.canonicalPath) }.getOrDefault(false).not())
                    return ToolOutcome("非法路径")
                if (!f.exists()) return ToolOutcome("文件不存在：$path")
                return ToolOutcome(f.readText(Charsets.UTF_8).take(MAX_TEXT))
            }
            "app_write" -> {
                val path = needArg(args, "path") ?: return ToolOutcome("app_write 需要 path 参数")
                val content = needArg(args, "content") ?: return ToolOutcome("app_write 需要 content 参数")
                if (path.contains("..")) return ToolOutcome("非法路径")
                val f = java.io.File(context.filesDir, path)
                f.parentFile?.mkdirs()
                f.writeText(content, Charsets.UTF_8)
                return ToolOutcome("已写入应用私有文件 $path（${content.length} 字符）")
            }
            else -> return ToolOutcome("phone_files 支持 save_downloads/app_read/app_write")
        }
    }

    /* ---------- phone_screen：屏幕读取 / 全局动作 / 截图 ----------
     * 🔴 铁律：**不依赖无障碍**。读屏用 dumpsys + uiautomator dump，动作用 input keyevent，
     *    二者都走 [PrivilegedShell]（Shizuku / 无线调试 / USB / Root 任一即可）。
     *    无障碍只在已启用时作为"更快的补充"，绝不是前置条件。
     */

    private fun screen(context: Context, action: String): ToolOutcome {
        if (action == "capture") {
            val bytes = kotlinx.coroutines.runBlocking { screenshotMainScreen() }
                ?: return ToolOutcome("截图失败：没有可用的特权通道。\n" + PrivilegedShell.hint())
            val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            return ToolOutcome("已截取当前屏幕（${bytes.size / 1024} KB）。画面见附图。", b64)
        }
        return when (action) {
            "read" -> readScreen(context)
            "back" -> pressKey("back", 4, "已执行返回。")
            "home" -> pressKey("home", 3, "已回到主页。")
            "recents" -> pressKey("recents", 187, "已打开最近任务。")
            else -> ToolOutcome("未知 action：$action（支持 read / capture / back / home / recents）")
        }
    }

    /** 按键：特权通道优先，无障碍兜底（都不行才报错并给出"开一个就行"的指引）。 */
    private fun pressKey(accAction: String, keyCode: Int, okText: String): ToolOutcome {
        runCatching {
            PrivilegedShell.execBlocking("input keyevent $keyCode", 12_000)
            return ToolOutcome(okText)
        }
        val acc = com.seltran.service.SeltranAccessibilityService.perform(accAction)
        return if (acc) ToolOutcome("$okText（经无障碍服务）")
        else ToolOutcome("无法执行：没有可用的特权通道，无障碍服务也未启用。\n" + PrivilegedShell.hint())
    }

    /**
     * 读屏：先用 dumpsys 定位前台，再取可见文本。
     * 文本来源优先级：无障碍缓存（最快）→ uiautomator dump（特权通道，不需要无障碍）。
     */
    private fun readScreen(context: Context): ToolOutcome {
        val focus = runCatching {
            PrivilegedShell.execBlocking(
                "dumpsys window 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp' | head -6", 15_000,
            )
        }.getOrNull()
        val pkg = focus?.let {
            Regex("""([\w.]+)/[\w.$]+""").find(it)?.groupValues?.get(1)
        }

        // ① 无障碍缓存（若已启用，最省时）
        runCatching {
            if (com.seltran.service.SeltranAccessibilityService.instance != null) {
                val text = com.seltran.service.SeltranAccessibilityService.lastText
                if (text.isNotBlank()) {
                    val p = com.seltran.service.SeltranAccessibilityService.lastPkg ?: pkg
                    return ToolOutcome("前台应用：${p ?: "未知"}\n屏幕可见文本（无障碍缓存）：\n$text")
                }
            }
        }

        // ② uiautomator dump（特权通道，完全不需要无障碍）
        val dump = runCatching {
            PrivilegedShell.execBlocking(
                "uiautomator dump /data/local/tmp/cy_ui.xml >/dev/null 2>&1; " +
                    "cat /data/local/tmp/cy_ui.xml 2>/dev/null | head -c 260000; rm -f /data/local/tmp/cy_ui.xml",
                35_000,
            )
        }.getOrNull().orEmpty()

        if (dump.isBlank() || !dump.contains("<hierarchy")) {
            val head = focus?.trim()?.lines()?.firstOrNull()
            return ToolOutcome(
                buildString {
                    append("前台应用：${pkg ?: "未知"}")
                    if (!head.isNullOrBlank()) append("\n窗口焦点：$head")
                    append("\n没能取到界面文本：")
                    append(if (PrivilegedShell.canExec()) "uiautomator dump 本次无输出（界面可能在动画中，稍后重试）"
                    else "没有可用的特权通道。\n" + PrivilegedShell.hint())
                }
            )
        }

        val texts = Regex("""text="([^"]+)"""").findAll(dump)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(200)
            .toList()
        return ToolOutcome(
            "前台应用：${pkg ?: "未知"}\n屏幕可见文本（uiautomator，共 ${texts.size} 条）：\n" +
                texts.joinToString("\n") { "· $it" }
        )
    }

    /* ---------- phone_sys：Shizuku shell 级授权 ---------- */

    private fun sys(context: Context, action: String): ToolOutcome = when (action) {
        "shizuku_grant" -> {
            if (!ShizukuBridge.available())
                ToolOutcome("Shizuku 不可用：未安装 Shizuku 或服务未运行。请告知用户安装 Shizuku 并启动（无线调试或 root 模式），本应用设置页「系统能力 → Shizuku」可发起授权。")
            else if (!ShizukuBridge.granted())
                ToolOutcome("Shizuku 已运行但未授权本应用。请告知用户在设置「系统能力 → Shizuku」点「去授权」。")
            else {
                val perms = listOf(
                    Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS,
                    Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_CALL_LOG,
                    Manifest.permission.READ_CONTACTS, Manifest.permission.RECORD_AUDIO,
                )
                val results = ShizukuBridge.grantSelf(context.packageName, perms)
                val ok = results.filter { it.second }.map { it.first.substringAfterLast('.') }
                val fail = results.filter { !it.second }.map { it.first.substringAfterLast('.') }
                ToolOutcome(buildString {
                    append("Shizuku pm grant 完成：成功 ${ok.size} 项${if (ok.isNotEmpty()) "（${ok.joinToString()}）" else ""}；")
                    if (fail.isNotEmpty()) append("失败 ${fail.size} 项（${fail.joinToString()}）。")
                })
            }
        }
        else -> ToolOutcome("未知 action：$action")
    }
}

/* ---------- workspace / adb_shell / virtual_screen 执行 ---------- */

private fun workspace(action: String, args: JsonObject): ToolOutcome {
    val ctx = com.seltran.SeltranApp.instance
    fun arg(key: String): String? = args[key]?.jsonPrimitive?.contentOrNull
    val path = arg("path") ?: ""
    fun op(p: String, kind: String, bytes: Long = 0, chars: Long = 0, dir: Boolean = false) =
        com.seltran.data.FileOp(path = p, op = kind, bytes = bytes, chars = chars, dir = dir)
    return when (action) {
        "list" -> {
            val items = com.seltran.data.WorkspaceManager.list(ctx, path)
            val name = com.seltran.data.WorkspaceManager.displayName(ctx)
            if (items.isEmpty()) ToolOutcome("工作区[$name]/$path 为空", files = listOf(op(path.ifBlank { "/" }, "list", dir = true)))
            else ToolOutcome(
                "工作区[$name]/$path：\n" + items.joinToString("\n") { (n, d, s) ->
                    (if (d) "[目录] $n" else "$n（$s B）")
                },
                // 目录项逐条上报（真实 File.length()），界面能直接列出「这个目录里有什么、各多大」。
                // 封顶 40 条：一个上千文件的目录没必要全塞进一条工具记录里。
                files = items.take(40).map { (n, d, s) ->
                    com.seltran.data.FileOp(
                        path = if (path.isBlank()) n else "$path/$n",
                        op = "list", bytes = if (d) 0 else s, dir = d,
                    )
                },
            )
        }
        "read" -> {
            val p = path.ifBlank { "index.md" }
            val text = com.seltran.data.WorkspaceManager.read(ctx, p)
            ToolOutcome(text, files = listOf(op(p, "read", chars = text.length.toLong())))
        }
        "write" -> {
            val content = arg("content") ?: return ToolOutcome("write 需要 content")
            val r = com.seltran.data.WorkspaceManager.write(ctx, path, content)
            // 真实字节数：UTF-8 编码后的长度（中文一个字 3 字节，字符数会说谎）
            val bytes = content.toByteArray(Charsets.UTF_8).size.toLong()
            ToolOutcome(r, files = listOf(op(path, "write", bytes = bytes, chars = content.length.toLong())))
        }
        "mkdir" -> ToolOutcome(
            com.seltran.data.WorkspaceManager.mkdir(ctx, path),
            files = listOf(op(path, "mkdir", dir = true)),
        )
        "delete" -> {
            // 删之前先量一下体积：删完就再也问不出来了，而「删了 3 个文件共 12 MB」
            // 正是用户想看到的事实。
            val before = runCatching { com.seltran.data.WorkspaceManager.resolveAny(ctx, path)?.length() ?: 0L }
                .getOrDefault(0L)
            ToolOutcome(
                com.seltran.data.WorkspaceManager.delete(ctx, path),
                files = listOf(op(path, "delete", bytes = before)),
            )
        }
        else -> ToolOutcome("未知 action：$action")
    }
}

private fun adbShell(action: String, args: JsonObject): ToolOutcome {
    val ctx = com.seltran.SeltranApp.instance
    fun arg(key: String): String? = args[key]?.jsonPrimitive?.contentOrNull
    fun num(key: String): Int = arg(key)?.toIntOrNull() ?: 0
    return runCatching {
        kotlinx.coroutines.runBlocking {
            when (action) {
                "status" -> {
                    val st = com.seltran.net.AdbManager.state(ctx)
                    val ch = com.seltran.net.PrivilegedShell.statuses()
                        .joinToString("\n") { (if (it.ready) "● 可用  " else "○ 不可用 ") + it.kind.label + " — " + it.detail }
                    "本机无线调试：" + when {
                        st.bootstrapped -> "已固化常驻权限（uid 2000）"
                        st.paired && st.port > 0 -> "已配对 ${st.host}:${st.port}（未固化）"
                        st.paired -> "已配对未连接"
                        else -> "未配对"
                    } + "\n" + com.seltran.net.AdbRemote.describe() + "\n\n通道矩阵：\n" + ch
                }
                "self_connect" -> {
                    val r = com.seltran.net.AdbManager.autoConnect(ctx)
                    r
                }
                "bootstrap" -> {
                    val err = com.seltran.net.AdbBootstrap.ensureStarted(ctx)
                    if (err.isBlank()) "已固化：常驻特权进程运行中（uid 2000）。现在关 Wi-Fi、关无线调试、断 adb 都不影响，直到手机重启。"
                    else err
                }
                "devices" -> {
                    val usb = com.seltran.net.UsbAdbManager.devices(ctx)
                    val known = com.seltran.net.AdbRemote.knownTargets(ctx)
                    "USB 设备：" + (if (usb.isEmpty()) "未发现（对方需打开 USB 调试，且数据线支持传输）" else "\n" + usb.joinToString("\n")) +
                        "\n已连远程设备：" + com.seltran.net.AdbRemote.connectedTargets().joinToString(", ").ifBlank { "无" } +
                        "\n连过的远程设备：" + known.joinToString(", ") { "${it.label}(${it.host}:${it.port})" }.ifBlank { "无" }
                }
                "usb_connect" -> com.seltran.net.UsbAdbManager.connect(ctx, num("id"))
                "usb_shell" -> com.seltran.net.UsbAdbManager.shell(arg("cmd") ?: "")
                "remote_pair" -> {
                    val host = arg("host") ?: return@runBlocking "remote_pair 需要 host"
                    val pp = num("pair_port")
                    val code = arg("code") ?: return@runBlocking "remote_pair 需要 code（6 位）"
                    com.seltran.net.AdbRemote.pair(ctx, host, pp, code)
                }
                "remote_connect" -> {
                    val host = arg("host") ?: return@runBlocking "remote_connect 需要 host"
                    com.seltran.net.AdbRemote.connect(ctx, host, num("port"))
                }
                "remote_shell" -> com.seltran.net.AdbRemote.shell(arg("cmd") ?: "", arg("target"))
                "remote_list" -> com.seltran.net.AdbRemote.describe() + "\n" +
                    com.seltran.net.AdbRemote.knownTargets(ctx).joinToString("\n") { "· ${it.label} ${it.host}:${it.port}" }
                "remote_close" -> { com.seltran.net.AdbRemote.disconnect(arg("target")); "已断开远程设备" }
                else -> {
                    // 默认 = 在本机执行（走常驻特权/Shizuku/无线/USB 任一通道）
                    val cmd = arg("cmd") ?: "shell 需要 cmd"
                    com.seltran.net.AdbManager.shell(ctx, cmd)
                }
            }
        }
    }.map { ToolOutcome(it) }.getOrElse { ToolOutcome("ADB 执行失败：${it.message}") }
}

private fun rootShell(action: String, args: JsonObject): ToolOutcome {
    fun arg(key: String): String? = args[key]?.jsonPrimitive?.contentOrNull
    return when (action) {
        "check" -> {
            val ok = com.seltran.net.RootBridge.available()
            val probe = if (ok) runCatching { com.seltran.net.RootBridge.exec("id -u") }.getOrNull()?.trim() else null
            ToolOutcome(
                if (ok) "设备已 root（su 返回 uid=${probe ?: "?"}）。可用 root_shell.shell 执行任意命令；" +
                    "也可以 root_shell.bootstrap 把 root 权限固化成常驻特权（之后 App 内所有特权操作免授权弹窗）。"
                else "设备未 root，或 su 没授予本应用：检查 Magisk/KernelSU 的超级用户列表里是否允许了「Seltran」。",
            )
        }
        "bootstrap" -> {
            if (!com.seltran.net.RootBridge.available()) return ToolOutcome("设备未 root，无法用 root 固化")
            val err = com.seltran.net.AdbBootstrap.ensureStarted(com.seltran.SeltranApp.instance, force = true)
            ToolOutcome(if (err.isBlank()) "已用 root 固化常驻特权（uid 2000），之后无需 adb，重启后可用 root_shell.bootstrap 再固化一次。" else err)
        }
        else -> {
            val cmd = arg("cmd") ?: return ToolOutcome("shell 需要 cmd")
            val out = com.seltran.net.RootBridge.exec(cmd)
            ToolOutcome(out ?: "Root 执行失败（设备未 root 或未授予 su）")
        }
    }
}

private fun plugin(context: Context, action: String, args: JsonObject): ToolOutcome {
    fun arg(key: String): String? = args[key]?.jsonPrimitive?.contentOrNull
    val pm = com.seltran.data.PluginManager
    return when (action) {
        "list" -> {
            val ps = pm.list(context)
            ToolOutcome(
                if (ps.isEmpty())
                    "暂无已安装插件。插件 = 声明 meta-data com.seltran.plugin 的普通 APK，" +
                        "可在 设置›插件 里安装；需要它能被 AI 调用时还要实现能力 Provider（action=contract 有完整契约）。"
                else "已安装插件：\n" + ps.joinToString("\n") { p ->
                    val state = if (p.enabled) "启用" else "已停用（不向 AI 暴露工具）"
                    val cap = when {
                        !p.hasBridge -> "仅可拉起，未声明能力 Provider"
                        p.error.isNotBlank() -> p.error
                        p.toolCount == 0 -> "Provider 已声明但未返回工具"
                        else -> "提供 ${p.toolCount} 个工具：" + p.tools.joinToString(", ") { it.name }
                    }
                    "· ${p.name}（${p.pkg}，v${p.version}，$state）—— $cap"
                },
            )
        }
        "tools" -> {
            val pkg = arg("pkg").orEmpty()
            val p = pm.list(context).firstOrNull { it.pkg == pkg }
            ToolOutcome(
                when {
                    p == null -> "未找到插件 $pkg"
                    p.tools.isEmpty() -> "插件「${p.name}」没有向 AI 暴露工具" +
                        (if (p.error.isNotBlank()) "（${p.error}）" else "")
                    else -> "插件「${p.name}」的工具（可直接按 plugin_ 前缀调用）：\n" +
                        p.tools.joinToString("\n\n") { t ->
                            "· ${pm.prefixOf(p.pkg)}${t.name}\n  说明：${t.description.ifBlank { "（无）" }}\n  参数：${t.parametersJson}"
                        }
                },
            )
        }
        "launch" -> ToolOutcome(pm.launch(context, arg("pkg").orEmpty()))
        "enable", "disable" -> {
            val pkg = arg("pkg").orEmpty()
            if (pkg.isBlank()) return ToolOutcome("缺少 pkg")
            val on = action == "enable"
            pm.setEnabled(context, pkg, on)
            ToolOutcome(if (on) "已启用 $pkg（下一轮对话起其工具可用）" else "已停用 $pkg（不再向 AI 暴露任何工具）")
        }
        "install" -> {
            val path = arg("path").orEmpty()
            if (path.isBlank()) return ToolOutcome("缺少 path（本机 APK 绝对路径）")
            val f = java.io.File(path)
            if (!f.exists()) return ToolOutcome("文件不存在：$path")
            ToolOutcome(pm.install(context, android.net.Uri.fromFile(f)))
        }
        "uninstall" -> ToolOutcome(pm.uninstall(context, arg("pkg").orEmpty()))
        "contract" -> ToolOutcome(pm.contractDoc())
        else -> ToolOutcome("未知 action：$action")
    }
}

/** 用户画像：AI 在对话里自动记事实；用户自己填的字段只有用户能改。 */
private fun userProfileTool(context: Context, action: String, args: JsonObject): ToolOutcome {
    val repo = com.seltran.data.UserProfileRepository(context)
    return runCatching {
        kotlinx.coroutines.runBlocking {
            val p = repo.load()
            when (action) {
                "read" -> ToolOutcome(buildString {
                    append("用户画像（用户自己填写）：\\n")
                    append("称呼：").append(p.addressName.ifBlank { "（用户没填，不要臆造称呼）" }).append("\\n")
                    append("城市：").append(p.city.ifBlank { "（未填）" }).append("\\n")
                    append("职业：").append(p.occupation.ifBlank { "（未填）" }).append("\\n")
                    append("生日：").append(p.birthday.ifBlank { "（未填）" }).append("\\n")
                    append("偏好：").append(if (p.preferences.isEmpty()) "（未填）" else p.preferences.joinToString("、"))
                    append("\\nAI 已记住的事实（").append(p.facts.size).append("）：")
                    append(if (p.facts.isEmpty()) "（空）" else p.facts.joinToString("；"))
                })
                "remember" -> {
                    val fact = args["fact"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (fact.isBlank()) ToolOutcome("remember 需要 fact（一句话事实）")
                    else {
                        val next = p.withFact(fact)
                        repo.save(next)
                        ToolOutcome("已记住：$fact（共 ${next.facts.size} 条）")
                    }
                }
                "forget" -> {
                    val fact = args["fact"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val next = p.copy(facts = p.facts.filterNot { it == fact })
                    repo.save(next)
                    ToolOutcome(if (next.facts.size == p.facts.size) "没有这条记录" else "已忘记：$fact")
                }
                else -> ToolOutcome("未知 action：$action")
            }
        }
    }.getOrElse { ToolOutcome("用户画像操作失败：${it.message}") }
}

/**
 * 后台虚拟屏专用截图。**绝不调用 phone_screen / MediaTools.screenshot**（那些截的是主屏）。
 * 图片以 base64 随 ToolOutcome 回传，ChatViewModel 再以 user 消息发给模型；
 * OpenAiClient 会按 PNG/JPEG 真实签名生成 data URL，不再写死 jpeg 导致模型看到全黑。
 */
private fun virtualScreenCapture(context: Context): ToolOutcome {
    val st = kotlinx.coroutines.runBlocking {
        com.seltran.shower.ShowerScreen.screenshotDetailed(context, "default")
    }
    val bytes = st.bytes ?: return ToolOutcome("虚拟屏截图失败：" + st.detail)
    val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    val saved = runCatching {
        com.seltran.data.WorkspaceManager.writeBytes(
            context, "vscreen-" + System.currentTimeMillis() + ".png", bytes,
        )
    }.getOrNull()
    return ToolOutcome(
        buildString {
            append("已截取后台虚拟屏（")
            append(bytes.size / 1024)
            append(" KB，")
            append(st.width).append("x").append(st.height)
            append("，来源：").append(st.source).append("，格式：PNG）")
            if (saved != null) append("\n已存到 " + saved)
            append("\n").append(st.detail)
            if (st.source == "overlay-preview") {
                append("\n**注意画面是缩略预览**：点按坐标必须按上面比例换算成虚拟屏像素，不能直接照截图坐标点。")
            }
            append("\n画面已作为图片附在本条消息后面，请直接看图判断，不要说「一片黑」或「没有画面」。")
        },
        b64,
    )
}

private fun virtualScreen(context: Context, action: String, args: JsonObject): ToolOutcome {
    fun arg(key: String): String? = args[key]?.jsonPrimitive?.contentOrNull
    fun num(key: String, def: Int): Int = arg(key)?.toIntOrNull() ?: def
    val agent = "default"

    // 截图单独走：要把画面（base64）一并交给模型，而不是只给路径
    if (action == "screenshot") return virtualScreenCapture(context)

    return runCatching {
        kotlinx.coroutines.runBlocking {
            when (action) {
                "create" -> {
                    val id = com.seltran.shower.ShowerScreen.create(
                        context, agent, num("w", 0), num("h", 0), num("dpi", 0),
                    )
                    val size = com.seltran.shower.ShowerScreen.videoSize(agent)
                    val sizeText = if (size != null) "（" + size.first + "x" + size.second + "）" else ""
                    "虚拟屏已创建：displayId=" + id + sizeText + "。\n" +
                        "已经浮到桌面上了（贴边把手，点一下展开）。新建屏时会临时关掉开发者选项「强制使用桌面模式」，" +
                        "所以这块屏**不是 PC 投屏桌面**：正确形态是应用铺满整块屏，不是壁纸+小窗。\n" +
                        "用 apps 看能拉哪个应用，再 launch(pkg) 拉进去；launch 会回读真实落点与全屏状态。\n" +
                        "特权通道：" + com.seltran.net.PrivilegedShell.describe()
                }
                "status" -> {
                    val id = com.seltran.shower.ShowerScreen.displayId(agent)
                    val size = com.seltran.shower.ShowerScreen.videoSize(agent)
                    buildString {
                        if (id == null) {
                            append("虚拟屏未运行（可 create 创建）")
                        } else {
                            append("虚拟屏运行中：displayId=")
                            append(id)
                            if (size != null) {
                                append("（")
                                append(size.first)
                                append("x")
                                append(size.second)
                                append("）")
                            }
                            append("\n坐标范围：x 0~")
                            append((size?.first ?: 1) - 1)
                            append("，y 0~")
                            append((size?.second ?: 1) - 1)
                            append("（基于这块屏自身像素）")
                            append("\n顶层 Activity：")
                            append(topActivityOnDisplay(context, id) ?: "无（屏里可能只有桌面，需 launch 应用）")
                        }
                        append("\n特权通道：" + com.seltran.net.PrivilegedShell.describe())
                        append("\n强制桌面模式(全局开关)：" + runCatching {
                            com.seltran.net.PrivilegedShell.exec(
                                "settings get global force_desktop_mode_on_external_displays", 10_000,
                            ).trim()
                        }.getOrDefault("读取失败"))
                    }
                }
                "channels" -> {
                    val rows = com.seltran.net.PrivilegedShell.statuses()
                    "特权通道（任意一个就够，不需要同时开）：\n" + rows.joinToString("\n") {
                        "· " + it.kind.label + "：" + (if (it.ready) "可用" else "不可用") + " — " + it.detail
                    }
                }
                "top" -> {
                    val id = com.seltran.shower.ShowerScreen.displayId(agent)
                    if (id == null) "虚拟屏未运行，先 create"
                    else topActivityOnDisplay(context, id) ?: "该屏当前没有顶层 Activity（还没 launch 应用？）"
                }
                "apps" -> {
                    val list = launchableApps(context, 60)
                    if (list.isEmpty()) "读不到可启动应用清单（PackageManager 查询为空）"
                    else "可拉进虚拟屏的应用（应用名 — 包名），launch 时用包名：\n" +
                        list.joinToString("\n") { "· " + it.first + " — " + it.second }
                }
                "launch" -> {
                    val pkg = arg("pkg")
                    if (pkg == null) "launch 需要 pkg（不知道包名先调 apps）"
                    else {
                        val st = com.seltran.shower.ShowerScreen.launchDetailed(context, pkg, agent)
                        buildString {
                            append("launch(").append(pkg).append(")：")
                            append(if (st.landed) "成功" else "未成功")
                            append("；").append(st.detail)
                            if (st.component != null) append("\n解析到的启动组件：").append(st.component)
                            if (st.top != null) append("\n该屏顶层 Activity：").append(st.top)
                            if (st.landed) {
                                append("\n现在可以 screenshot 看界面；坐标按该屏自身像素（先 status 看宽高）。")
                            } else {
                                append("\n**不要把这次当成已打开**：当前屏里很可能仍是桌面/别的页面。" +
                                    "可先 key HOME 清掉主屏实例再 launch 重试，或 screenshot 自己核对。")
                            }
                        }
                    }
                }
                "tap" -> {
                    val x = num("x", 0)
                    val y = num("y", 0)
                    val r = com.seltran.shower.ShowerScreen.tapDetailed(agent, x, y)
                    if (r.first) "已点击 (" + x + ", " + y + ")；注入方式：" + r.second
                    else "点击失败：" + r.second + "。坐标必须是虚拟屏自身像素（先 status 看宽高 / screenshot 看比例）"
                }
                "swipe" -> {
                    val r = com.seltran.shower.ShowerScreen.swipeDetailed(
                        agent, num("x", 0), num("y", 0), num("x2", 0), num("y2", 0),
                    )
                    if (r.first) "已滑动；注入方式：" + r.second else "滑动失败：" + r.second
                }
                "type" -> {
                    val text = arg("text")
                    if (text == null) "type 需要 text"
                    else if (com.seltran.shower.ShowerScreen.type(context, text, agent))
                        "已输入 " + text.length + " 个字符（清空原内容后经剪贴板粘贴）"
                    else "输入失败：PASTE 没送进去（先 tap 一下输入框让它拿到焦点）"
                }
                "key" -> {
                    val kc = arg("keycode")
                    if (kc == null) "key 需要 keycode"
                    else {
                        val code = runCatching {
                            android.view.KeyEvent::class.java.getField(kc.uppercase()).getInt(null)
                        }.getOrNull()
                        if (code == null) "未知 keycode：" + kc
                        else {
                            val r = com.seltran.shower.ShowerScreen.keyDetailed(agent, code)
                            if (r.first) "已发送按键 " + kc + "；注入方式：" + r.second
                            else "按键发送失败：" + r.second
                        }
                    }
                }
                "destroy" -> {
                    com.seltran.shower.ShowerScreen.destroy(context, agent)
                    "虚拟屏已销毁，悬浮窗已摘掉"
                }
                else -> "未知 action：" + action
            }
        }
    }.map { r -> ToolOutcome(r) }.getOrElse { ToolOutcome("虚拟屏操作失败：" + it.message) }
}

/** 可启动应用清单（零特权，PackageManager 查询）。 */
private fun launchableApps(context: Context, limit: Int): List<Pair<String, String>> {
    val pm = context.packageManager
    val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
        .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
    val list = pm.queryIntentActivities(intent, 0)
        .mapNotNull { ri ->
            val pkg = ri.activityInfo?.packageName
            if (pkg == null) null
            else {
                val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
                label to pkg
            }
        }
        .distinctBy { it.second }
        .sortedBy { it.first }
    return if (list.size > limit) list.take(limit) else list
}

/** 读某块 display 上的顶层 Activity（dumpsys 过滤，避免整段 40KB+ 被截断）。 */
private fun topActivityOnDisplay(context: Context, displayId: Int): String? = runCatching {
    val out = kotlinx.coroutines.runBlocking {
        com.seltran.net.PrivilegedShell.exec("dumpsys activity activities", 20_000)
    }
    var inTarget = false
    for (line in out.lineSequence()) {
        val t = line.trim()
        if (t.startsWith("Display #")) {
            inTarget = t.startsWith("Display #" + displayId)
            continue
        }
        if (inTarget && t.contains("ActivityRecord{")) {
            return@runCatching t.take(160)
        }
    }
    null
}.getOrNull()

