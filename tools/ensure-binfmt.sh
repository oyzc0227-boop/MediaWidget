#!/bin/sh
# 确保 x86-64 二进制能在 arm64 上通过 qemu 运行（Android SDK 工具链依赖）
if [ -f /proc/sys/fs/binfmt_misc/qemu-x86_64 ]; then
    echo "qemu-x86_64 binfmt 已注册"
    exit 0
fi
if [ ! -f /proc/sys/fs/binfmt_misc/register ]; then
    echo "binfmt_misc 未挂载，尝试挂载…"
    mount -t binfmt_misc binfmt_misc /proc/sys/fs/binfmt_misc || exit 1
fi
printf ':qemu-x86_64:M::\x7fELF\x02\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x02\x00\x3e\x00:\xff\xff\xff\xff\xff\xfe\xfe\xff\xff\xff\xff\xff\xff\xff\xff\xff\xfe\xff\xff\xff:/usr/bin/qemu-x86_64-static:F' \
    > /proc/sys/fs/binfmt_misc/register && echo "注册完成"
