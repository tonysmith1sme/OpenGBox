import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\utils\antidetect\AntiDetection.kt'
s = io.open(P, encoding='utf-8').read()

# ---------- 1) 替换 AntiDetectTargets：结构化档位 + GBox 明文清单 ----------
old_targets = '''object AntiDetectTargets {

    val SENSITIVE_KEYWORDS = listOf(
        "bpi", "pwcc", "dbmobile", "rcbc", "hanpass", "postbank",
        "bank", "pay", "wallet", "secure", "guard",
    )

    fun matches(packageName: String): Boolean {
        val lower = packageName.lowercase()
        return SENSITIVE_KEYWORDS.any { lower.contains(it) }
    }
}'''

new_targets = '''object AntiDetectTargets {

    /** 档位名。 */
    const val BANK = "bank"
    const val GAME = "game"
    const val SOCIAL = "social"
    const val DEFAULT = "default"

    /**
     * GBox 在 `client/k.java` 里逐条 `equals` 的包名（工程里唯一明文可见的那批）。
     *
     * 精确匹配优先于关键字匹配 —— 这些包的风控最具体，不该靠"名字里含 bank"去猜。
     */
    val EXACT: Map<String, String> = mapOf(
        // 银行 / 汇款
        "com.indivara.bpi" to BANK,
        "com.rcbc.mobilebanking" to BANK,
        "com.db.pwcc.dbmobile" to BANK,
        "de.postbank.bestsign" to BANK,
        "com.hanpass.remittance" to BANK,
        // 社交
        "com.facebook.katana" to SOCIAL,
        "com.facebook.orca" to SOCIAL,
        // 带反作弊的游戏
        "com.funtomic.matchmasters" to GAME,
    )

    /** 关键字兜底（名字里带这些就按对应档位处理）。 */
    private val KEYWORDS: List<Pair<String, String>> = listOf(
        "bpi" to BANK, "pwcc" to BANK, "dbmobile" to BANK, "rcbc" to BANK,
        "hanpass" to BANK, "postbank" to BANK,
        "bank" to BANK, "pay" to BANK, "wallet" to BANK, "remittance" to BANK,
        "facebook" to SOCIAL, "instagram" to SOCIAL, "whatsapp" to SOCIAL,
        "game" to GAME, "match" to GAME,
    )

    /** 兼容旧接口：是否属于敏感包。 */
    fun matches(packageName: String): Boolean = profileOf(packageName) != DEFAULT

    /** 该包属于哪个档位。 */
    fun profileOf(packageName: String): String {
        EXACT[packageName]?.let { return it }
        val lower = packageName.lowercase()
        KEYWORDS.firstOrNull { lower.contains(it.first) }?.let { return it.second }
        return DEFAULT
    }

    /** 档位 → 开关组合。 */
    fun configFor(profile: String): AntiDetectConfig = when (profile) {
        // 银行：全开，包括 Play 商店空快照（它们常查 Integrity）
        BANK -> AntiDetectConfig(
            hideHookTraces = true,
            spoofProcSelf = true,
            playIntegrityEmptySnapshot = true,
            forceEnabled = true,
        )

        GAME -> AntiDetectConfig(
            hideHookTraces = true,
            spoofProcSelf = true,
            playIntegrityEmptySnapshot = false,
            forceEnabled = true,
        )

        SOCIAL -> AntiDetectConfig(
            hideHookTraces = true,
            spoofProcSelf = true,
            playIntegrityEmptySnapshot = false,
            forceEnabled = false,
        )

        else -> AntiDetectConfig(
            hideHookTraces = true,
            spoofProcSelf = false,
            playIntegrityEmptySnapshot = false,
            forceEnabled = false,
        )
    }
}'''
assert old_targets in s
s = s.replace(old_targets, new_targets, 1)

# ---------- 2) defaultFor 用档位 ----------
old_default = '''    private fun defaultFor(packageName: String): AntiDetectConfig {
        val sensitive = AntiDetectTargets.matches(packageName)
        return AntiDetectConfig(
            hideHookTraces = true,
            spoofProcSelf = sensitive,
            playIntegrityEmptySnapshot = false,
            forceEnabled = sensitive,
        )
    }'''
new_default = '''    private fun defaultFor(packageName: String): AntiDetectConfig =
        AntiDetectTargets.configFor(AntiDetectTargets.profileOf(packageName))'''
assert old_default in s
s = s.replace(old_default, new_default, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('AntiDetection: 档位表已结构化')
