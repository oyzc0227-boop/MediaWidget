#!/usr/bin/env python3
"""
生成带 7 段数码管计时器的诊断动画。

画面中央显示这段动画"自认为"过去了多少秒，底部有进度条。
自报时间由「内容帧率」决定，与写进文件的编码时长无关——
这样才能真正测出系统的播放倍速。

用法:
    python3 gen_clock.py <输出目录> [内容帧率] [编码时长ms] [总时长秒]
    python3 gen_clock.py clock 30 25 5

例：内容帧率 30、编码 25ms、时长 5 秒 -> 生成 150 帧，
每帧自报时间间隔为 1/30 秒。若系统播放正常，数到 5.0 应耗时 5 秒。
"""
import os
import struct
import sys
import zlib

OUT      = sys.argv[1] if len(sys.argv) > 1 else "clock"
FPS      = float(sys.argv[2]) if len(sys.argv) > 2 else 30.0
ENCODE_MS = int(sys.argv[3]) if len(sys.argv) > 3 else 33
SECONDS  = float(sys.argv[4]) if len(sys.argv) > 4 else 5.0

W, H = 800, 400

C_BG      = (12, 20, 38)
C_PANEL   = (18, 30, 54)
C_SEG_ON  = (255, 214, 0)
C_SEG_OFF = (38, 52, 80)

SEGMENTS = {
    '0': 'abcdef', '1': 'bc', '2': 'abged', '3': 'abgcd', '4': 'fgbc',
    '5': 'afgcd', '6': 'afgecd', '7': 'abc', '8': 'abcdefg', '9': 'abcdfg',
}


def crc(t, d):
    return struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)


def write_png(path, rows):
    raw = b"".join(b"\x00" + bytes(r) for r in rows)
    ihdr = struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0)
    out = b"\x89PNG\r\n\x1a\n"
    out += struct.pack(">I", 13) + b"IHDR" + ihdr + crc(b"IHDR", ihdr)
    comp = zlib.compress(raw, 6)
    out += struct.pack(">I", len(comp)) + b"IDAT" + comp + crc(b"IDAT", comp)
    out += struct.pack(">I", 0) + b"IEND" + crc(b"IEND", b"")
    with open(path, "wb") as f:
        f.write(out)


def fill(rows, x, y, w, h, color):
    x0 = max(0, int(round(x)))
    x1 = min(W, x0 + int(round(w)))
    y0 = max(0, int(round(y)))
    y1 = min(H, y0 + int(round(h)))
    if x1 <= x0 or y1 <= y0:
        return
    patch = bytes(color) * (x1 - x0)
    for yy in range(y0, y1):
        rows[yy][x0 * 3:x1 * 3] = patch


def draw_digit(rows, x0, y0, dw, dh, ch, t):
    on = SEGMENTS.get(ch, '')
    a = (x0 + t,      y0,           dw - 2 * t, t)
    f = (x0,          y0 + t,       t,          dh // 2 - t)
    b = (x0 + dw - t, y0 + t,       t,          dh // 2 - t)
    g = (x0 + t,      y0 + dh // 2, dw - 2 * t, t)
    e = (x0,          y0 + dh // 2, t,          dh // 2 - t)
    c = (x0 + dw - t, y0 + dh // 2, t,          dh // 2 - t)
    d = (x0 + t,      y0 + dh - t,  dw - 2 * t, t)
    for name, rect in (('a', a), ('b', b), ('c', c), ('d', d),
                       ('e', e), ('f', f), ('g', g)):
        fill(rows, rect[0], rect[1], rect[2], rect[3],
             C_SEG_ON if name in on else C_SEG_OFF)


def draw_text(rows, text, cx, y0, dh=170):
    dw = int(dh * 0.58)
    t = max(6, dh // 12)
    gap = int(dw * 0.35)
    dot_w = t + 4
    widths = [dot_w if ch == '.' else dw for ch in text]
    total = sum(widths) + gap * (len(text) - 1)
    x = cx - total // 2
    for ch, w in zip(text, widths):
        if ch == '.':
            fill(rows, x, y0 + dh - t * 2, dot_w, dot_w, C_SEG_ON)
        else:
            draw_digit(rows, x, y0, dw, dh, ch, t)
        x += w + gap


def main():
    os.makedirs(OUT, exist_ok=True)
    n = int(round(SECONDS * FPS))

    base = []
    for y in range(H):
        r = y / (H - 1)
        px = bytes((int(C_BG[0] + (C_PANEL[0] - C_BG[0]) * r),
                    int(C_BG[1] + (C_PANEL[1] - C_BG[1]) * r),
                    int(C_BG[2] + (C_PANEL[2] - C_BG[2]) * r))) * W
        base.append(bytearray(px))

    for i in range(n):
        t_self = i / FPS           # 自报时间只由内容帧率决定
        rows = [bytearray(r) for r in base]
        draw_text(rows, "%.1f" % t_self, W // 2, 80, dh=170)
        prog = int((W - 120) * (i / max(1, n - 1)))
        fill(rows, 60, H - 70, W - 120, 16, (34, 48, 74))
        fill(rows, 60, H - 70, prog, 16, (0, 194, 255))
        write_png(os.path.join(OUT, "f_%04d.png" % (i + 1)), rows)

    print("生成 %d 帧  内容 %.0ffps  编码 %dms  自报时长 %.1fs  -> %s"
          % (n, FPS, ENCODE_MS, SECONDS, OUT))


main()
