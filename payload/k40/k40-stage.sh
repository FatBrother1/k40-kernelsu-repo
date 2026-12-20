#!/system/bin/sh
# Redmi K40 (alioth) K40-stage: 在 Shizuku / adb shell (uid 2000 无 root) 下运行。
# 前提: 本脚本与 credpunch / rootshell / rootshelld / k40.sig / run-alioth.sh 位于同一目录
#       (通常 /sdcard/cccodroid/rmop/k40)，或已在 /data/local/tmp。
# 它会把缺的文件拷到 /data/local/tmp，然后跑 run-alioth.sh，等待提权与 rootshelld。
#
# 成功判据（外部视角，不靠程序自报）：
#   1) /sys/fs/selinux/enforce 变成 0 (K40 运行期 live enforcing 字节被清零)
#   2) /data/local/tmp/root-ready-alioth.txt 出现 (uid/eff=0 门禁通过后 fork 进程写入)
#   3) /data/local/tmp/rootshell -c 'id -u' 输出 0（或 /proc/self/status 的 Uid: 0；`id` 可能因残留无效 gid 而报错）
# 不涉及任何 reboot / 刷机 / 模块加载。

D=/data/local/tmp
SRC=${0%/*}
[ "$SRC" = "$0" ] && SRC=.

mkdir -p "$D" 2>/dev/null
if [ "$SRC" != "$D" ]; then
    for f in credpunch rootshell rootshelld k40.sig run-alioth.sh; do
        if [ -f "$SRC/$f" ]; then
            cp "$SRC/$f" "$D/$f" || echo "[warn] copy $f failed"
        fi
    done
fi
chmod 755 "$D/credpunch" "$D/rootshell" "$D/rootshelld" "$D/run-alioth.sh" 2>/dev/null
chmod 644 "$D/k40.sig" 2>/dev/null
cd "$D" || exit 1

echo "[stage] before: uid=$(id -u) enfor=$(cat /sys/fs/selinux/enforce 2>/dev/null) perf_paranoid=$(cat /proc/sys/kernel/perf_event_paranoid 2>/dev/null)"
echo "[stage] kernel: $(uname -r)"

rm -f "$D/st1.out" "$D/credpunch-log-alioth.txt" "$D/root-ready-alioth.txt" \
      "$D/rootshelld.log" "$D/rksh.sock" 2>/dev/null

# 先确认 perf 路径是否真的由 init 放开 (仅检查，不修改任何 sysctl)
PP=$(cat /proc/sys/kernel/perf_event_paranoid 2>/dev/null)
echo "[stage] perf_event_paranoid=$PP (K40 预期 -1; 若为 3 说明 init perf_lsm 检测未生效，perf 泄漏会被拒)"

( setsid nohup sh "$D/run-alioth.sh" > "$D/st1.out" 2>&1 & )
echo "[stage] credpunch launched"

i=0
while [ $i -lt 150 ]; do
    sleep 1
    i=$((i+1))
    EN=$(cat /sys/fs/selinux/enforce 2>/dev/null)
    [ -f "$D/root-ready-alioth.txt" ] && break
    [ "$EN" = "0" ] && [ -f "$D/rksh.sock" ] && break
done

EN=$(cat /sys/fs/selinux/enforce 2>/dev/null)
READY=0; [ -f "$D/root-ready-alioth.txt" ] && READY=1
echo "[stage] after ${i}s: enfor=$EN ready=$READY rksh=$([ -S "$D/rksh.sock" ] && echo sock || echo none)"

RK=0
j=0
while [ $j -lt 30 ]; do
    # credpunch leaves an invalid gid, so `id` itself can fail even though uid is 0.
    # Check numeric uid only (id -u == 0, or /proc/self/status Uid: 0 ...).
    U=$("$D/rootshell" -c 'id -u' 2>/dev/null | head -n 1 | tr -cd '0-9')
    if [ "$U" != "0" ]; then
        U=$("$D/rootshell" -c 'grep "^Uid:" /proc/self/status' 2>/dev/null | awk '{print $2}')
    fi
    if [ "$U" = "0" ]; then
        RK=1; echo "[stage] rootshell: uid=0 /proc/self/status ($("$D/rootshell" -c 'grep "^Uid:" /proc/self/status; getenforce' 2>/dev/null | tr '\n' ' '))"; break
    fi
    sleep 1
    j=$((j+1))
done

if [ "$RK" = "1" ]; then
    echo "[stage] SUCCESS: root 通道已建立 (rootshell -c '<cmd>')"
    echo "[stage] 日志: $D/credpunch-log-alioth.txt  $D/st1.out  $D/rootshelld.log"
    exit 0
fi

echo "[stage] FAIL: rootshell 不通 (enfor=$EN ready=$READY)"
echo "--- st1.out ---";   tail -20 "$D/st1.out" 2>/dev/null
echo "--- credpunch log ---"; tail -40 "$D/credpunch-log-alioth.txt" 2>/dev/null
echo "--- rootshelld.log ---"; tail -20 "$D/rootshelld.log" 2>/dev/null
exit 1
