package com.tony.opengbox.core.engine.context

import android.util.AtomicFile
import android.util.Xml
import java.io.File
import java.io.InputStream
import org.xmlpull.v1.XmlPullParser.END_TAG
import org.xmlpull.v1.XmlPullParser.START_TAG

/** Android's map XML subset used by SharedPreferences. */
internal object PreferenceXml {
    fun read(file: File): MutableMap<String?, Any> {
        if (!file.exists() && !File(file.path + ".bak").exists()) return linkedMapOf()
        return AtomicFile(file).openRead().use { read(it) }
    }

    fun read(stream: InputStream): MutableMap<String?, Any> {
        val xml = Xml.newPullParser().apply {
            setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            setInput(stream, "UTF-8")
        }
        require(xml.nextTag() == START_TAG && xml.name == "map")
        val result = linkedMapOf<String?, Any>()
        while (xml.nextTag() == START_TAG) {
            val key = xml.getAttributeValue(null, "name")
            val value: Any? = when (xml.name) {
                "string" -> xml.nextText()
                "set" -> linkedSetOf<String>().also { set ->
                    while (xml.nextTag() == START_TAG) {
                        require(xml.name == "string")
                        set.add(xml.nextText())
                    }
                    require(xml.name == "set")
                }
                else -> {
                    val raw = xml.getAttributeValue(null, "value")
                    val scalar = when (xml.name) {
                        "int" -> raw.toInt()
                        "long" -> raw.toLong()
                        "float" -> raw.toFloat()
                        "boolean" -> raw.toBooleanStrict()
                        "null" -> null
                        else -> error("Unsupported preference type")
                    }
                    require(xml.nextTag() == END_TAG)
                    scalar
                }
            }
            if (value != null) result[key] = value
        }
        require(xml.name == "map")
        return result
    }

    fun write(file: File, values: Map<String?, Any>) {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            val writer = Xml.newSerializer()
            writer.setOutput(output, "UTF-8")
            writer.startDocument("UTF-8", true)
            writer.startTag(null, "map")
            values.forEach { (key, value) ->
                val tag = when (value) {
                    is String -> "string"
                    is Int -> "int"
                    is Long -> "long"
                    is Float -> "float"
                    is Boolean -> "boolean"
                    is Set<*> -> "set"
                    else -> error("Unsupported preference type")
                }
                writer.startTag(null, tag)
                if (key != null) writer.attribute(null, "name", key)
                when (value) {
                    is String -> writer.text(value)
                    is Set<*> -> value.forEach {
                        writer.startTag(null, "string").text(it as String).endTag(null, "string")
                    }
                    else -> writer.attribute(null, "value", value.toString())
                }
                writer.endTag(null, tag)
            }
            writer.endTag(null, "map")
            writer.endDocument()
            writer.flush()
            atomic.finishWrite(output)
        } catch (e: Throwable) {
            atomic.failWrite(output)
            throw e
        }
    }
}
