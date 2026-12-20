#!/usr/bin/env bash
# build-k40-module.sh — 从 MiCode/Xiaomi_Kernel_OpenSource munch-s-oss (4.19.157) 源码树
# 构建设备可加载的 KernelSU LKM（kernelsu-k40-munch.ko）与心跳见证模块 k40beat.ko。
#
# 目标设备：Redmi K40 / POCO F3 / Mi 11X (alioth)，HyperOS OS1.0.10.0.TKHCNXM，
#           内核 4.19.157-perf-g92c089fc2d37 (vermagic:
#           4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64)
#
# 用法:
#   build-k40-module.sh [选项]
#
# 环境变量（也可在命令行用同名 --key=value 形式覆盖）:
#   SRC        munch-s-oss 内核源码树目录（4.19.157）
#              获取: git clone --depth 1 --branch munch-s-oss \
#                    https://github.com/MiCode/Xiaomi_Kernel_OpenSource.git
#   OUT        构建输出目录（O=），默认 ./out-munch
#   CONFIG     设备内核配置文件（明文，非 gzip）。默认依次查找:
#                <repo>/configs/k40/device.config
#                <repo>/configs/k40/config.gz (自动 gzip -dc)
#              否则必须显式指定；可用 `adb shell 'cat /proc/config.gz' > config.gz` 获取。
#   MODSRC     KernelSU 模块源码目录，默认 <repo>/ksu/ksu_k40_safe
#   TOOLCHAIN  含 clang-10（或 clang）与 aarch64-linux-gnu-* 交叉工具的 bin 目录，
#              默认取 PATH 中的 clang-10。也可设 CC/CROSS_COMPILE/LD。
#   CC         交叉编译器，默认 clang-10
#   CROSS_COMPILE  交叉 binutils 前缀，默认 aarch64-linux-gnu-
#   LD         链接器，默认 ${CROSS_COMPILE}ld
#   JOBS       make -j 并行数，默认 nproc
#
# 依赖: bash, make, gcc (host, 用于编译 genheaders), python3, gzip, strings, md5sum,
#       aarch64-linux-gnu binutils（ld），clang-10。
#
# 产物（$OUT 下）:
#   kernelsu.ko / kernelsu-k40-munch.ko   最终 KernelSU LKM
#   k40beat.ko                            心跳见证模块（每 2 秒写 /data/local/tmp/k40beat.log）
#   absloader                             freestanding aarch64 加载器（改写未定义符号后 init_module）
#
set -euo pipefail

REPO="$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd)"

usage() {
    sed -n '2,40p' "$0" | sed 's/^# \{0,1\}//'
    exit "${1:-0}"
}

SRC=""
OUT="$REPO/out-munch"
CONFIG=""
MODSRC="$REPO/ksu/ksu_k40_safe"
TOOLCHAIN=""
CC="clang-10"
CROSS_COMPILE="aarch64-linux-gnu-"
LD=""
JOBS="$(nproc 2>/dev/null || echo 4)"
PATCH="$REPO/build/munch-selinux-getneigh.patch"
LOADER_SRC="$REPO/loader/loader.c"
BEAT_SRC="$REPO/ksu/k40beat"

for arg in "$@"; do
    case "$arg" in
        -h|--help) usage 0 ;;
        --src=*) SRC="${arg#*=}" ;;
        --out=*) OUT="${arg#*=}" ;;
        --config=*) CONFIG="${arg#*=}" ;;
        --modsrc=*) MODSRC="${arg#*=}" ;;
        --toolchain=*) TOOLCHAIN="${arg#*=}" ;;
        --jobs=*) JOBS="${arg#*=}" ;;
        --cc=*) CC="${arg#*=}" ;;
        *) echo "unknown option: $arg" >&2; usage 2 ;;
    esac
done

die() { echo "[build] ERROR: $*" >&2; exit 1; }
log() { echo "[build] $*"; }

[ -n "$SRC" ] || die "SRC 未设置（munch-s-oss 源码树路径）；--src=<dir> 或环境变量 SRC"
[ -d "$SRC" ] || die "SRC 目录不存在: $SRC"
[ -f "$SRC/Makefile" ] || die "SRC 不像内核源码树（缺 Makefile）: $SRC"
[ -d "$MODSRC" ] || die "MODSRC 不存在: $MODSRC"
[ -f "$MODSRC/Makefile" ] || die "MODSRC 缺 Makefile: $MODSRC"
[ -f "$PATCH" ] || die "补丁不存在: $PATCH"
[ -f "$LOADER_SRC" ] || die "loader.c 不存在: $LOADER_SRC"

