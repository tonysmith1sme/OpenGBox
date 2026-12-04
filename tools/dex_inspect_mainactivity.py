#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R49：最小 dex 解析 —— 列出指定类的每个方法里 invoke 到的方法名。

用途：确认 org.microg.vending.ui.MainActivity 到底有没有调用 setContent /
startActivity / GMS 相关方法，从而判断"为什么不建 UI"。

只实现需要的部分：string_ids / type_ids / proto_ids / method_ids / class_defs /
class_data_item（uleb128）/ code_item（insns 里扫 invoke-*）。
"""

import struct
import sys
import zipfile

APK = r"E:\OpenGBox\OpenGBox-app\core\src\main\assets\preset\com.android.vending-84022636-hw.apk"
TARGET = "Lorg/microg/vending/ui/MainActivity;"


class Dex:
    def __init__(self, b):
        self.b = b
        (
            self.string_ids_size, self.string_ids_off,
            self.type_ids_size, self.type_ids_off,
            self.proto_ids_size, self.proto_ids_off,
            self.field_ids_size, self.field_ids_off,
            self.method_ids_size, self.method_ids_off,
            self.class_defs_size, self.class_defs_off,
        ) = struct.unpack_from("<IIIIIIIIIIII", b, 0x38)

    def u32(self, off):
        return struct.unpack_from("<I", self.b, off)[0]

    def uleb(self, off):
        result = shift = 0
        while True:
            byte = self.b[off]
            off += 1
            result |= (byte & 0x7F) << shift
            if not byte & 0x80:
                return result, off
            shift += 7

    def string(self, idx):
        off = self.u32(self.string_ids_off + idx * 4)
        _, off = self.uleb(off)  # utf16 length
        end = self.b.find(b"\x00", off)
        return self.b[off:end].decode("utf-8", "replace")

    def type_name(self, idx):
        return self.string(self.u32(self.type_ids_off + idx * 4))

    def method(self, idx):
        off = self.method_ids_off + idx * 8
        class_idx, proto_idx, name_idx = struct.unpack_from("<HHI", self.b, off)
        return self.type_name(class_idx), self.string(name_idx)

    def classes(self):
        for i in range(self.class_defs_size):
            off = self.class_defs_off + i * 32
            class_idx = self.u32(off)
            class_data_off = self.u32(off + 24)
            yield self.type_name(class_idx), class_data_off

    def methods_of(self, class_data_off):
        b = self.b
        off = class_data_off
        sf, off = self.uleb(off)
        inf, off = self.uleb(off)
        dm, off = self.uleb(off)
        vm, off = self.uleb(off)
        out = []
        for count, is_virtual in ((dm, False), (vm, True)):
            idx = 0
            for _ in range(count):
                diff, off = self.uleb(off)
                _, off = self.uleb(off)  # access_flags
                code_off, off = self.uleb(off)
                idx += diff
                out.append((idx, code_off, is_virtual))
        return out

    def invoke_targets(self, code_off):
        """扫 code_item 的 insns，收集 invoke-* 引用的方法名。"""
        b = self.b
        insns_size = self.u32(code_off + 12)
        base = code_off + 16
        names = []
        i = 0
        while i < insns_size:
            unit = struct.unpack_from("<H", b, base + i * 2)[0]
            op = unit & 0xFF
            # invoke-virtual(0x6e) super(6f) direct(70) static(71) interface(72)
            # invoke-*/range: 0x74..0x78
            if 0x6E <= op <= 0x72 or 0x74 <= op <= 0x78:
                method_idx = struct.unpack_from("<H", b, base + (i + 1) * 2)[0]
                cls, name = self.method(method_idx)
                names.append(cls.split("/")[-1].rstrip(";") + "." + name)
                i += 3
                continue
            # 其它指令长度：粗略跳过（invoke 之外不追求精确，够用即可）
            i += 2 if op in (0x02, 0x03, 0x05, 0x06, 0x08, 0x09) else 1
        return names


def main():
    z = zipfile.ZipFile(APK)
    dex = Dex(z.read("classes.dex"))
    for name, data_off in dex.classes():
        if name != TARGET:
            continue
        print("class:", name)
        if data_off == 0:
            print("  (no class data)")
            return
        for method_idx, code_off, is_virtual in dex.methods_of(data_off):
            _, mname = dex.method(method_idx)
            if code_off == 0:
                print("  %s (abstract/native)" % mname)
                continue
            targets = dex.invoke_targets(code_off)
            interesting = [
                t for t in targets
                if any(k in t for k in ("setContent", "startActivity", "finish", "Toast",
                                        "Gms", "gms", "GoogleApi", "isAvailable", "bindService"))
            ]
            print("  %s -> %s" % (mname, ", ".join(interesting) if interesting else "(none of interest)"))
        return
    print("class not found:", TARGET)


if __name__ == "__main__":
    main()
