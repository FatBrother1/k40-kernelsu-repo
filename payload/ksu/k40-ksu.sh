#!/system/bin/sh
# Redmi K40 (alioth) KernelSU LKM 控制脚本 —— 需要先有 root (k40-stage.sh / credpunch)
# 用法: k40-ksu.sh pstore|load|status
#   pstore  读取上次内核崩溃留下的 console-ramoops（重启后仍在，直到下一次崩溃）
#   load    把 kernelsu.ko 用 absloader 加载（自动先把 kptr_restrict 设 0）
#   status  查看模块状态与内核日志
D=/data/local/tmp
K=$D/kernelsu.ko
L=$D/absloader

case "$1" in
pstore)
    mkdir -p "$D/pstore-prev" 2>/dev/null
    cp /sys/fs/pstore/* "$D/pstore-prev/" 2>/dev/null
    ls -l "$D/pstore-prev" 2>/dev/null
    for f in "$D"/pstore-prev/*; do
        [ -f "$f" ] || continue
        echo "===== $f (tail) ====="
        tail -n 120 "$f"
    done
    ;;
load)
    [ -f "$K" ] || { echo "no $K"; exit 1; }
    [ -x "$L" ] || { echo "no $L"; exit 1; }
    OLD=$(cat /proc/sys/kernel/kptr_restrict 2>/dev/null)
    echo 0 > /proc/sys/kernel/kptr_restrict 2>/dev/null
    echo "[ksu] kptr_restrict: $OLD -> $(cat /proc/sys/kernel/kptr_restrict)"
    "$L" "$K"
    RC=$?
    echo "[ksu] loader rc=$RC"
    sleep 2
    echo "[ksu] modules: $(grep -c '^kernelsu ' /proc/modules 2>/dev/null)"
    dmesg | grep -iE "KernelSU|KSU-INIT|KSU-LKM|kernelsu" | tail -30
    exit $RC
    ;;
status)
    echo "[ksu] kptr=$(cat /proc/sys/kernel/kptr_restrict) enfor=$(cat /sys/fs/selinux/enforce) uptime=$(cut -d' ' -f1 /proc/uptime)"
    grep -E "^kernelsu " /proc/modules || echo "[ksu] module not loaded"
    ls -l /data/adb/ksu/bin 2>/dev/null
    dmesg | grep -iE "KernelSU|KSU-INIT|KSU-LKM|kernelsu" | tail -30
    ;;
*)
    echo "usage: $0 pstore|load|status"
    exit 2
    ;;
esac
