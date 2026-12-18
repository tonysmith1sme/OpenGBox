package com.tony.opengbox.core

import com.tony.opengbox.core.engine.systemservice.GuestNotificationScope
import org.junit.Assert.*
import org.junit.Test

class NotificationRequestTest {
    private val pkg = "com.example.app"
    private val primary = GuestNotificationScope(pkg)
    private val owners = listOf(primary, GuestNotificationScope(pkg, 0, 2),
        GuestNotificationScope(pkg, 1), GuestNotificationScope("com.example.other"))

    @Test fun tagsDoNotCollideAcrossUsersInstancesOrPackages() {
        val tags = listOf(null, "", "a", "a|b", "null", "未读消息")
        val keys = owners.flatMap { owner -> tags.map { owner.tag(it) } }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(pkg, primary.tag(null))
        assertEquals(primary.tag("a"), GuestNotificationScope(pkg).tag("a"))
    }

    @Test fun independentGroupsAndChannels() {
        assertEquals(owners.size, owners.map { it.channel("messages") }.distinct().size)
        assertEquals(owners.size, owners.map { it.group("messages") }.distinct().size)
    }

    @Test fun rejectMalformedOwner() {
        assertTrue(runCatching { GuestNotificationScope("u1:i2:pkg") }.isFailure)
        assertTrue(runCatching { GuestNotificationScope(pkg, -1) }.isFailure)
        assertTrue(runCatching { GuestNotificationScope(pkg, 1, 0) }.isFailure)
    }
}
