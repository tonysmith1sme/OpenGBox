package com.tony.opengbox.core

import com.tony.opengbox.core.engine.systemservice.JobScope
import org.junit.Assert.*
import org.junit.Test

class JobScopeTest {
    @Test fun keysRespectIdentityAndKeepDefaultJobsReachable() {
        val scope = JobScope("fixture", 0, 1, null)
        assertEquals("fixture//99", scope.key(99))
        assertEquals("fixture/name/99", scope.copy(namespace = "name").key(99))
        assertEquals("opengbox.fixture.name", scope.hostNamespace("name"))
        val other = listOf(scope.copy(instance = 2), scope.copy(user = 1), scope.copy(pkg = "fixture2"))
        assertEquals(4, (other + scope).map { it.key(99) }.toSet().size)
        assertEquals(4, (other + scope).map { it.hostNamespace("test") }.toSet().size)
    }

    @Test fun cancelAllMatchesOneExactNamespaceIncludingSeparators() {
        val scope = JobScope("fixture", 0, 2, "upload")
        assertTrue(scope.ownsKey(scope.key(0)))
        assertTrue(scope.ownsKey(scope.key(Int.MIN_VALUE)))
        assertFalse(scope.ownsKey(scope.copy(namespace = "upload/sub").key(0)))
        assertFalse(scope.ownsKey(scope.copy(user = 1).key(0)))
        assertFalse(scope.ownsKey(scope.copy(instance = 1).key(0)))
        assertFalse(scope.ownsKey(scope.prefix))
    }
}
