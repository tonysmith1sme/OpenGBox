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
            parcel.writeTypedObject(original, 0)
            parcel.setDataPosition(0)
            val copy = requireNotNull(parcel.readTypedObject(Intent.CREATOR))
            assertEquals("preserved", copy.getBundleExtra("nested")!!.getString("value"))
            assertEquals(Uri.parse("content://fixture/item"), copy.clipData!!.getItemAt(0).uri)
            assertEquals(original.flags, copy.flags)
        } finally { parcel.recycle() }
    }
}
