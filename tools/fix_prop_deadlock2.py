import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\prop_redirect.cpp'
s = io.open(P, encoding='utf-8').read()

# 1) mutex -> recursive_mutex，彻底消除同类重入
s = s.replace('std::mutex g_prop_mutex;', 'std::recursive_mutex g_prop_mutex;', 1)
s = s.replace('std::lock_guard<std::mutex> lock(g_prop_mutex);',
              'std::lock_guard<std::recursive_mutex> lock(g_prop_mutex);')
s = s.replace('std::lock_guard<std::mutex> lock(g_prop_mutex)',
              'std::lock_guard<std::recursive_mutex> lock(g_prop_mutex)')

# 2) 两个写入口：日志移到锁外
old_add = '''    std::lock_guard<std::recursive_mutex> lock(g_prop_mutex);
    g_override[ks] = vs;
    g_blocked.erase(ks);
    LOGI("override prop: %s = %s", ks.c_str(), vs.c_str());
    return JNI_TRUE;'''
new_add = '''    {
        std::lock_guard<std::recursive_mutex> lock(g_prop_mutex);
        g_override[ks] = vs;
        g_blocked.erase(ks);
    }
    // 日志必须在锁外：liblog 内部会读系统属性（boot 期读 persist.log.tag 等），
    // 读属性又会走进 proxy_prop_find —— 持锁打日志会当场自锁
    //（实测现象：guest 卡在 attach 中途，进程存活、无崩溃、无后续日志）。
    LOGI("override prop: %s = %s", ks.c_str(), vs.c_str());
    return JNI_TRUE;'''
assert old_add in s
s = s.replace(old_add, new_add, 1)

old_block = '''    std::lock_guard<std::recursive_mutex> lock(g_prop_mutex);
    g_blocked.insert(ks);
    g_override.erase(ks);
    LOGI("block prop: %s", ks.c_str());
    return JNI_TRUE;'''
new_block = '''    {
        std::lock_guard<std::recursive_mutex> lock(g_prop_mutex);
        g_blocked.insert(ks);
        g_override.erase(ks);
    }
    LOGI("block prop: %s", ks.c_str());
    return JNI_TRUE;'''
assert old_block in s
s = s.replace(old_block, new_block, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('prop_redirect: 死锁二修（recursive_mutex + 日志移出锁）')
