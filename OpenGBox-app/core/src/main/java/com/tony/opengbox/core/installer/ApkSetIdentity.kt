package com.tony.opengbox.core.installer

internal object ApkSetIdentity {
    fun validate(packageName: String, versionCode: Long, splits: List<ManifestLauncher.Result>): String? {
        val names = HashSet<String>()
        for (split in splits) {
            if (split.packageName != packageName || split.versionCode != versionCode)
                return "split 包名或版本与 base 不一致"
            val name = split.splitName
            if (name.isNullOrBlank()) return "split 缺少有效名称"
            if (!names.add(name)) return "split 名称重复：$name"
        }
        return null
    }
}
