package com.tony.opengbox.core.installer

internal object InstallerTransport {
    init { System.loadLibrary("opengbox-io") }
    external fun create(transport: Any, installerPackage: String, userId: Int): android.content.pm.PackageInstaller?
    external fun replace(installer: Any, transport: Any): Boolean
    external fun settingsTransport(provider: android.content.ContentProvider): Any?
}
