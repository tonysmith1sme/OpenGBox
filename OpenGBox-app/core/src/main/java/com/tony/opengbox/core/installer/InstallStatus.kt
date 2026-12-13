package com.tony.opengbox.core.installer

/** Android legacy install results mapped to public PackageInstaller status values. */
internal object InstallStatus {
    fun publicStatus(legacy: Int): Int = when (legacy) {
        1 -> 0 // success
        -115, -22, -21 -> 3 // aborted / verification
        -113, -111, -17, -16, -14, -12, -9 -> 7 // incompatible
        -112, -13, -10, -8, -7, -6, -5, -1 -> 5 // conflict
        -20, -19, -18, -4 -> 6 // storage
        in -109..-100, -26, -25, -24, -23, -15, -11, -3, -2 -> 4 // invalid
        else -> 1 // failure
    }
}
