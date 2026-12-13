package com.tony.opengbox

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import com.tony.opengbox.core.engine.servicehook.CrossProcProtocol
import org.junit.Assert.*
import org.junit.Test

class CrossProcIntentContractTest {
    @Test fun uriTransportLosesPayloadThatTypedParcelPreserves() {
        val original = Intent("fixture.BIND").apply {
            putExtra("nested", Bundle().apply { putString("value", "preserved") })
            clipData = ClipData.newRawUri("fixture", Uri.parse("content://fixture/item"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val uriCopy = requireNotNull(CrossProcProtocol.decodeIntent(CrossProcProtocol.encodeIntent(original)))
        assertNull(uriCopy.getBundleExtra("nested"))
        assertNull(uriCopy.clipData)
        val parcel = Parcel.obtain()
        try {
            val notifier = android.os.Binder()
            CrossProcProtocol.writePayload(parcel, CrossProcProtocol.Request("caller", "target", "Worker", null, original, "fixture:worker"))
            parcel.writeStrongBinder(notifier)
            parcel.setDataPosition(0)
            val request = CrossProcProtocol.readRequest(parcel)
            assertEquals("caller", request.callerPackage)
            assertEquals("target", request.targetPackage)
            assertEquals("fixture:worker", request.processName)
            val copy = requireNotNull(request.intent)
            assertSame(notifier, parcel.readStrongBinder())
            assertEquals("preserved", copy.getBundleExtra("nested")!!.getString("value"))
            assertEquals(Uri.parse("content://fixture/item"), copy.clipData!!.getItemAt(0).uri)
            assertEquals(original.flags, copy.flags)
        } finally { parcel.recycle() }
    }
}
