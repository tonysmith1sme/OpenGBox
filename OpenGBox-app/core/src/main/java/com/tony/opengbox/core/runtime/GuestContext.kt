package com.tony.opengbox.core.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.content.res.Resources
import android.view.LayoutInflater

/**
 * 给 guest Activity 用的 Context：
 *
 * - 包名、类加载器、资源全部指向容器内的那一个应用；
 * - 其余能力（getSystemService、权限、startActivity）先透传给宿主 Context，
 *   真正的系统服务 Hook 在 M3 接入。
 */
class GuestContext(
    hostContext: Context,
    private val guestPackage: String,
    private val guestClassLoader: ClassLoader,
    private val guestResources: Resources,
) : ContextWrapper(hostContext) {

    private val guestInflater: LayoutInflater by lazy {
        LayoutInflater.from(baseContext).cloneInContext(this)
    }

    override fun getPackageName(): String = guestPackage

    override fun getOpPackageName(): String = guestPackage

    override fun getClassLoader(): ClassLoader = guestClassLoader

    override fun getResources(): Resources = guestResources

    override fun getAssets(): AssetManager = guestResources.assets

    override fun getApplicationContext(): Context = this

    /** guest 的 LayoutInflater 必须绑定 guest Resources，否则布局里的自定义 View 找不到。 */
    fun inflater(): LayoutInflater = guestInflater
}
