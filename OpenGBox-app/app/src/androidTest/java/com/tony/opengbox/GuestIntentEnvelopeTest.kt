package com.tony.opengbox

import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope
import org.junit.Assert.*
import org.junit.Test

class GuestIntentEnvelopeTest {
    class Payload(val value: String) : android.os.Parcelable {
        override fun describeContents() = 0
        override fun writeToParcel(destination: Parcel, flags: Int) { destination.writeString(value) }
        companion object {
            @JvmField val CREATOR = object : android.os.Parcelable.Creator<Payload> {
                override fun createFromParcel(source: Parcel) = Payload(requireNotNull(source.readString()))
                override fun newArray(size: Int): Array<Payload?> = arrayOfNulls(size)
            }
        }
    }

    @Test fun customParcelableUsesSuppliedLoaderAfterParcelRoundTrip() {
        val original = Intent("guest.custom").putExtra("payload", Payload("custom-value"))
        val wrapper = Intent().putExtra(GuestIntentEnvelope.ORIGINAL, original)
        val parcel = Parcel.obtain()
        try {
            wrapper.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            val requested = mutableListOf<String>()
            val loader = object : ClassLoader(javaClass.classLoader) {
                override fun loadClass(name: String, resolve: Boolean): Class<*> {
                    requested.add(name)
                    return super.loadClass(name, resolve)
                }
            }
            val restored = GuestIntentEnvelope.restore(Intent.CREATOR.createFromParcel(parcel), loader)
            @Suppress("DEPRECATION")
            val payload = restored.getParcelableExtra<Payload>("payload")
            assertEquals("custom-value", payload!!.value)
            assertTrue("Custom class must be resolved through supplied loader", requested.contains(Payload::class.java.name))
        } finally { parcel.recycle() }
    }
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
