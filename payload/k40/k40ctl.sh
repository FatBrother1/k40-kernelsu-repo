#!/system/bin/sh
# k40ctl.sh — Redmi K40 (alioth) full-chain helper, run on the K40 as uid 2000 (adb shell or Shizuku).
# Usage: sh /data/local/tmp/k40ctl.sh <cmd>
#   status         print kernel/SELinux/module/Manager state
#   escalate       run k40-stage.sh (credpunch, CVE-2026-43499); ~7 s -> rootshell -c works
#   heartbeat      absloader k40beat2.ko (via rootshell, or directly when already uid 0)
#   ksu            absloader kernelsu.ko k40_skip=2 (after credpunch)
#   fix            absloader k40fix.ko (repair credpunch-dirtied selinux_state)
#   enforce        echo 1 > /sys/fs/selinux/enforce (needs fix first)
#   manager        am start the KernelSU Manager and print its pid/Seccomp state
#   probe          kallsyms/module presence checks
D=/data/local/tmp
CTL=$D/k40ctl.sh

say() { echo "[ctl] $*"; }

need_file() { [ -f "$D/$1" ] || { say "missing $D/$1"; exit 3; }; }

is_root() { [ "$(id -u)" = "0" ]; }

# Run a command string as root: directly if this shell is already uid 0
# (Shizuku started via root), otherwise via the credpunch rootshell channel.
rsh() {
    if is_root; then
        sh -c "$1"
    else
        "$D/rootshell" -c "$1"
    fi
}

cmd_status() {
    U=$(cut -d' ' -f1 /proc/uptime 2>/dev/null)
    K=$(uname -r 2>/dev/null)
    EN=$(cat /sys/fs/selinux/enforce 2>/dev/null)
    CR=$(cat /sys/fs/selinux/checkreqprot 2>/dev/null)
    echo "uid=$(id -u) kernel=$K uptime=$U enforce=$EN checkreqprot=$CR"
    echo "modules: $(grep -E '^(kernelsu|k40fix|k40beat) ' /proc/modules 2>/dev/null | cut -d' ' -f1-4 | tr '\n' ';')"
    P=$(pidof me.weishu.kernelsu 2>/dev/null)
    if [ -n "$P" ]; then
        echo "manager: pid=$P $(grep -E '^(State|Seccomp):' /proc/$P/status 2>/dev/null | tr '\n' ' ')"
        echo "manager_fd_k su: $(ls -l /proc/$P/fd 2>/dev/null | grep -c ksu_driver)"
    else
        echo "manager: not running"
    fi
    echo "rk_ready=$([ -f $D/root-ready-alioth.txt ] && echo 1 || echo 0) rksh=$([ -S $D/rksh.sock ] && echo sock || echo none) ksu_log=$([ -f $D/ksu-init.log ] && tail -n 1 $D/ksu-init.log || echo none)"
    echo "beat: $(tail -n 1 $D/k40beat.log 2>/dev/null)"
}

# Numeric uid of the rootshell channel. credpunch leaves an invalid gid, so plain
# `id` can fail ("id: gid N: No such file or directory") even though uid is 0;
# use `id -u` and fall back to /proc/self/status.
rootshell_uid() {
    U=$("$D/rootshell" -c 'id -u' 2>/dev/null | head -n 1 | tr -cd '0-9')
    if [ -z "$U" ]; then
        U=$("$D/rootshell" -c 'grep "^Uid:" /proc/self/status' 2>/dev/null | awk '{print $2}' | tr -cd '0-9')
    fi
    echo "$U"
}

cmd_escalate() {
    if is_root; then
        say "already uid=0 (Shizuku started via root); skip credpunch"
        echo 0 > /sys/fs/selinux/enforce 2>/dev/null
        say "rootshell uid=0 OK: uid=0(root) direct"
        say "enforce=$(cat /sys/fs/selinux/enforce 2>/dev/null)"
        return 0
    fi
    if [ -x "$D/rootshell" ] && [ -S "$D/rksh.sock" ] && [ "$(rootshell_uid)" = "0" ]; then
        say "rootshell uid=0 OK: already escalated ($("$D/rootshell" -c 'grep "^Uid:" /proc/self/status' 2>/dev/null | tr '\n' ' '))"
        say "enforce=$(cat /sys/fs/selinux/enforce 2>/dev/null)"
        return 0
    fi
    need_file k40-stage.sh
    chmod 755 "$D/k40-stage.sh" "$D/run-alioth.sh" "$D/credpunch" "$D/rootshell" "$D/rootshelld" 2>/dev/null
    sh "$D/k40-stage.sh"
    RC=$?
    say "k40-stage rc=$RC"
    if [ $RC -ne 0 ]; then
        tail -n 20 "$D/st1.out" 2>/dev/null | sed 's/^/st1: /'
        tail -n 20 "$D/credpunch-log-alioth.txt" 2>/dev/null | sed 's/^/cp: /'
        return 1
    fi
    RO="$(rootshell_uid)"
    if [ "$RO" = "0" ]; then
        say "rootshell uid=0 OK: id -u=0 /proc/self/status=$("$D/rootshell" -c 'grep "^Uid:" /proc/self/status' 2>/dev/null | tr '\n' ' ')"
    else
        say "rootshell not uid=0: id -u=[$RO]"; return 1
    fi
    say "enforce=$(cat /sys/fs/selinux/enforce 2>/dev/null)"
}

cmd_heartbeat() {
    need_file absloader; need_file k40beat2.ko
    rsh "$D/absloader $D/k40beat2.ko"
}

cmd_ksu() {
    need_file absloader; need_file kernelsu.ko
    rsh "echo 0 > /proc/sys/kernel/kptr_restrict; $D/absloader $D/kernelsu.ko k40_skip=2"
}

cmd_fix() {
    need_file absloader; need_file k40fix.ko
    rsh "$D/absloader $D/k40fix.ko"
    echo "[ctl] --- k40fix dmesg ---"
    dmesg 2>/dev/null | grep k40fix | tail -n 4
}

cmd_enforce() {
    rsh 'echo 1 > /sys/fs/selinux/enforce; echo write_rc=$?; cat /sys/fs/selinux/enforce; echo'
}

cmd_manager() {
    am start -n me.weishu.kernelsu/.ui.MainActivity 2>&1 | tail -n 2
    sleep 3
    P=$(pidof me.weishu.kernelsu 2>/dev/null)
    say "manager pid=$P"
    [ -n "$P" ] && grep -E '^(State|Seccomp):' /proc/$P/status 2>/dev/null
    dumpsys window 2>/dev/null | grep -m1 mCurrentFocus
}

cmd_probe() {
    echo "enforce=$(cat /sys/fs/selinux/enforce) checkreqprot=$(cat /sys/fs/selinux/checkreqprot) kptr=$(cat /proc/sys/kernel/kptr_restrict)"
    grep -c '^kernelsu ' /proc/modules 2>/dev/null
    grep -E 'k40fix|kernelsu' /proc/modules 2>/dev/null | cut -d' ' -f1-4
    dmesg 2>/dev/null | grep -E 'k40fix|kernelsu|KernelSU' | tail -n 5
}

case "$1" in
    status) cmd_status ;;
    escalate) cmd_escalate ;;
    heartbeat) cmd_heartbeat ;;
    ksu) cmd_ksu ;;
    fix) cmd_fix ;;
    enforce) cmd_enforce ;;
    manager) cmd_manager ;;
    probe) cmd_probe ;;
    *) echo "usage: $0 status|escalate|heartbeat|ksu|fix|enforce|manager|probe"; exit 2 ;;
esac
