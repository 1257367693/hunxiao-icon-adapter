#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""极简 DEX 解析器：列出类的方法/字段签名（用于定位 hook 点）"""
import struct, sys, io

ACC = [(0x1, 'public'), (0x2, 'private'), (0x4, 'protected'), (0x8, 'static'),
       (0x10, 'final'), (0x20, 'synchronized'), (0x40, 'volatile/bridge'),
       (0x80, 'transient/varargs'), (0x100, 'native'), (0x200, 'interface'),
       (0x400, 'abstract'), (0x1000, 'constructor'), (0x2000, 'declared_sync')]


def acc_str(a):
    return ' '.join(n for b, n in ACC if a & b)


def read_uleb(b, off):
    r = 0
    n = 0
    while True:
        x = b[off]
        off += 1
        r |= (x & 0x7f) << n
        n += 7
        if not (x & 0x80):
            return r, off


def mutf8(b, off):
    # uleb128 length then bytes
    _, off = read_uleb(b, off)
    out = bytearray()
    while True:
        x = b[off]
        if x == 0:
            break
        if x < 0x80:
            out.append(x); off += 1
        elif (x & 0xe0) == 0xc0:
            out.append(((x & 0x1f) << 6) | (b[off + 1] & 0x3f)); off += 2
        else:
            out.append(((x & 0x0f) << 12) | ((b[off + 1] & 0x3f) << 6) | (b[off + 2] & 0x3f)); off += 3
    return out.decode('utf-8', 'replace'), off


class Dex:
    def __init__(self, path):
        self.b = open(path, 'rb').read()
        h = struct.unpack_from('<8sI20sIIIIIIIIIIIIIIIIIIII', self.b, 0)
        (self.string_ids_size, self.string_ids_off,
         self.type_ids_size, self.type_ids_off,
         self.proto_ids_size, self.proto_ids_off,
         self.field_ids_size, self.field_ids_off,
         self.method_ids_size, self.method_ids_off,
         self.class_defs_size, self.class_defs_off) = h[9:21]
        self._strs = {}
        self._types = {}

    def s(self, idx):
        v = self._strs.get(idx)
        if v is None:
            off = struct.unpack_from('<I', self.b, self.string_ids_off + idx * 4)[0]
            v, _ = mutf8(self.b, off)
            self._strs[idx] = v
        return v

    def t(self, idx):
        v = self._types.get(idx)
        if v is None:
            v = self.s(struct.unpack_from('<I', self.b, self.type_ids_off + idx * 4)[0])
            self._types[idx] = v
        return v

    def type_list(self, off):
        if not off:
            return []
        n = struct.unpack_from('<I', self.b, off)[0]
        return [self.t(struct.unpack_from('<H', self.b, off + 4 + i * 2)[0]) for i in range(n)]

    def proto(self, idx):
        shorty_i, ret_i, params_off = struct.unpack_from('<III', self.b, self.proto_ids_off + idx * 12)
        return self.t(ret_i), self.type_list(params_off)

    def method(self, idx):
        cls_i, proto_i, name_i = struct.unpack_from('<HHI', self.b, self.method_ids_off + idx * 8)
        ret, params = self.proto(proto_i)
        return self.t(cls_i), self.s(name_i), ret, params

    def field(self, idx):
        cls_i, type_i, name_i = struct.unpack_from('<HHI', self.b, self.field_ids_off + idx * 8)
        return self.t(cls_i), self.s(name_i), self.t(type_i)

    def classes(self):
        for i in range(self.class_defs_size):
            base = self.class_defs_off + i * 32
            class_i, access, super_i, _, _, _, data_off, _ = struct.unpack_from('<IIIIIIII', self.b, base)
            yield self.t(class_i), access, (self.t(super_i) if super_i != 0xffffffff else None), data_off

    def class_detail(self, name):
        for cname, cacc, supername, data_off in self.classes():
            if cname != name:
                continue
            methods, fields = [], []
            if data_off:
                off = data_off
                sf, off = read_uleb(self.b, off)
                inf, off = read_uleb(self.b, off)
                dm, off = read_uleb(self.b, off)
                vm, off = read_uleb(self.b, off)
                for _ in range(sf):
                    d, off = read_uleb(self.b, off); off, _ = read_uleb(self.b, off); off = off
                for _ in range(inf):
                    d, off = read_uleb(self.b, off); off, _ = read_uleb(self.b, off); off = off
                # re-parse fields properly to get names
                off = data_off
                sf, off = read_uleb(self.b, off); inf, off = read_uleb(self.b, off)
                dm, off = read_uleb(self.b, off); vm, off = read_uleb(self.b, off)
                idx = 0
                for _ in range(sf):
                    d, off = read_uleb(self.b, off); a, off = read_uleb(self.b, off)
                    idx += d
                    c, n, ty = self.field(idx)
                    fields.append((acc_str(a), n, ty))
                idx = 0
                for _ in range(inf):
                    d, off = read_uleb(self.b, off); a, off = read_uleb(self.b, off)
                    idx += d
                    c, n, ty = self.field(idx)
                    fields.append((acc_str(a), n, ty))
                idx = 0
                for _ in range(dm):
                    d, off = read_uleb(self.b, off); a, off = read_uleb(self.b, off); _co, off = read_uleb(self.b, off)
                    idx += d
                    c, n, ret, params = self.method(idx)
                    methods.append((acc_str(a), n, ret, params))
                idx = 0
                for _ in range(vm):
                    d, off = read_uleb(self.b, off); a, off = read_uleb(self.b, off); _co, off = read_uleb(self.b, off)
                    idx += d
                    c, n, ret, params = self.method(idx)
                    methods.append((acc_str(a), n, ret, params))
            return cname, cacc, supername, fields, methods
        return None


def fmt(acc, name, ret, params):
    return f"  {acc:28s} {name}({', '.join(params)}) -> {ret}"


if __name__ == '__main__':
    d = Dex(sys.argv[1])
    for target in sys.argv[2:]:
        r = d.class_detail(target)
        if not r:
            print(f"未找到: {target}")
            continue
        cname, cacc, sup, fields, methods = r
        print(f"\n===== {cname}  extends {sup}  [{acc_str(cacc)}]")
        for f in fields:
            print(f"  [字段] {f[0]:16s} {f[1]}: {f[2]}")
        for m in methods:
            print(fmt(*m))
