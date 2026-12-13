package com.tony.opengbox.core.installer

internal object SessionFileNames {
    fun isInternal(name: String): Boolean = name == "session.json" || name.startsWith("session.json.")
    fun requirePayload(name: String) {
        require(name.matches(Regex("[A-Za-z0-9_.-]+")) && name != "." && name != ".."
            && !isInternal(name)) { "Invalid session payload name" }
    }
}
