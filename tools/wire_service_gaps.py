import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\systemservice\SystemServiceHooks.kt'
s = io.open(P, encoding='utf-8').read()

# 1) 增加 NOT_HOOKED 状态
old_status = '''        /** 尚未实现。 */
        MISSING,
    }'''
new_status = '''        /**
         * 不 hook，直接走宿主真实服务。
         *
         * 对这几类服务来说这才是**正确行为**：容器与宿主共享同一张网卡、同一个蓝牙适配器，
         * 伪造网络/蓝牙状态只会让应用判断错。代价是隔离不彻底（guest 看到的是宿主真实数据），
         * 所以单独列出来，不能算作"已接管"。
         */
        NOT_HOOKED,

        /** 尚未实现。 */
        MISSING,
    }'''
assert old_status in s
s = s.replace(old_status, new_status, 1)

# 2) 补齐 7 项
old_entries = '''        Entry("telephony", Status.OBSERVE_ONLY, "engine.systemservice.SystemServiceTapInstaller", "观察层（后续接入设备/运营商伪造）"),
    )'''
new_entries = '''        Entry("telephony", Status.OBSERVE_ONLY, "engine.systemservice.SystemServiceTapInstaller", "观察层（后续接入设备/运营商伪造）"),

        // ---- 以下 7 项：不 hook，走宿主真实服务 ----
        Entry("connectivity", Status.NOT_HOOKED, "-", "透传宿主：容器与宿主共享同一张网卡，伪造网络状态会让判断出错"),
        Entry("wifi", Status.NOT_HOOKED, "-", "透传宿主：同上（SSID/BSSID 会暴露真实网络，属隔离缺口）"),
        Entry("bluetooth", Status.NOT_HOOKED, "-", "透传宿主：容器共享宿主蓝牙适配器"),
        Entry("appops", Status.NOT_HOOKED, "-", "透传宿主：多数应用不直接调用"),
        Entry("storage", Status.NOT_HOOKED, "-", "透传宿主：返回宿主存储统计（应为容器目录，属隔离缺口）"),
        Entry("shortcut", Status.NOT_HOOKED, "-", "透传宿主：创建桌面快捷方式可能被系统拒绝，尚未验证"),
        Entry("jobscheduler", Status.MISSING, "-", "待实现：guest 注册的后台任务归属宿主 uid，可能静默失败或抛异常"),
    )'''
assert old_entries in s
s = s.replace(old_entries, new_entries, 1)

# 3) summary 增加"透传"一档
old_sum = '''    /** (已语义实现, 已挂载合计, 总数) */'''
new_sum = '''    /** 明确不 hook、走宿主真实服务的项。 */
    fun notHooked(): List<Entry> = ENTRIES.filter { it.status == Status.NOT_HOOKED }

    /** (已语义实现, 已挂载合计, 总数) */'''
assert old_sum in s
s = s.replace(old_sum, new_sum, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('SystemServiceHooks: 7 项已补入并如实标注')

# 4) summary 文案带上透传项
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\systemservice\SystemServiceHooks.kt'
s2 = io.open(P2, encoding='utf-8').read()
old2 = '''    /** 兼容旧签名：(已接管 = 语义实现 + 观察层, 总数) */'''
if old2 in s2:
    print('summary 结构确认存在')
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
