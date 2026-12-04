import io, re

base = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\systemservice'

# ---------- 1) IntentSpec / route 支持「隐式 intent + setPackage 指向容器内应用」 ----------
p = base + r'\GuestIntentRouter.kt'
s = io.open(p, encoding='utf-8').read()

s = s.replace(
    '''data class IntentSpec(
    val componentPackage: String?,
    val componentClass: String?,
    val action: String?,
    val callingPackage: String?,
) {''',
    '''data class IntentSpec(
    val componentPackage: String?,
    val componentClass: String?,
    val action: String?,
    val callingPackage: String?,
    /** `Intent.setPackage(...)` 的值。隐式 intent（无 component）靠它定位容器内应用。 */
    val packageName: String? = null,
) {''', 1)

s = s.replace(
    '''        // 3) 隐式意图（无 component）：交回系统处理（浏览器/商店等）
        //    这里不猜"是哪个 guest 发的"，猜错会把外部跳转关进容器。
        return IntentRoute.PassThrough''',
    '''        // 3) 隐式意图 + setPackage 指向容器内应用 → 同样是容器内跳转。
        //    典型：Vending 的 MainActivity 用
        //    `Intent(ACTION_MAIN).setPackage("com.google.android.gms")` 拉起 microG 设置页。
        //    这类 intent 没有 component，若直接放行给系统，会拿到
        //    ActivityNotFoundException（guest 包根本没装进系统），外层 catch 再 Toast 报错。
        //    组件留空 → 由容器回落到该应用的 launcher Activity。
        spec.packageName?.takeIf { it in containerPackages }?.let { guest ->
            return IntentRoute.Guest(guest, spec.componentClass)
        }

        // 4) 其余隐式意图：交回系统处理（浏览器/商店等）
        //    这里不猜"是哪个 guest 发的"，猜错会把外部跳转关进容器。
        return IntentRoute.PassThrough''', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('router patched')

# ---------- 2) AmHook 传入 packageName，并把放行日志写实 ----------
p = base + r'\AmHook.kt'
s = io.open(p, encoding='utf-8').read()

s = s.replace(
    '''            action = original.action,
            callingPackage = callingIdx.takeIf { it >= 0 }?.let { args[it] as? String },
        )''',
    '''            action = original.action,
            callingPackage = callingIdx.takeIf { it >= 0 }?.let { args[it] as? String },
            packageName = original.`package`,
        )''', 1)

s = s.replace(
    '''                log(". 放行: " +
                    "action= pkg= caller=")''',
    '''                log(
                    "放行: action=${original.action} pkg=${original.`package`} " +
                        "comp=${original.component?.flattenToShortString() ?: "(无)"} " +
                        "caller=${spec.callingPackage ?: "(无)"}",
                )''', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('amhook patched')
