package com.tony.opengbox.probe

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import android.widget.TextView

/** The host and instrumentation APKs cannot load this class. */
class ScreenMarker(val value: String) : Parcelable {
    override fun describeContents() = 0
    override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeString(value)
    companion object {
        @JvmField val CREATOR = object : Parcelable.Creator<ScreenMarker> {
            override fun createFromParcel(source: Parcel) = ScreenMarker(requireNotNull(source.readString()))
            override fun newArray(size: Int) = arrayOfNulls<ScreenMarker>(size)
        }
    }
}

@Suppress("DEPRECATION")
class StateGuestActivity : Activity() {
    private val events = mutableListOf<String>()
    private val marker get() = "saved-" + intent.data?.lastPathSegment
    private var created: String? = null
    private var restored: String? = null
    private var reported = false

    private fun imageColors(): IntArray {
        val images = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            requireNotNull(intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
        } else listOf(requireNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)))
        val clip = requireNotNull(intent.clipData)
        check(images.size in 1..2 && clip.itemCount == images.size)
        check(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        check(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0)
        return images.mapIndexed { index, uri ->
            check(uri == Uri.parse("content://com.tony.opengbox.test.images/${index + 1}"))
            check(clip.getItemAt(index).uri == uri)
            requireNotNull(applicationContext.contentResolver.openInputStream(uri)).use {
                val bitmap = requireNotNull(android.graphics.BitmapFactory.decodeStream(it))
                try { bitmap.getPixel(0, 0) } finally { bitmap.recycle() }
            }
        }.toIntArray()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        events.add("create")
        created = savedInstanceState?.getParcelable<ScreenMarker>("fixture")?.value
        setContentView(TextView(this).apply { text = "Activity state fixture" })
    }

    override fun onStart() {
        super.onStart()
        events.add("start")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelable("fixture", ScreenMarker(marker))
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        events.add("restore")
        restored = savedInstanceState.getParcelable<ScreenMarker>("fixture")?.value
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        events.add("postCreate")
    }

    override fun onResume() {
        super.onResume()
        events.add("resume")
        if (reported) return
        reported = true
        Handler(Looper.getMainLooper()).post {
            val testRecreation = intent.getBooleanExtra("recreate", false)
            if (testRecreation && lastRecreated != marker && created == null) {
                lastRecreated = marker
                recreate()
            } else if (intent.hasExtra("return")) {
                if (intent.getStringExtra("return") == "resultCancelled") {
                    setResult(RESULT_CANCELED)
                } else {
                    val request = intent.data?.lastPathSegment
                    setResult(RESULT_OK, android.content.Intent().apply {
                        setDataAndType(android.net.Uri.parse("fixture://result/$request"), "text/plain")
                        clipData = android.content.ClipData.newPlainText("result", "picked-$request")
                        putExtra("result", ScreenMarker(restored ?: "result-$request"))
                    })
                }
                finish()
            } else {
                intent.report(if (testRecreation) "recreate" else "activity", details = Bundle().apply {
                    putString("created", created)
                    putString("restored", restored)
                    putString("lifecycle", events.joinToString(","))
                    putString("directory", applicationContext.filesDir.absolutePath)
                    putString("marker", intent.getParcelableExtra<ScreenMarker>("page-marker")?.value)
                    putString("clip", intent.clipData?.getItemAt(0)?.text?.toString())
                    putString("shared", intent.getStringExtra(android.content.Intent.EXTRA_TEXT))
                    if (intent.type == "image/png" && intent.hasCategory("$packageName.LOCAL_ONLY")) {
                        try { putIntArray("colors", imageColors()) }
                        catch (failure: Exception) { putString("imageError", failure.javaClass.simpleName) }
                    }
                })
                finish()
            }
        }
    }

    companion object {
        private var lastRecreated: String? = null
    }
}
