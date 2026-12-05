"""列出某个 dex 里某个接口/类的全部方法签名（含参数类型描述符）。

用途：确认 IAccountManager 各 transaction 方法的**参数顺序**（getAuthToken 的
IAccountManagerResponse 在第几位、addAccount 是否以 response 打头），
这样才能按 AIDL 契约从 parcel 里正确读回调 binder。

    python tools/dump_iface_methods.py <dex> <类描述符>
"""
import struct
import sys

PATH = sys.argv[1]
TARGET = sys.argv[2].encode()

data = open(PATH, 'rb').read()

sid_off, = struct.unpack_from('<I', data, 0x3C)
sid_size, = struct.unpack_from('<I', data, 0x38)
tid_off, = struct.unpack_from('<I', data, 0x44)
tid_size, = struct.unpack_from('<I', data, 0x40)
mid_off, = struct.unpack_from('<I', data, 0x5C)
mid_size, = struct.unpack_from('<I', data, 0x58)


def uleb(off):
    result, shift = 0, 0
    while True:
        b = data[off]
        result |= (b & 0x7f) << shift
        off += 1
        if not b & 0x80:
            return result, off
        shift += 7


def string_at(idx):
    off, = struct.unpack_from('<I', data, sid_off + idx * 4)
    _, p = uleb(off)
    e = data.find(b'\x00', p)
    return data[p:e]


def type_at(idx):
    """type_ids → 描述符字符串（class/array/primitive 统一 decode）。"""
    raw, = struct.unpack_from('<I', data, tid_off + idx * 4)
    if raw >= sid_size:
        return '?'
    return string_at(raw).decode('utf-8', 'replace')


print('method_ids=%d strings=%d' % (mid_size, sid_size))

hits = {}
for i in range(mid_size):
    class_idx, proto_idx, name_idx = struct.unpack_from('<HHI', data, mid_off + i * 8)
    cls = type_at(class_idx)
    if cls != TARGET.decode():
        continue
    name = string_at(name_idx).decode('utf-8', 'replace')
    # proto_ids: shorty_idx(u32) return_type_idx(u32) parameters_off(u32)
    proto_size, = struct.unpack_from('<I', data, 0x48)
    proto_off, = struct.unpack_from('<I', data, 0x4C)
    if proto_idx >= proto_size:
        continue
    shorty_idx, ret_idx, params_off = struct.unpack_from('<III', data, proto_off + proto_idx * 12)
    ret = type_at(ret_idx)
    params = []
    if params_off:
        n, = struct.unpack_from('<I', data, params_off)
        for k in range(n):
            t_idx, = struct.unpack_from('<H', data, params_off + 4 + k * 2)
            params.append(type_at(t_idx))
    hits[name] = (ret, params)

for name in sorted(hits):
    ret, params = hits[name]
    print('%-36s (%s) -> %s' % (name, ', '.join(params), ret))