# 工具链
if [ -n "$TOOLCHAIN" ]; then
    export PATH="$TOOLCHAIN:$PATH"
fi
command -v "$CC" >/dev/null 2>&1 || die "找不到编译器 $CC（可设 TOOLCHAIN 或 --cc=）"
command -v "${CROSS_COMPILE}ld" >/dev/null 2>&1 || die "找不到 ${CROSS_COMPILE}ld（aarch64-linux-gnu binutils）"
[ -z "$LD" ] && LD="${CROSS_COMPILE}ld"
command -v gcc >/dev/null 2>&1 || die "找不到主机 gcc（编译 genheaders 用）"
command -v python3 >/dev/null 2>&1 || die "找不到 python3"

# 1) 设备 config
if [ -z "$CONFIG" ]; then
    if [ -f "$REPO/configs/k40/device.config" ]; then
        CONFIG="$REPO/configs/k40/device.config"
    elif [ -f "$REPO/configs/k40/config.gz" ]; then
        CONFIG="$REPO/configs/k40/config.gz"
    else
        die "未找到设备 config（configs/k40/device.config 或 config.gz），请用 --config= 指定"
    fi
fi
[ -f "$CONFIG" ] || die "CONFIG 不存在: $CONFIG"
mkdir -p "$OUT"
if gzip -t "$CONFIG" >/dev/null 2>&1; then
    log "解压 gzip config: $CONFIG"
    gzip -dc "$CONFIG" > "$OUT/.config"
else
    cp "$CONFIG" "$OUT/.config"
fi

# 2) 固定 LOCALVERSION，保证 vermagic 与设备内核逐字一致
sed -i 's/^CONFIG_LOCALVERSION=.*/CONFIG_LOCALVERSION="-perf-g92c089fc2d37"/' "$OUT/.config"
sed -i 's/^CONFIG_LOCALVERSION_AUTO=.*/# CONFIG_LOCALVERSION_AUTO is not set/' "$OUT/.config"
grep -q '^CONFIG_LOCALVERSION="-perf-g92c089fc2d37"' "$OUT/.config" \
    || echo 'CONFIG_LOCALVERSION="-perf-g92c089fc2d37"' >> "$OUT/.config"
grep -q '^# CONFIG_LOCALVERSION_AUTO is not set' "$OUT/.config" \
    || echo '# CONFIG_LOCALVERSION_AUTO is not set' >> "$OUT/.config"

# 3) 给 munch-s-oss 打 policydb.android_netlink_getneigh 补丁（幂等）
#    设备 HyperOS 4.19.157 内核的 struct policydb 带该字段；munch-s-oss 缺少它会让
#    selinux_ss.policy_rwlock 偏移算成 0x1f0（设备实际 0x1f8），模块 init 时
#    apply_kernelsu_rules 在错误地址自旋卡死（kernelsu 停在 Loading）。
if grep -q 'android_netlink_getneigh' "$SRC/security/selinux/ss/policydb.h"; then
    log "munch 树已包含 android_netlink_getneigh 补丁，跳过 patch"
else
    log "应用补丁: $PATCH"
    patch -d "$SRC" -p1 < "$PATCH"
fi

MAKE_COMMON=(ARCH=arm64 CC="$CC" CLANG_TRIPLE="${CROSS_COMPILE}" CROSS_COMPILE="$CROSS_COMPILE" LD="$LD")

# 4) olddefconfig + modules_prepare
log "olddefconfig（O=$OUT）"
# 部分老脚本调用 `python`，若系统只有 python3，olddefconfig 会报 "python: not found"。
if ! command -v python >/dev/null 2>&1; then
    mkdir -p "$OUT/.bin"
    ln -sf "$(command -v python3)" "$OUT/.bin/python"
    export PATH="$OUT/.bin:$PATH"
fi
make -C "$SRC" O="$OUT" "${MAKE_COMMON[@]}" olddefconfig
log "modules_prepare"
make -C "$SRC" O="$OUT" "${MAKE_COMMON[@]}" -j"$JOBS" modules_prepare

# 5) include/generated/compile.h（modules_prepare 不生成，KSU 源码 include 了它）
if [ ! -f "$OUT/include/generated/compile.h" ]; then
    log "生成 include/generated/compile.h"
    cat > "$OUT/include/generated/compile.h" <<'EOF'
