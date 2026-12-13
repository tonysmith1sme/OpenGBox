package com.tony.opengbox

import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope
import org.junit.Assert.*
import org.junit.Test

class GuestIntentEnvelopeTest {
    @Test fun parcelRoundTripPreservesNestedPayloadAndClipData() {
        val original = Intent("guest.action").apply {
            putExtra("nested", Bundle().apply { putString("value", "preserved") })
            clipData = ClipData.newPlainText("label", "clip-content")
        }
        val envelope = Intent("host.action").putExtra(GuestIntentEnvelope.ORIGINAL, original)
        val parcel = Parcel.obtain()
        try {
            envelope.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            val restored = GuestIntentEnvelope.restore(Intent.CREATOR.createFromParcel(parcel), javaClass.classLoader!!)
            assertEquals("guest.action", restored.action)
            assertEquals("preserved", restored.getBundleExtra("nested")!!.getString("value"))
            assertEquals("clip-content", restored.clipData!!.getItemAt(0).text.toString())
            assertFalse(restored.hasExtra(GuestIntentEnvelope.ORIGINAL))
        } finally { parcel.recycle() }
    }
}
