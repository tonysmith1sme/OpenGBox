"""通用版：从 dex 里反解某个 AIDL Stub 的 transaction code 表。

复用 dump_notification_codes.py 的解析逻辑，但类名与 dex 由参数给出：

    python dump_aidl_codes.py <dex> <类描述符> [方法名]

android 14+ 把 TRANSACTION_* 常量内联进 onTransact/Proxy 并删掉静态字段，
反射读不到；`getTransactionName()` 在 15 上也不可用。只能这样反解。
"""
import struct
import sys

PATH = sys.argv[1] if len(sys.argv) > 1 else r'.verify\job-dex.dex'
TARGET_CLASS = (sys.argv[2] if len(sys.argv) > 2
                else 'Landroid/app/job/IJobScheduler;').encode()
METHOD_ARG = sys.argv[3] if len(sys.argv) > 3 else None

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
assert target_sids, 'class descriptor not found: ' + TARGET_CLASS.decode()
target_tids = {i for i in range(tid_size)
               if struct.unpack_from('<I', data, tid_off + i * 4)[0] in target_sids}
class_data_off = None
for i in range(cd_size):
    if struct.unpack_from('<I', data, cd_off + i * 32)[0] in target_tids:
        class_data_off, = struct.unpack_from('<I', data, cd_off + i * 32 + 24)
        break
assert class_data_off, 'class_def not found'

p = class_data_off
static_fields, p = uleb(p)
instance_fields, p = uleb(p)
direct_methods, p = uleb(p)
virtual_methods, p = uleb(p)

# encoded_field 必须跳过，否则方法段错位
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
        methods.append((string_at(name_i).decode('utf-8', 'replace'), code_off))

print('--- methods (%d) ---' % len(methods))
for name, code_off in methods:
    print('  %-40s code_off=%d' % (name, code_off))

target = next((m for m in methods
               if m[0] in ('getTransactionName', 'getDefaultTransactionName')
               and m[1] > 0), None)
if target is None:
    print('no transaction-name method')
    sys.exit(0)
print('\nusing: %s (code_off=%d)' % target)

code_off = target[1]
registers, ins, outs, tries, debug_off, insns_size = struct.unpack_from('<4H2I', data, code_off)
insns_off = code_off + 16
insns = struct.unpack_from('<%dH' % insns_size, data, insns_off)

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

# dex 里这串字符串是逆序存的（notification 上验证过）
ordered = list(reversed([c for c in consts if c]))
print('const-strings=%d  ordered=%d  keys=%d' % (len(consts), len(ordered), len(keys)))

if len(ordered) == len(keys):
    print('\n=== code -> method ===')
    for k, v in zip(keys, ordered):
        mark = '  <== ' + METHOD_ARG if METHOD_ARG and v == METHOD_ARG else ''
        print('%3d  %s%s' % (k, v, mark))
else:
    print('数量不匹配，原样输出：')
    print('keys  :', keys)
    print('consts:', consts)
