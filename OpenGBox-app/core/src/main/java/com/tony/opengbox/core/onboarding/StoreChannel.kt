package com.tony.opengbox.core.onboarding

/**
 * 首次引导里的"一键安装商店"渠道。
 *
 * 每个渠道都有自己的固定来源，用户点一下就从那里取安装包装进容器 ——
 * 不需要先离开应用去浏览器里找 APK。
 */
enum class StoreChannel(
    val id: String,
    val displayName: String,
    val packageName: String,
    val tagline: String,
) {
    /**
     * Google 官方的 Play Store（`com.android.vending`），从 APKMirror 抓最新版本。
     *
     * 注意：这是**真 Play Store**，不是 microG 的商店伴侣 —— 它要求设备上有真正的
     * Google Play 服务（签名匹配），容器里配的是 microG，装进去通常起不来。
     * 需要在容器内跑商店的用户应该选 Aurora Store，或自行导入 microG 组件。
     */
    PLAY_STORE(
        id = "play_store",
        displayName = "Play Store",
        packageName = "com.android.vending",
        tagline = "Google 官方版，从 APKMirror 获取",
    ),

    /** Aurora Store：开源的 Google Play 第三方客户端。 */
    AURORA(
        id = "aurora",
        displayName = "Aurora Store",
        packageName = "com.aurora.store",
        tagline = "F-Droid 官方仓库，无需 Google 账号",
    ),
}
