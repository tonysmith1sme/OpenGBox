package com.tony.opengbox.core.installer

internal object ApkSetIdentity {
    fun validateBase(packageName: String, versionCode: Long, base: ManifestLauncher.Result): String? {
        if (!base.splitName.isNullOrEmpty()) return "base 不能是配置或功能 split"
        if (base.packageName != packageName || base.versionCode != versionCode)
            return "base manifest 身份无法确认"
        return null
    }

    fun validate(packageName: String, versionCode: Long, splits: List<ManifestLauncher.Result>): String? {
        val names = HashSet<String>()
        for (split in splits) {
            if (split.packageName != packageName || split.versionCode != versionCode)
                return "split 包名或版本与 base 不一致"
            val name = split.splitName
            if (name.isNullOrBlank()) return "split 缺少有效名称"
            if (!names.add(name)) return "split 名称重复：$name"
        }
        for (split in splits) {
            for (dependency in listOf(split.usesSplitName, split.configForSplit)) {
                if (!dependency.isNullOrEmpty() && dependency !in names)
                    return "split 依赖缺失：$dependency"
            }
        }
        return null
    }
}
