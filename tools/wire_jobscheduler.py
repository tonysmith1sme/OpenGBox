import io

# ---------- 1) ContainerEngine：接入 JobSchedulerBridge ----------
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\ContainerEngine.kt'
s = io.open(P, encoding='utf-8').read()

old = '''        com.tony.opengbox.core.engine.logger.Logger.i("notification bridge: $notificationResult")'''
new = '''        com.tony.opengbox.core.engine.logger.Logger.i("notification bridge: $notificationResult")

        // JobScheduler：guest 注册的后台任务归属宿主 uid，系统会以"包未安装"拒绝；
        // 这里直接应答成功但不真的调度（容器里不该跑后台任务）。
        jobSchedulerResult = runCatching {
            com.tony.opengbox.core.engine.systemservice.JobSchedulerBridge(
                log = { com.tony.opengbox.core.engine.logger.Logger.i("jobscheduler: $it") },
            ).install()
        }.getOrElse {
            com.tony.opengbox.core.engine.systemservice.JobSchedulerBridge.Result(
                false, "${it.javaClass.simpleName}: ${it.message}",
            )
        }
        com.tony.opengbox.core.engine.logger.Logger.i("job scheduler bridge: $jobSchedulerResult")'''
assert old in s
s = s.replace(old, new, 1)

# 字段与访问器
old_field = '''    private var amHookResult: com.tony.opengbox.core.engine.systemservice.AmHook.Result? = null'''
new_field = '''    private var amHookResult: com.tony.opengbox.core.engine.systemservice.AmHook.Result? = null
    private var jobSchedulerResult: com.tony.opengbox.core.engine.systemservice.JobSchedulerBridge.Result? = null'''
assert old_field in s
s = s.replace(old_field, new_field, 1)

old_acc = '''    fun notificationHookStatus(): com.tony.opengbox.core.engine.systemservice.NotificationBridge.Result? =
        notificationResult'''
new_acc = '''    fun notificationHookStatus(): com.tony.opengbox.core.engine.systemservice.NotificationBridge.Result? =
        notificationResult

    fun jobSchedulerStatus(): com.tony.opengbox.core.engine.systemservice.JobSchedulerBridge.Result? =
        jobSchedulerResult'''
assert old_acc in s
s = s.replace(old_acc, new_acc, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('ContainerEngine: JobSchedulerBridge 已接入')

# ---------- 2) SystemServiceHooks：jobscheduler 改为已实现 ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\systemservice\SystemServiceHooks.kt'
s2 = io.open(P2, encoding='utf-8').read()
old2 = '''        Entry("jobscheduler", Status.MISSING, "-", "待实现：guest 注册的后台任务归属宿主 uid，可能静默失败或抛异常"),'''
new2 = '''        Entry("jobscheduler", Status.IMPLEMENTED, "engine.systemservice.JobSchedulerBridge", "BinderTap：注册/取消直接应答成功，不实际调度"),'''
assert old2 in s2
s2 = s2.replace(old2, new2, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('SystemServiceHooks: jobscheduler 标记为已实现')
