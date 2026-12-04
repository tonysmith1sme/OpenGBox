import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\context\GuestContext.kt'
s = io.open(p, encoding='utf-8').read()

# 1) imports
old_imp = '''import android.content.res.AssetManager
import android.content.res.Resources
import android.os.Build'''
new_imp = '''import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display'''
assert old_imp in s
s = s.replace(old_imp, new_imp, 1)

# 2) createConfigurationContext / createDisplayContext 覆写
old_get = '''    override fun getAssets(): AssetManager = guestResources.assets

    override fun getApplicationContext(): Context = this'''
new_get = '''    override fun getAssets(): AssetManager = guestResources.assets

    /**
     * Activity / AppCompat 在 `applyOverrideConfiguration`、`createConfigurationContext`
     * 这类调用里会"基于当前 Context 派生一个新 Context"。
     *
     * 不覆写的话，这一路会转发到宿主 `ContextImpl`，用**宿主的 AssetManager**
     * 新建 Resources —— guest 的 Activity 于是拿到一张没有 guest 资源的表。
     * 现象极具迷惑性：AssetManager 探针能读到 guest 资源，但 AppCompat 的
     * `ResourceManagerInternal.createDrawableIfNeeded` 取 `R.drawable.abc_vector_test`
     * 会抛 `Resources$NotFoundException`（栈里只有库代码，看不出是资源表换了）。
     */
    override fun createConfigurationContext(overrideConfiguration: Configuration): Context {
        val cfg = Configuration(guestResources.configuration)
        cfg.updateFrom(overrideConfiguration)
        val res = Resources(guestResources.assets, guestResources.displayMetrics, cfg)
        return ResourceOverrideContext(this, res)
    }

    /** 同上，密度/尺寸维度也要留在 guest 资源表上。 */
    override fun createDisplayContext(display: Display): Context {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display.getMetrics(metrics)
        val cfg = Configuration(guestResources.configuration)
        val res = Resources(guestResources.assets, metrics, cfg)
        return ResourceOverrideContext(this, res)
    }

    override fun getApplicationContext(): Context = this'''
assert old_get in s
s = s.replace(old_get, new_get, 1)

# 3) 轻量 Context：只把 Resources 换成 guest 那份
tail_anchor = '''    private val guestInflater: LayoutInflater by lazy {'''
helper = '''    /**
     * 只替换 Resources 的轻量 Context。
     *
     * `createConfigurationContext` 的语义就是"同一份资产、换一份 Configuration"，
     * 所以在资产仍是 guest 的前提下，只需要把 Resources 与 Theme 指过去。
     */
    private class ResourceOverrideContext(
        base: Context,
        private val res: Resources,
    ) : ContextWrapper(base) {
        private val overriddenTheme: Resources.Theme by lazy {
            res.newTheme().also { theme ->
                runCatching { theme.setTo(base.theme) }
            }
        }

        override fun getResources(): Resources = res

        override fun getAssets(): AssetManager = res.assets

        override fun getTheme(): Resources.Theme = overriddenTheme
    }

''' + tail_anchor
assert tail_anchor in s
s = s.replace(tail_anchor, helper, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestContext.createConfigurationContext patched')
