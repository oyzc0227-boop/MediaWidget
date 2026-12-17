import math, os, struct, sys, zlib

# 用法: gen_frames.py <输出目录> <帧数> [宽] [高] [fps] [运动方式]
#   运动方式: cruise(匀速往返, 默认) | harmonic(正弦快慢变化, 旧版)
OUT   = sys.argv[1] if len(sys.argv) > 1 else "frames"
N     = int(sys.argv[2]) if len(sys.argv) > 2 else 61
W     = int(sys.argv[3]) if len(sys.argv) > 3 else 1200
H     = int(sys.argv[4]) if len(sys.argv) > 4 else 600
FPS   = float(sys.argv[5]) if len(sys.argv) > 5 else 30.0
MODE  = sys.argv[6] if len(sys.argv) > 6 else "cruise"
os.makedirs(OUT, exist_ok=True)

C0 = (11, 46, 99)
C1 = (0, 194, 255)
C_TICK = (255, 255, 255)
C_YEL = (255, 204, 0)
C_GRN = (0, 229, 160)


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


bg_rows = []
for y in range(H):
    r = y / (H - 1)
    px = bytes((
        int(C0[0] + (C1[0] - C0[0]) * r),
        int(C0[1] + (C1[1] - C0[1]) * r),
        int(C0[2] + (C1[2] - C0[2]) * r),
    )) * W
    bg_rows.append(bytearray(px))


def fill_rect(rows, x, y, w, h, color):
    x0 = max(0, int(round(x)))
    x1 = min(W, x0 + max(1, int(round(w))))
    y0 = max(0, int(round(y)))
    y1 = min(H, y0 + max(1, int(round(h))))
    if x1 <= x0 or y1 <= y0:
        return
    patch = bytes(color) * (x1 - x0)
    for yy in range(y0, y1):
        rows[yy][x0 * 3:x1 * 3] = patch


def pingpong(p):
    """相位 [0,1) -> 0->1->0 的匀速往返；周期连续且导数恒定。"""
    p = p % 1.0
    return 1.0 - abs(2.0 * p - 1.0)


sx = W / 1200.0
sy = H / 600.0

# 两条独立轨道，互不遮挡
BLK_W, BLK_H = int(150 * sx), int(90 * sy)

LANE1_Y = int(120 * sy)          # 黄色轨道
LANE2_Y = int(340 * sy)          # 绿色轨道
TICK_Y1 = int(96 * sy)
TICK_Y2 = int(316 * sy)

X0 = int(25 * sx)
X1 = W - BLK_W - int(25 * sx)


def positions(i):
    t = i / FPS
    p = (t / 2.0) % 1.0          # 严格 2 秒周期
    if MODE == "harmonic":
        a = 0.5 - 0.5 * math.cos(2 * math.pi * p)
        b = 0.5 - 0.5 * math.cos(2 * math.pi * p + math.pi)
    else:
        a = pingpong(p)
        b = pingpong(p + 0.5)    # 反相，视觉上交替
    return X0 + a * (X1 - X0), X0 + b * (X1 - X0)


for i in range(N):
    xa, xb = positions(i)
    rows = [bytearray(r) for r in bg_rows]

    # 每轨 10 等分刻度：方块匀速时，每跨一格用时相同，肉眼可直接校验
    for k in range(11):
        tx = X0 + (X1 - X0) * k / 10.0
        fill_rect(rows, tx, TICK_Y1, max(2, int(3 * sx)), int(13 * sy), C_TICK)
        fill_rect(rows, tx, TICK_Y2, max(2, int(3 * sx)), int(13 * sy), C_TICK)

    fill_rect(rows, xa, LANE1_Y, BLK_W, BLK_H, C_YEL)
    fill_rect(rows, xb, LANE2_Y, BLK_W, BLK_H, C_GRN)

    write_png(os.path.join(OUT, "f_%04d.png" % (i + 1)), rows)

print("生成 %d 帧 %dx%d @%.0ffps [%s] -> %s" % (N, W, H, FPS, MODE, OUT))
