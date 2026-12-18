package com.tony.opengbox.core.engine.systemservice

/** Default-user single-instance keys keep their pre-migration host job IDs. */
internal data class JobScope(
    val pkg: String, val user: Int, val instance: Int, val namespace: String?,
) {
    init { require(user >= 0 && instance > 0) }

    val owner = if (user == 0 && instance == 1) pkg else "u$user:i$instance:$pkg"
    val prefix = "$owner/${namespace.orEmpty()}/"
    fun key(jobId: Int) = "$prefix$jobId"

    fun ownsKey(identity: String): Boolean =
        identity.startsWith(prefix) && identity.substring(prefix.length).toIntOrNull() != null

    fun hostNamespace(name: String) = "opengbox.$owner.$name"
}
