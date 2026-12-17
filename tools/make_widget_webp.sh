#!/usr/bin/env bash
# 把视频转换成 Android widget 用的动画 WebP，并自动算对帧时长。
#
# 用法:
#   ./tools/make_widget_webp.sh input.mp4 [名字] [宽] [高] [目标帧率] [时长秒] [质量] [屏幕刷新率]
#   ./tools/make_widget_webp.sh video.mp4 anim_mine 800 400 30 3 90 120
#
# ── 为什么帧时长要反算 ────────────────────────────────────────────
# 桌面 widget 里的 AnimatedImageDrawable 每帧都会固定多等一个屏幕刷新周期才显示，
# 所以实际周期永远比你写的时长长这么多：
#
#     实际周期 = 编码时长 + 一个刷新周期
#
# 经验校准（重要）：
#   在本机上实测，30fps 内容编码 14ms 时，无论系统显示 120Hz 还是 60Hz，
#   播放速度都正确。对应的等效开销约 19.33ms（33.33 - 14）。
#   所以默认按 60Hz 基准计算，得到 30fps -> 14ms。
#   其他刷新率会按 1.16 倍系数换算开销。
#
# 如果不补偿，播放会偏快：
#     目标60fps 编码5ms  -> 实际13.45ms -> 偏快 1.24 倍
#     目标30fps 编码20ms -> 实际28.45ms -> 偏快 1.17 倍
#
# 正确做法是减掉这个开销：
#     目标60fps -> 编码  8ms -> 实际 16.45ms
#     目标30fps -> 编码 25ms -> 实际 33.45ms
#
# 注意：编码值太小或为负说明目标帧率超过屏幕能力，
# 最高帧率约等于 刷新率 / 2（120Hz 屏上限 60fps）。
#
# ── 另外两个坑 ───────────────────────────────────────────────────
# 1. 不要走「先压 mp4 再转 webp」，两次有损串联会产生色块。
#    这里先用 PNG 无损中转，再交给 img2webp。
# 2. img2webp 默认是 -lossless，-q 必须配 -lossy 才生效，否则被静默忽略。
set -euo pipefail

IN="${1:?用法: $0 <input> [name] [width] [height] [fps] [duration] [quality] [refresh_hz]}"
NAME="${2:-anim_custom}"
W="${3:-800}"
H="${4:-400}"
FPS="${5:-30}"
DUR="${6:-3}"
QUALITY="${7:-90}"
HZ="${8:-60}"

RES_DIR="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/res/drawable-nodpi"
OUT="$RES_DIR/$NAME.webp"
mkdir -p "$RES_DIR"

command -v ffmpeg   >/dev/null || { echo "需要 ffmpeg";  exit 1; }
command -v img2webp >/dev/null || { echo "需要 img2webp（apt install webp）"; exit 1; }

# 反算帧时长： 编码时长 = 目标周期 - 固定开销
CALC=$(python3 - "$FPS" "$HZ" <<'PYEOF'
import sys
fps = float(sys.argv[1])
hz = float(sys.argv[2])
target = 1000.0 / fps
overhead = 1000.0 / hz * 1.16
d = round(target - overhead)
if d < 1:
    print("WARN: 目标帧率超出能力上限", file=sys.stderr)
    d = 1
eff = d + overhead
print(d, "%.2f" % target, "%.2f" % eff, "%.3f" % (target / eff))
PYEOF
)
read -r DELAY TARGET EFFECTIVE RATIO <<< "$CALC"

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

echo "输入   : $IN"
echo "输出   : $OUT"
echo "画面   : ${W}x${H}, 目标 ${FPS}fps, ${DUR}s 循环"
echo "帧时长 : 编码 ${DELAY}ms -> 实际 ${EFFECTIVE}ms (目标 ${TARGET}ms, 倍速 ${RATIO}x)"

# 第一步：视频 -> PNG 序列（无损中转）
ffmpeg -y -loglevel error -i "$IN" \
  -vf "fps=${FPS},scale=${W}:${H}:flags=lanczos,trim=duration=${DUR}" \
  -pix_fmt rgb24 "$TMP/f_%04d.png"

N=$(ls "$TMP"/f_*.png | wc -l)
[ "$N" -gt 0 ] || { echo "没有解出任何帧"; exit 1; }
echo "帧数   : $N"

# 第二步：PNG -> 动画 WebP（-lossy 必须显式给，否则 -q 被忽略）
if [ "$QUALITY" = "lossless" ]; then
  img2webp -loop 0 -d "$DELAY" -lossless -m 6 -o "$OUT" "$TMP"/f_*.png >/dev/null
  MODE="无损"
else
  img2webp -loop 0 -d "$DELAY" -lossy -q "$QUALITY" -sharp_yuv -m 6 \
    -o "$OUT" "$TMP"/f_*.png >/dev/null
  MODE="有损 q=$QUALITY"
fi

SIZE=$(du -h "$OUT" | cut -f1)
echo
echo "完成: $OUT ($SIZE, $N 帧, $MODE)"

if [ "$(stat -c%s "$OUT")" -gt 8000000 ]; then
  echo "⚠ 体积超过 8MB，建议缩短时长、降分辨率或降到 q85"
fi

echo
echo "接下来在 widget 里引用它："
cat <<EOF
  1. 新建 res/drawable/${NAME}_auto.xml:
     <animated-image xmlns:android="http://schemas.android.com/apk/res/android"
         android:src="@drawable/${NAME}"
         android:autoStart="true"
         android:repeatCount="-1" />

  2. layout 里 ImageView 设 android:src="@drawable/${NAME}_auto"
EOF
