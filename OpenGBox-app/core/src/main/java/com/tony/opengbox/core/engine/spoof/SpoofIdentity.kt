package com.tony.opengbox.core.engine.spoof

/**
 * 容器内的"运营商"身份（`MCC+MNC` 决定应用看到的 network/sim 归属）。
 *
 * 为什么需要：真机与模拟器的差别极大 —— 模拟器常常没有 SIM（`getSimState()=ABSENT`、
 * `getSubscriberId()` 抛异常或返回 null），而多数应用把"没有运营商"当成异常环境
 * （注册风控、设备指纹、区域判断都会看它）。
 */
data class OperatorInfo(
    val mcc: String,
    val mnc: String,
    val operatorName: String,
    val countryIso: String = "cn",
) {
    /** AOSP 的 `numeric` 表示：MCC+MNC（例如 `46000`）。 */
    val numeric: String get() = mcc + mnc

    companion object {
        val CHINA_MOBILE = OperatorInfo("460", "00", "中国移动")
        val CHINA_UNICOM = OperatorInfo("460", "01", "中国联通")
        val CHINA_TELECOM = OperatorInfo("460", "03", "中国电信")
        val DEFAULT = CHINA_MOBILE

        /** 已知 numeric → 运营商；未知时按 MCC 兜底，再退化到默认。 */
        fun of(numeric: String?): OperatorInfo {
            val n = numeric?.trim().orEmpty()
            if (n.isEmpty()) return DEFAULT
            return listOf(CHINA_MOBILE, CHINA_UNICOM, CHINA_TELECOM)
                .firstOrNull { it.numeric == n }
                ?: DEFAULT
        }
    }
}

/**
 * 容器内的假身份标识（IMEI / IMSI / ICCID / 手机号 / Android ID）。
 *
 * 设计要求：
 * 1. **确定性** —— 同一个包名每次算出来一样（应用会自己缓存并做前后比对，
 *    每次启动都变等于自曝）；
 * 2. **格式合法** —— IMEI/ICCID 带正确的 Luhn 校验位，`TelephonyManager.isValid` 那类
 *    本地校验不会失败；
 * 3. **互不相同** —— 不同包派生不同值，避免多开时两个实例撞成同一台设备。
 */
object SpoofIdentity {

    /** FNV-1a 64bit：稳定、跨进程一致（不能依赖 `hashCode`，它按进程随机化的 string hash）。 */
    fun stableSeed(text: String): Long {
        var hash = -0x340d631b7bdddcdbL // 14695981039346656037
        for (b in text.encodeToByteArray()) {
            hash = hash xor (b.toLong() and 0xff)
            hash *= 0x100000001b3L
        }
        return if (hash < 0) -hash else hash
    }

    /** 由种子生成 [length] 位十进制串（首位非 0，避免被当成非法号段）。 */
    fun digits(seed: Long, length: Int): String {
        require(length > 0)
        val sb = StringBuilder(length)
        var x = seed or 1L
        repeat(length) { i ->
            // LCG：64bit 溢出是定义行为，结果稳定且分布均匀
            x = x * 6364136223846793005L + 1442695040888963407L
            var d = ((x ushr 33) % 10).toInt()
            if (i == 0 && d == 0) d = 7
            sb.append(d)
        }
        return sb.toString()
    }

    /** 补上 Luhn 校验位（返回 length+1 位）。 */
    fun withLuhn(body: String): String = body + luhnCheckDigit(body)

    fun luhnCheckDigit(body: String): Char {
        var sum = 0
        var double = true // 校验位在末尾：从右往左，body 的最右位需要 ×2
        for (ch in body.reversed()) {
            if (!ch.isDigit()) return '0'
            var d = ch - '0'
            if (double) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            double = !double
        }
        return ('0' + ((10 - sum % 10) % 10))
    }

    /** 校验 Luhn（IMEI/ICCID 的本地合法性检查都是这一套）。 */
    fun luhnValid(number: String): Boolean {
        if (number.length < 2 || number.any { !it.isDigit() }) return false
        return luhnCheckDigit(number.dropLast(1)) == number.last()
    }

    /** 15 位 IMEI（TAC 段固定成 86 开头，看起来像国行设备）。 */
    fun imei(packageName: String, slot: Int = 0): String =
        withLuhn("86" + digits(stableSeed("$packageName#imei#$slot"), 12))

    /** 14 位 MEID（十六进制）。 */
    fun meid(packageName: String): String =
        "A1" + java.lang.Long.toHexString(stableSeed("$packageName#meid").coerceAtLeast(1))
            .uppercase().padStart(12, '0').takeLast(12)

    /** 15 位 IMSI：MCC+MNC(5) + MSIN(10)。 */
    fun imsi(packageName: String, operator: OperatorInfo = OperatorInfo.DEFAULT): String =
        operator.numeric + digits(stableSeed("$packageName#imsi"), 10)

    /** 20 位 ICCID（89 开头 + Luhn）。 */
    fun iccid(packageName: String): String =
        withLuhn("8986" + digits(stableSeed("$packageName#iccid"), 15))

    /** 手机号：+86 13x xxxx xxxx（国内号段）。 */
    fun msisdn(packageName: String): String {
        val tail = digits(stableSeed("$packageName#msisdn"), 9)
        return "+8613$tail"
    }

    /** 16 位十六进制的 Android ID（`Settings.Secure.ANDROID_ID` 的形状）。 */
    fun androidId(packageName: String): String =
        java.lang.Long.toHexString(stableSeed("$packageName#androidid")).padStart(16, '0').takeLast(16)

    /** 运营商名（`getNetworkOperatorName` / `getSimOperatorName`）。 */
    fun operatorName(packageName: String, operator: OperatorInfo = OperatorInfo.DEFAULT): String =
        operator.operatorName
}
