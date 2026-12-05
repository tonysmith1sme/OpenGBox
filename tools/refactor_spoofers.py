"""把两个 spoofer 的构造参数从"值"改成"取值函数"（guest 切换后能跟着变）。"""
import io

LOC = r'core\src\main\java\com\tony\opengbox\core\engine\spoof\LocationSpoofer.kt'
TEL = r'core\src\main\java\com\tony\opengbox\core\engine\spoof\TelephonySpoofer.kt'

s = io.open(LOC, encoding='utf-8').read()
s = s.replace("""    private val hostContext: Context,
    private val config: SpoofConfig,
    private val log: (String) -> Unit,""",
"""    private val hostContext: Context,
    /** 每次读配置（guest 切换时能被 SpoofRuntime.activate 改掉）。 */
    private val config: () -> SpoofConfig,
    private val log: (String) -> Unit,""")
s = s.replace('"位置伪造：已接管（${config.latitude}, ${config.longitude}）"',
              '"位置伪造：已接管（${config().latitude}, ${config().longitude}）"')
s = s.replace("""    fun fakeLocation(provider: String = LocationManager.GPS_PROVIDER): Location = Location(provider).apply {
        latitude = config.latitude
        longitude = config.longitude
        accuracy = config.accuracyMeters""",
"""    fun fakeLocation(provider: String = LocationManager.GPS_PROVIDER): Location = Location(provider).apply {
        val cfg = config()
        latitude = cfg.latitude
        longitude = cfg.longitude
        accuracy = cfg.accuracyMeters""")
io.open(LOC, 'w', encoding='utf-8', newline='\n').write(s)
print('location ok')

s = io.open(TEL, encoding='utf-8').read()
s = s.replace("""    private val hostContext: Context,
    private val config: SpoofConfig,
    private val packageName: String,
    private val log: (String) -> Unit,""",
"""    private val hostContext: Context,
    private val config: () -> SpoofConfig,
    private val packageName: () -> String,
    private val log: (String) -> Unit,""")
s = s.replace("""    private val operator: OperatorInfo get() = config.operator

    private val imeiValue: String by lazy { SpoofIdentity.imei(packageName) }
    private val meidValue: String by lazy { SpoofIdentity.meid(packageName) }
    private val imsiValue: String by lazy { SpoofIdentity.imsi(packageName, operator) }
    private val iccidValue: String by lazy { SpoofIdentity.iccid(packageName) }
    private val msisdnValue: String by lazy { SpoofIdentity.msisdn(packageName) }""",
"""    private val operator: OperatorInfo get() = config().operator

    // 不缓存：guest 实例切换后（多开/换包名）标识要跟着变
    private val imeiValue: String get() = SpoofIdentity.imei(packageName())
    private val meidValue: String get() = SpoofIdentity.meid(packageName())
    private val imsiValue: String get() = SpoofIdentity.imsi(packageName(), operator)
    private val iccidValue: String get() = SpoofIdentity.iccid(packageName())
    private val msisdnValue: String get() = SpoofIdentity.msisdn(packageName())""")
io.open(TEL, 'w', encoding='utf-8', newline='\n').write(s)
print('telephony ok')
