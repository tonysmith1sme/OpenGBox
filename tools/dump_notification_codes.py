"""从 framework dex 里反解 INotificationManager$Stub 的 transaction code 表。

AIDL 生成的 getTransactionName(int) 实现是 switch(code){case 1: return "xxx"; ...}，
编译成 packed-switch，键就是 transaction code。Android 15 上常量已被内联、
静态字段被删，只能这样反查。
"""
import struct

PATH = r'.verify\framework-classes.dex'
TARGET_CLASS = b'Landroid/app/INotificationManager$Stub;'

data = open(PATH, 'rb').read()


def uleb(off):
    result = 0
    shift = 0
    while True:
        b = data[off]
        result |= (b & 0x7f) << shift
        off += 1
        if not (b & 0x80):
            return result, off
        shift += 7


sid_off, = struct.unpack_from('<I', data, 0x3C)[0],
sid_size, = struct.unpack_from('<I', data, 0x38)[0],
tid_off, = struct.unpack_from('<I', data, 0x44)[0],
tid_size, = struct.unpack_from('<I', data, 0x40)[0],
mid_off, = struct.unpack_from('<I', data, 0x5C)[0],
cd_off, = struct.unpack_from('<I', data, 0x64)[0],
cd_size, = struct.unpack_from('<I', data, 0x60)[0],


def string_at(idx):
    do, = struct.unpack_from('<I', data, sid_off + idx * 4)
    _, p = uleb(do)
    e = data.find(b'\x00', p)
    return data[p:e]


target_sids = {i for i in range(sid_size) if string_at(i) == TARGET_CLASS}
target_tids = {i for i in range(tid_size)
               if struct.unpack_from('<I', data, tid_off + i * 4)[0] in target_sids}
class_data_off = None
for i in range(cd_size):
    cls_idx, = struct.unpack_from('<I', data, cd_off + i * 32)
    if cls_idx in target_tids:
        class_data_off, = struct.unpack_from('<I', data, cd_off + i * 32 + 24)
        break
assert class_data_off, 'class not found'

p = class_data_off
static_fields, p = uleb(p)
instance_fields, p = uleb(p)
direct_methods, p = uleb(p)
virtual_methods, p = uleb(p)
print('static_fields=%d instance_fields=%d direct=%d virtual=%d'
      % (static_fields, instance_fields, direct_methods, virtual_methods))

# encoded_field 也是 uleb 对（field_idx_diff + access_flags），必须跳过，
# 否则 p 停在 fields 段里，后面方法全部错位
for _ in range(static_fields + instance_fields):
    _, p = uleb(p)
    _, p = uleb(p)

methods = []
for total in (direct_methods, virtual_methods):
    idx = 0
    for _ in range(total):
        diff, p = uleb(p)
        access, p = uleb(p)
        code_off, p = uleb(p)
        idx += diff
        _, _, name_i = struct.unpack_from('<HHI', data, mid_off + idx * 8)
        methods.append((string_at(name_i).decode('utf-8', 'replace'), code_off, access))

print('\n--- methods ---')
for name, code_off, access in methods:
    print('  %-32s code_off=%-8d access=%s' % (name, code_off, hex(access)))

target = next((m for m in methods if m[0] in ('getTransactionName', 'getDefaultTransactionName')), None)
assert target, 'transaction-name method not found'
print('\nusing method: %s (code_off=%d)' % (target[0], target[1]))

code_off = target[1]
registers, ins, outs, tries, debug_off, insns_size = struct.unpack_from('<4H2I', data, code_off)
insns_off = code_off + 16
insns = struct.unpack_from('<%dH' % insns_size, data, insns_off)
print('insns_size=%d' % insns_size)

payload_at = None
for i, w in enumerate(insns):
    if w == 0x0100 and i * 2 + 8 <= insns_size * 2:
        size, = struct.unpack_from('<H', data, insns_off + i * 2 + 2)
        if 0 < size < 400:
            payload_at = i
            break
assert payload_at is not None, 'packed-switch payload not found'

size, = struct.unpack_from('<H', data, insns_off + payload_at * 2 + 2)
first_key, = struct.unpack_from('<i', data, insns_off + payload_at * 2 + 4)
print('packed-switch size=%d first_key=%d' % (size, first_key))
keys = list(range(first_key, first_key + size))

consts = []
i = 0
while i < insns_size:
    op = insns[i]
    if op == 0x1A and i + 1 < insns_size:
        consts.append(string_at(insns[i + 1]).decode('utf-8', 'replace'))
        i += 2
    elif op == 0x1B and i + 2 < insns_size:
        idx, = struct.unpack_from('<I', data, insns_off + i * 2 + 2)
        consts.append(string_at(idx).decode('utf-8', 'replace'))
        i += 3
    else:
        i += 1

print('const-strings=%d' % len(consts))
if len(consts) == len(keys):
    print('\n=== code -> method ===')
    for k, v in zip(keys, consts):
        print('%3d  %s' % (k, v))
else:
    print('数量不匹配 keys=%d consts=%d' % (len(keys), len(consts)))
    print('keys  :', keys)
    print('consts:', consts)
