package com.tony.opengbox.core.installer

internal object InstallerTransport {
    init { System.loadLibrary("opengbox-io") }
    external fun replace(installer: Any, transport: Any): Boolean
}