/* This file is auto generated, version 1 */
/* SMP PREEMPT */
#define UTS_MACHINE "aarch64"
#define UTS_VERSION "#1 SMP PREEMPT Wed Oct 29 11:41:46 UTC 2025"
#define LINUX_COMPILE_BY "builder"
#define LINUX_COMPILE_HOST "pangu-build-component-vendor-727090-8pdx4-w2b4x-lb74b"
#define LINUX_COMPILER "Android (6364210 based on r377782d) clang version 10.0.6 (https://android.googlesource.com/toolchain/llvm-project 0cb1afdb060d6619a9837ab6866cf4adf2336416), GNU ld (GNU Binutils with Gold) 2.27.0.20170315"
EOF
fi

# 6) security/selinux/{flask.h,av_permissions.h}（modules_prepare 不生成，缺了会报 flask.h not found）
mkdir -p "$OUT/security/selinux"
if [ ! -f "$OUT/security/selinux/flask.h" ] || [ ! -f "$OUT/security/selinux/av_permissions.h" ]; then
    log "生成 security/selinux/{flask.h,av_permissions.h}（genheaders）"
    GH_DIR="$OUT/scripts/selinux/genheaders"
    mkdir -p "$GH_DIR"
    # 关键：内核 uapi/include 必须排在系统头之前，否则 classmap.h 会碰到宿主
    # 较新的 linux/capability.h 并触发 "#error New capability defined"。
    gcc -O2 -std=gnu89 \
        -I"$SRC/scripts/selinux/genheaders" \
        -I"$SRC/include/uapi" \
        -I"$SRC/include" \
        -I"$SRC/security/selinux/include" \
        -o "$GH_DIR/genheaders" "$SRC/scripts/selinux/genheaders/genheaders.c"
    "$GH_DIR/genheaders" "$OUT/security/selinux/flask.h" "$OUT/security/selinux/av_permissions.h"
fi

# 7) 构建 KernelSU 模块
log "构建 KernelSU 模块（MODSRC=$MODSRC）"
make -C "$SRC" O="$OUT" M="$MODSRC" "${MAKE_COMMON[@]}" CONFIG_KSU=m -j"$JOBS" modules
[ -f "$MODSRC/kernelsu.ko" ] || die "未生成 $MODSRC/kernelsu.ko"
cp "$MODSRC/kernelsu.ko" "$OUT/kernelsu.ko"
cp "$MODSRC/kernelsu.ko" "$OUT/kernelsu-k40-munch.ko"

WANT_VERMAGIC="4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64"
GOT_VERMAGIC="$(strings "$OUT/kernelsu.ko" | grep -m1 '^vermagic=' | sed 's/^vermagic=//')"
log "vermagic: $GOT_VERMAGIC"
[ "$GOT_VERMAGIC" = "$WANT_VERMAGIC" ] || die "vermagic 不匹配（需要: $WANT_VERMAGIC）"

# 8) 构建心跳见证模块 k40beat.ko
if [ -d "$BEAT_SRC" ]; then
    log "构建 k40beat 模块（$BEAT_SRC）"
    make -C "$SRC" O="$OUT" M="$BEAT_SRC" "${MAKE_COMMON[@]}" -j"$JOBS" modules
    [ -f "$BEAT_SRC/k40beat.ko" ] || die "未生成 $BEAT_SRC/k40beat.ko"
    cp "$BEAT_SRC/k40beat.ko" "$OUT/k40beat.ko"
fi

# 9) 构建 absloader（freestanding aarch64，无 libc，静态链接）
log "构建 absloader"
if command -v clang >/dev/null 2>&1; then
    LOADER_CC="clang --target=aarch64-linux-gnu"
elif command -v "${CROSS_COMPILE}clang" >/dev/null 2>&1; then
    LOADER_CC="${CROSS_COMPILE}clang"
else
    LOADER_CC="$CC --target=aarch64-linux-gnu"
fi
# 注意 -fno-builtin：否则 -O2 会把 slen() 循环优化成对 strlen 的调用，静态无 libc 链接失败。
$LOADER_CC -O2 -fno-builtin -nostdlib -static -Wl,-e,_start \
    -o "$OUT/absloader" "$LOADER_SRC"
command -v file >/dev/null 2>&1 && file "$OUT/absloader" || true

log "完成。产物:"
ls -l "$OUT/kernelsu-k40-munch.ko" "$OUT/k40beat.ko" "$OUT/absloader"
md5sum "$OUT/kernelsu-k40-munch.ko" "$OUT/k40beat.ko" "$OUT/absloader"
log "加载前请先在设备上: echo 0 > /proc/sys/kernel/kptr_restrict"
log "  例: absloader kernelsu.ko k40_skip=2"
