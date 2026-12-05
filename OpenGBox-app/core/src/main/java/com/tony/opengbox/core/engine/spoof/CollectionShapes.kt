package com.tony.opengbox.core.engine.spoof

/**
 * 按**接口声明的返回类型**构造"空集合"。
 *
 * 系统 AIDL 里"列表"并不总是 `List`：
 * - 模块化之后常用 `ParceledListSlice`（wifi 模块还把它 repackage 到自己包名下）；
 * - 少数接口用 `Set` 或数组。
 *
 * 给错类型就是 `ClassCastException`（不是返回空值那种温和的降级），
 * 所以统一在这里按类型反射构造。
 */
object CollectionShapes {

    fun empty(returnType: Class<*>?, log: (String) -> Unit = {}): Any? {
        if (returnType == null) return emptyList<Any>()
        return when {
            returnType == List::class.java || returnType == java.util.List::class.java ->
                emptyList<Any>()

            returnType == Set::class.java || returnType == java.util.Set::class.java ->
                emptySet<Any>()

            returnType.isArray -> java.lang.reflect.Array.newInstance(returnType.componentType, 0)

            returnType.name.endsWith("ParceledListSlice") -> parceledSlice(returnType, log)

            else -> null
        }
    }

    /** `ParceledListSlice(List)` / `ParceledListSlice(MutableList)` 两种构造函数都试。 */
    private fun parceledSlice(type: Class<*>, log: (String) -> Unit): Any? {
        for (paramType in listOf(MutableList::class.java, List::class.java)) {
            val created = runCatching {
                val ctor = type.getConstructor(paramType)
                ctor.isAccessible = true
                ctor.newInstance(ArrayList<Any>())
            }.getOrNull()
            if (created != null) return created
        }
        log("构造 ${type.simpleName} 失败（MutableList/List 两种构造函数都没有）")
        return null
    }
}
