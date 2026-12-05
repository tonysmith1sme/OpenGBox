package com.tony.opengbox.core

import com.tony.opengbox.core.engine.spoof.CollectionShapes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 按接口返回类型构造空集合。
 *
 * 蓝牙/快捷方式/wifi 的 AIDL 列表方法返回的并不总是 `List`：还有 `Set`、数组、
 * 以及模块化后的 `ParceledListSlice`。类型给错就是 `ClassCastException`（调用方直接崩），
 * 而不是温和的"拿到空值"。
 */
class CollectionShapesTest {

    @Test
    fun `List 与 Set 各按其类返回`() {
        assertEquals(emptyList<Any>(), CollectionShapes.empty(List::class.java))
        assertEquals(emptySet<Any>(), CollectionShapes.empty(Set::class.java))
    }

    @Test
    fun `数组返回同类型的空数组`() {
        val array = CollectionShapes.empty(Array<String>::class.java)
        assertTrue(array is Array<*>)
        assertEquals(0, (array as Array<*>).size)
    }

    @Test
    fun `不认识的类型返回 null 表示不接管`() {
        // null 会走"转发真实服务"，绝不会把伪造值硬塞给调用方
        assertNull(CollectionShapes.empty(String::class.java))
    }

    @Test
    fun `null 返回类型退化为空 List`() {
        assertEquals(emptyList<Any>(), CollectionShapes.empty(null))
    }
}
