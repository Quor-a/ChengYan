package com.seltran.core

import com.seltran.BuildConfig

/**
 * 对外 HTTP 请求的 User-Agent 唯一来源。
 *
 * 为什么要收口：此前每个发请求的地方各自写死 `Seltran/1.9`、`Seltran/1.9.76`，
 * 版本号一改就跟不上，第三方站点看到的是一个不存在的版本，排查问题时也会被误导。
 * 现在统一取 `BuildConfig.VERSION_NAME` —— 包里的版本是什么，UA 里就是什么。
 *
 * 用法：`SeltranUa.value`（形如 `Seltran/1.0.0`），需要后缀就自己拼
 * （`"${SeltranUa.value} SkillMarket"`）。
 */
object SeltranUa {
    val value: String = "Seltran/${BuildConfig.VERSION_NAME}"
}
