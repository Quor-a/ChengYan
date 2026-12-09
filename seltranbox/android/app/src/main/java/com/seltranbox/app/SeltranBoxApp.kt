package com.seltranbox.app

import android.app.Application
import com.seltranbox.core.bridge.ApiBridge
import com.seltranbox.debug.DebugServer
import com.seltranbox.packager.ScriptPackageLoader

/**
 * 应用入口：初始化全局上下文、通道注册表、日志、可选调试桥。
 * 发布构建不启动 DebugServer；开发构建绑定 127.0.0.1 并在通知栏明示。
 */
class SeltranBoxApp : Application() {

    lateinit var bridge: ApiBridge private set
    var debugToken: String? = null private set
    private var debugServer: DebugServer? = null

    override fun onCreate() {
        super.onCreate()
        // bridge = ApiBridgeImpl(...)  ← :api 模块，注入 channels / granted / limits
        if (BuildConfig.DEBUG) {
            val token = DebugServer.generateToken()
            debugToken = token
            // debugServer = DebugServer(token = token) { method, path, body -> dispatch(method, path, body) }.also { it.start() }
            // 通知栏提示「调试服务已开启：127.0.0.1:9317 配对码 xxxxxx」
        }
    }

    /** 安装脚本包：校验全过之前不执行包内任何一行代码。 */
    fun installPackage(zip: java.io.File) =
        ScriptPackageLoader.install(zip, java.io.File(filesDir, "packages"), null)

    override fun onTerminate() {
        debugServer?.stop()
        super.onTerminate()
    }
}
