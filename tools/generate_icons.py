#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
纯 Python 生成全分辨率标准 PNG 应用图标（mipmap-mdpi/hdpi/xhdpi/xxhdpi/xxxhdpi），
避免华为鸿蒙 EMUI/HarmonyOS 桌面与输入法设置列表不兼容裸 <vector> 图标的问题。
"""
import os
import struct
import zlib

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES_DIR = os.path.join(ROOT_DIR, "app", "src", "main", "res")


def encode_png_rgba(w: int, h: int, rgba_rows: list) -> bytes:
    def chunk(tag: bytes, data: bytes) -> bytes:
        crc = zlib.crc32(tag + data) & 0xFFFFFFFF
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", crc)

    raw = bytearray()
    for row in rgba_rows:
        raw.append(0)  # Filter type None
        raw.extend(row)

    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", ihdr)
        + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
        + chunk(b"IEND", b"")
    )


def in_round_rect(x: float, y: float, l: float, t: float, r: float, b: float, rad: float) -> bool:
    if x < l or x > r or y < t or y > b:
        return False
    cx = min(max(x, l + rad), r - rad)
    cy = min(max(y, t + rad), b - rad)
    dx = x - cx
    dy = y - cy
    return dx * dx + dy * dy <= rad * rad


def render_ime_icon(size: int) -> bytes:
    rows = []
    s = float(size)
    for py in range(size):
        row = bytearray(size * 4)
        ny = (py + 0.5) / s
        for px in range(size):
            nx = (px + 0.5) / s
            r, g, b, a = 0, 0, 0, 0
            # 外圆角蓝底
            if in_round_rect(nx, ny, 0.06, 0.06, 0.94, 0.94, 0.20):
                # 顶部到深蓝渐变
                t = (ny - 0.06) / 0.88
                r = int(37 * (1 - t) + 29 * t)
                g = int(99 * (1 - t) + 78 * t)
                b = int(235 * (1 - t) + 216 * t)
                a = 255
                # 左侧小键
                if in_round_rect(nx, ny, 0.14, 0.30, 0.34, 0.54, 0.04):
                    r, g, b = 147, 197, 253
                # 中间智能放大主键（白色高亮）
                elif in_round_rect(nx, ny, 0.38, 0.21, 0.68, 0.59, 0.06):
                    r, g, b = 255, 255, 255
                # 右侧小键
                elif in_round_rect(nx, ny, 0.72, 0.32, 0.86, 0.52, 0.04):
                    r, g, b = 147, 197, 253
                # 底部空格条
                elif in_round_rect(nx, ny, 0.22, 0.68, 0.78, 0.82, 0.06):
                    r, g, b = 219, 234, 254
            off = px * 4
            row[off] = r
            row[off + 1] = g
            row[off + 2] = b
            row[off + 3] = a
        rows.append(row)
    return encode_png_rgba(size, size, rows)


def main():
    densities = [
        ("mipmap-mdpi", 48),
        ("mipmap-hdpi", 72),
        ("mipmap-xhdpi", 96),
        ("mipmap-xxhdpi", 144),
        ("mipmap-xxxhdpi", 192),
    ]
    for folder, sz in densities:
        out_dir = os.path.join(RES_DIR, folder)
        os.makedirs(out_dir, exist_ok=True)
        png = render_ime_icon(sz)
        for name in ("ic_launcher.png", "ic_launcher_round.png"):
            with open(os.path.join(out_dir, name), "wb") as f:
                f.write(png)
    print("[Icons] Generated standard PNG mipmap launcher icons for all densities.")


if __name__ == "__main__":
    main()
