package com.tony.opengbox.core.onboarding

/**
 * APKMirror 拒绝程序化访问时，引导页需要改用系统浏览器打开它的页面。
 *
 * 背景：APKMirror 前面是 Cloudflare，实测三种客户端全部被挡：
 *
 * | 客户端 | 结果 |
 * |---|---|
 * | `HttpURLConnection`（带完整浏览器 UA/Accept/Sec-Fetch） | 403 |
 * | `curl`（任意 UA、任意 header 组合） | 403 |
 * | 应用内 WebView（真 Chrome 内核 + JS 执行） | 拿到的是拦截页（`release=0 dl=0`） |
 *
 * 也就是说这不是"请求头没写对"，而是机器人检测。能过的只有用户自己的浏览器，
 * 所以这里把 URL 抛给 UI，由它 `Intent.ACTION_VIEW` 打开，下载完再走「自行导入」。
 */
class BrowserFallbackRequired(
    val url: String,
    message: String,
) : Exception(message)
