import io, os, shutil

ROOT = r'E:\OpenGBox\OpenGBox-app'


def patch(path, old, new, tag):
    p = os.path.join(ROOT, path)
    s = io.open(p, encoding='utf-8').read()
    assert old in s, '未找到：' + tag
    s = s.replace(old, new, 1)
    io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
    print('patched', tag)


# ---------- 1) 设置页：删「商店管线」入口与对应参数 ----------
patch(
    r'app\src\main\java\com\tony\opengbox\ui\settings\SettingsScreen.kt',
    '''                SettingsItem(
                    icon = Icons.Outlined.Shop,
                    title = "商店管线",
                    summary = "目录 JSON → 下载 → 装进容器（支持 split APK 与 OBB）",
                    chevron = true,
                    onClick = onStoreClick,
                )

''',
    '',
    '设置页 商店管线 条目',
)

patch(
    r'app\src\main\java\com\tony\opengbox\ui\settings\SettingsScreen.kt',
    '    onStoreClick: () -> Unit = {},\n',
    '',
    '设置页 onStoreClick 参数',
)

# ---------- 2) 导航：删 StoreScreen 分支 ----------
patch(
    r'app\src\main\java\com\tony\opengbox\ui\OpenGBoxApp.kt',
    '''    if (showStore) {
        com.tony.opengbox.ui.store.StoreScreen(onBack = {
            showStore = false
            vm.refresh()
        })
        return
    }

''',
    '',
    '导航 StoreScreen 分支',
)

patch(
    r'app\src\main\java\com\tony\opengbox\ui\OpenGBoxApp.kt',
    '    var showStore by rememberSaveable { mutableStateOf(false) }\n',
    '',
    'showStore 状态',
)

patch(
    r'app\src\main\java\com\tony\opengbox\ui\OpenGBoxApp.kt',
    '            onStoreClick = { showStore = true },\n',
    '',
    'onStoreClick 传参',
)

# ---------- 3) 引擎门面：删 store ----------
patch(
    r'core\src\main\java\com\tony\opengbox\core\ContainerEngine.kt',
    '''    /** 商店管线（目录 → 下载 → split/OBB 安装）。 */
    val store by lazy { com.tony.opengbox.core.store.StoreManager.of(appContext) }

''',
    '',
    'ContainerEngine.store',
)

# ---------- 4) 删目录与资源 ----------
targets = [
    r'core\src\main\java\com\tony\opengbox\core\store',
    r'app\src\main\java\com\tony\opengbox\ui\store',
    r'core\src\main\assets\store',
]
for t in targets:
    p = os.path.join(ROOT, t)
    if os.path.isdir(p):
        n = len(os.listdir(p))
        shutil.rmtree(p)
        print('removed dir', t, '(%d files)' % n)
    else:
        print('missing dir', t)

tests = [
    r'core\src\test\java\com\tony\opengbox\core\StoreCatalogTest.kt',
    r'core\src\test\java\com\tony\opengbox\core\UpdateCheckerTest.kt',
]
for t in tests:
    p = os.path.join(ROOT, t)
    if os.path.isfile(p):
        os.remove(p)
        print('removed test', t)
    else:
        print('missing test', t)
