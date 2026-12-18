package com.tony.opengbox

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

private val controller = Uri.parse("content://com.tony.opengbox.test.grantfixture")

internal fun releaseTestImages(context: Context) {
    requireNotNull(context.contentResolver.call(controller, "release", null, null))
}

internal fun withTestImages(context: Context, test: (List<Uri>) -> Unit) {
    val images = listOf(1, 2).map { Uri.parse("content://com.tony.opengbox.test.images/$it") }
    fun checkGrants(read: Boolean) {
        for (uri in images) {
            fun granted(flag: Int) = context.checkUriPermission(uri, Process.myPid(), Process.myUid(), flag) ==
                PackageManager.PERMISSION_GRANTED
            assertEquals(read, granted(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            assertFalse(granted(Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        }
    }
    try {
        val fixture = requireNotNull(context.contentResolver.call(controller, "prepare", null, null))
        assertNotEquals(Process.myUid(), fixture.getInt("uid"))
        checkGrants(true)
        test(images)
    } finally {
        releaseTestImages(context)
        checkGrants(false)
    }
}

class ShareGrantTest {
    @Test fun eligibilityRequiresMatchingReadGrantsOnEveryStream() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        fun route(target: Intent) = GuestShareRouteTest.parse(ctx, Intent.createChooser(target, "Fixture"))
        fun single(uri: Uri) = Intent(Intent.ACTION_SEND).setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(read)
        fun multi(list: List<Uri>) = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(list)).addFlags(read)
        lateinit var first: Uri
        withTestImages(ctx) { images ->
            first = images.first()
            assertNotNull(route(single(first)))
            assertNotNull(route(multi(images)))
            assertNull(route(single(first).setFlags(0)))
            assertNull(route(single(first).setType("text/plain")))
            assertNull(route(single(Uri.parse("file:///not-opened.png"))))
            assertNull(route(multi(emptyList())))
            assertNull(route(multi(images + Uri.parse("content://com.tony.opengbox.test.images/3"))))
            assertNull(route(multi(List(33) { first })))
            for (extra in listOf(Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION, Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)) {
                assertNull(route(single(first).addFlags(extra)))
                assertNull(GuestShareRouteTest.parse(ctx, Intent.createChooser(single(first), "Fixture").addFlags(extra)))
            }
            val other = android.content.ClipData.newRawUri("fixture", images.last())
            assertNull(route(single(first).apply { clipData = other }))
            assertNull(route(multi(images).apply { clipData = other }))
            assertNull(GuestShareRouteTest.parse(ctx, Intent.createChooser(single(first), "Fixture").apply { clipData = other }))
            assertNull(route(single(first).apply { clipData = android.content.ClipData.newIntent("fixture", Intent()) }))
        }
        assertNull(route(single(first)))
    }

    @Test fun syntheticImagesAreReadOnlyAndRevokedAfterTheTest() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        withTestImages(ctx) { images ->
            val colors = images.map {
                ctx.contentResolver.openInputStream(it)!!.use { input ->
                    android.graphics.BitmapFactory.decodeStream(input)!!.getPixel(0, 0)
                }
            }
            assertEquals(listOf(android.graphics.Color.BLUE, android.graphics.Color.GREEN), colors)
        }
    }
}
