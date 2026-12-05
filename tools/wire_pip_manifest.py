"""缁欏鍣ㄩ〉锛圫lot1..64Activity + ProxyActivity锛夊姞涓婄敾涓敾鑳藉姏澹版槑銆?
涓轰粈涔堟瘡涓Ы浣嶉〉閮借鍔狅細椤甸潰鏄€愪釜妲戒綅杩涚▼鐨勫叆鍙?Activity锛岀郴缁熷彧鍏佽
manifest 閲屽０鏄庝簡 `supportsPictureInPicture` 鐨?Activity 杩涚敾涓敾锛?`resizeableActivity` 璁╃郴缁熷湪 PiP/鍒嗗睆鏃舵寜绐楀彛鑰屼笉鏄睆骞曟潵娴嬮噺銆?"""
import io
import re
import sys

PATH = sys.argv[1] if len(sys.argv) > 1 else r'OpenGBox-app\core\src\main\AndroidManifest.xml'
raw = io.open(PATH, encoding='utf-8').read()

pat = re.compile(r'(<activity\s+android:name="\.engine\.proxy\.Slot\d+Activity"[^>]*?)(\s*/>)')
count = 0


def fix(m):
    global count
    head, tail = m.group(1), m.group(2)
    if 'supportsPictureInPicture' in head:
        return m.group(0)
    count += 1
    return head + ' android:supportsPictureInPicture="true" android:resizeableActivity="true"' + tail


out = pat.sub(fix, raw)

APP = r'OpenGBox-app\app\src\main\AndroidManifest.xml'
app = io.open(APP, encoding='utf-8').read()
app_pat = re.compile(
    r'(<activity\s+android:name="com\.tony\.opengbox\.core\.engine\.proxy\.ProxyActivity"[^>]*?)(\s*/>)')
app_count = [0]


def fix_app(m):
    head, tail = m.group(1), m.group(2)
    if 'supportsPictureInPicture' in head:
        return m.group(0)
    app_count[0] += 1
    return head + ' android:supportsPictureInPicture="true" android:resizeableActivity="true"' + tail


app_out = app_pat.sub(fix_app, app)

io.open(PATH, 'w', encoding='utf-8', newline='\n').write(out)
io.open(APP, 'w', encoding='utf-8', newline='\n').write(app_out)
print('slot pages patched:', count)
print('ProxyActivity patched:', app_count[0])
