#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""纯 stdlib PNG 解码/裁剪/放大（无需 Pillow）"""
import sys, zlib, struct


def read_png(path):
    data = open(path, 'rb').read()
    assert data[:8] == b'\x89PNG\r\n\x1a\n'
    pos, idat, w = 8, b'', 0
    while pos < len(data):
        ln, typ = struct.unpack('>I4s', data[pos:pos + 8])
        chunk = data[pos + 8:pos + 8 + ln]
        if typ == b'IHDR':
            w, h, depth, ctype, comp, filt, inter = struct.unpack('>IIBBBBB', chunk)
            assert depth == 8 and inter == 0, f'unsupported depth={depth} interlace={inter}'
            nch = {0: 1, 2: 3, 4: 2, 6: 4}[ctype]
        elif typ == b'IDAT':
            idat += chunk
        pos += 12 + ln
    raw = zlib.decompress(idat)
    stride = w * nch
    out = bytearray(h * stride)
    prev = bytearray(stride)
    p = 0
    for y in range(h):
        f = raw[p]; p += 1
        line = bytearray(raw[p:p + stride]); p += stride
        if f == 1:
            for i in range(nch, stride):
                line[i] = (line[i] + line[i - nch]) & 0xFF
        elif f == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 0xFF
        elif f == 3:
            for i in range(stride):
                a = line[i - nch] if i >= nch else 0
                line[i] = (line[i] + ((a + prev[i]) >> 1)) & 0xFF
        elif f == 4:
            for i in range(stride):
                a = line[i - nch] if i >= nch else 0
                c = prev[i - nch] if i >= nch else 0
                b = prev[i]
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 0xFF
        out[y * stride:(y + 1) * stride] = line
        prev = line
    return w, h, nch, out


def write_png(path, w, h, nch, buf):
    ctype = {1: 0, 3: 2, 4: 6}[nch]
    raw = b''.join(b'\x00' + bytes(buf[y * w * nch:(y + 1) * w * nch]) for y in range(h))

    def chunk(t, d):
        c = struct.pack('>I', len(d)) + t + d
        return c + struct.pack('>I', zlib.crc32(t + d) & 0xFFFFFFFF)

    png = b'\x89PNG\r\n\x1a\n'
    png += chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, ctype, 0, 0, 0))
    png += chunk(b'IDAT', zlib.compress(raw, 6))
    png += chunk(b'IEND', b'')
    open(path, 'wb').write(png)


def crop(w, h, nch, buf, x0, y0, x1, y1):
    x0, y0 = max(0, x0), max(0, y0)
    x1, y1 = min(w, x1), min(h, y1)
    nw, nh = x1 - x0, y1 - y0
    out = bytearray(nw * nh * nch)
    for y in range(nh):
        src = ((y + y0) * w + x0) * nch
        out[y * nw * nch:(y + 1) * nw * nch] = buf[src:src + nw * nch]
    return nw, nh, out


def scale(w, h, nch, buf, k):
    nw, nh = w * k, h * k
    out = bytearray(nw * nh * nch)
    for y in range(nh):
        sy = y // k
        for x in range(nw):
            sx = x // k
            s = (sy * w + sx) * nch
            d = (y * nw + x) * nch
            out[d:d + nch] = buf[s:s + nch]
    return nw, nh, out


if __name__ == '__main__':
    src, dst = sys.argv[1], sys.argv[2]
    w, h, nch, buf = read_png(src)
    if len(sys.argv) > 6:
        x0, y0, x1, y1 = map(int, sys.argv[3:7])
        w, h, buf = crop(w, h, nch, buf, x0, y0, x1, y1)
        if len(sys.argv) > 7:
            k = int(sys.argv[7])
            w, h, buf = scale(w, h, nch, buf, k)
    print(f'{dst}: {w}x{h} ch={nch}')
    write_png(dst, w, h, nch, buf)
