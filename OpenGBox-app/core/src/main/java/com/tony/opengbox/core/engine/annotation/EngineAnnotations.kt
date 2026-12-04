package com.tony.opengbox.core.engine.annotation

/**
 * 引擎注解（对应 GBox 的 `com.vlite.sdk.annotation`，4 个类）。
 *
 * 这些注解本身不做运行时处理，作用是**在代码里标明结构归属与约束**，
 * 让"这个类属于桩层/必须由引擎调用/不要直接 new"这类信息随代码走，而不是只写在文档里。
 */

/** 组件桩标记：带此注解的类必须是 manifest 里声明过的桩组件。 */
@Retention(AnnotationRetention.SOURCE)
@Target(AnnotationTarget.CLASS)
annotation class StubComponent(
    /** 族名（Activity / Service / ContentProvider …），与 ComponentProxyStubs.FAMILIES 对应。 */
    val family: String,
    /** 槽位号 1..100。 */
    val slot: Int,
)

/** 引擎内部实现：外部（UI 层）不应直接依赖，改由 ContainerEngine 门面转发。 */
@Retention(AnnotationRetention.SOURCE)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class EngineInternal(val reason: String = "")

/** 需要 guest 的 ClassLoader 才能加载的类型（不能落到宿主 ClassLoader）。 */
@Retention(AnnotationRetention.SOURCE)
@Target(AnnotationTarget.CLASS)
annotation class GuestClass

/** 生命周期由容器驱动（不是系统驱动）的方法：调用方必须遵守对应顺序。 */
@Retention(AnnotationRetention.SOURCE)
@Target(AnnotationTarget.FUNCTION)
annotation class ContainerDriven(val order: String)
