package com.seltran.voicepet.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

/**
 * 悬浮宠物权限申请代理 Activity。
 *
 * Service 是前台服务，不能直接弹运行时权限对话框（没有 Activity context）。
 * 所有需要用户授权的入口（设置页开关、通知栏按钮）都先来这里，
 * 拿到权限后再启动 VoicePetService，避免服务起来却因缺权限啥也干不了。
 */
class VoicePetPermissionActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val wantShow = intent?.getBooleanExtra(EXTRA_WANT_SHOW, false) == true
        val wantTalk = intent?.getBooleanExtra(EXTRA_WANT_TALK, false) == true

        when {
            // 悬浮窗权限是特殊权限，只能用 ACTION_MANAGE_OVERLAY_PERMISSION 跳转
            wantShow && !Settings.canDrawOverlays(this) -> {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                Toast.makeText(this, "请开启悬浮窗权限后返回", Toast.LENGTH_LONG).show()
                finish()
            }
            // 录音是危险权限，走标准 requestPermissions
            wantTalk && (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) -> {
                requestPerm.launch(Manifest.permission.RECORD_AUDIO)
            }
            else -> {
                dispatch(wantShow, wantTalk)
                finish()
            }
        }
    }

    private val requestPerm = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            dispatch(
                intent?.getBooleanExtra(EXTRA_WANT_SHOW, false) == true,
                true,
            )
        } else {
            Toast.makeText(this, "需要录音权限才能语音对话", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    private fun dispatch(show: Boolean, talk: Boolean) {
        val i = Intent(this, com.seltran.voicepet.service.VoicePetService::class.java).setAction(
            when {
                talk -> com.seltran.voicepet.core.VoicePetActions.ACTION_START_TALK
                show -> com.seltran.voicepet.core.VoicePetActions.ACTION_SHOW
                else -> com.seltran.voicepet.core.VoicePetActions.ACTION_REFRESH
            }
        )
        androidx.core.content.ContextCompat.startForegroundService(this, i)
    }

    companion object {
        const val EXTRA_WANT_SHOW = "want_show"
        const val EXTRA_WANT_TALK = "want_talk"
    }
}
