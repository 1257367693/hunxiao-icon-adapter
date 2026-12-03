#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成测试用 PNG（无第三方依赖）"""
import sys, zlib, struct


def write_png(path, w, h, rgba):
    raw = b''.join(b'\x00' + bytes(rgba[y * w * 4:(y + 1) * w * 4]) for y in range(h))

    def chunk(t, d):
        return struct.pack('>I', len(d)) + t + d + struct.pack('>I', zlib.crc32(t + d) & 0xFFFFFFFF)

    png = b'\x89PNG\r\n\x1a\n'
    png += chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 6, 0, 0, 0))
    png += chunk(b'IDAT', zlib.compress(raw, 9))
    png += chunk(b'IEND', b'')
    open(path, 'wb').write(png)


def rounded_icon(size, bg, fg):
    """蓝色圆角方块 + 白色圆点，做成一个"类桌面图标"的启动器图标"""
    w = h = size
    px = bytearray(w * h * 4)
    r = size * 0.22
    for y in range(h):
        for x in range(w):
            # 圆角矩形判断
            cx = min(max(x, r), w - r)
            cy = min(max(y, r), h - r)
            dx, dy = x - cx, y - cy
            inside = (dx * dx + dy * dy) <= r * r
            i = (y * w + x) * 4
            if inside:
                px[i:i + 4] = bytes(bg)
    # 中间白点
    c = size / 2.0
    rad = size * 0.26
    for y in range(h):
        for x in range(w):
            if (x - c) ** 2 + (y - c) ** 2 <= rad * rad:
                i = (y * w + x) * 4
                if px[i + 3] > 0:
                    px[i:i + 4] = bytes(fg)
    return w, h, px


if __name__ == '__main__':
    out = sys.argv[1]
    size = int(sys.argv[2]) if len(sys.argv) > 2 else 144
    w, h, px = rounded_icon(size, (32, 96, 220, 255), (255, 255, 255, 255))
    write_png(out, w, h, px)
    print('written', out)
