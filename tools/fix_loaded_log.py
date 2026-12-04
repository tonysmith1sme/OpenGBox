import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\io_redirect.cpp'
s = io.open(P, encoding='utf-8').read()

old = '''    LOGI("opengbox-io loaded, hooks installed");'''
new = '''#if OBX_HAS_HOOK
    LOGI("opengbox-io loaded（inline hook 后端已启用：open/stat/写路径 + getuid）");
#else
    LOGI("opengbox-io loaded（降级模式：本 ABI 无 inline hook 后端，规则表/属性表可用但不接管 libc）");
#endif'''
assert old in s, '加载完成日志未找到'
s = s.replace(old, new, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('加载日志已按后端区分')
