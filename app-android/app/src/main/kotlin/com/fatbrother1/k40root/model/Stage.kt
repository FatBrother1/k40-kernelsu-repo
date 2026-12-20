package com.fatbrother1.k40root.model

enum class RunState {
    IDLE,
    RUNNING,
    PASS,
    FAIL,
    SKIP,
    WARN,
}

data class StageState(
    val state: RunState = RunState.IDLE,
    val message: String = "",
)

enum class StageId(
    val title: String,
    val subtitle: String,
    val risk: String,
) {
    CONNECT(
        title = "1 · 连接 K40",
        subtitle = "Shizuku 启动内置 adb，adb connect <IP>:<端口>，校验内核 4.19.157-perf-g92c089fc2d37",
        risk = "低",
    ),
    DEPLOY(
        title = "2 · 部署载荷",
        subtitle = "把 credpunch / rootshell / rootshelld / k40.sig / run-alioth.sh / k40-stage.sh / absloader / k40beat2.ko / kernelsu.ko / k40fix.ko 推到 K40 的 /data/local/tmp",
        risk = "低",
    ),
    ESCALATE(
        title = "3 · credpunch 提权",
        subtitle = "在 K40 上执行 k40-stage.sh（CVE-2026-43499 GhostLock），约 7 秒拿到 uid=0 + SELinux permissive",
        risk = "中",
    ),
    HEARTBEAT(
        title = "4 · 心跳模块",
        subtitle = "absloader 加载 k40beat2.ko，每 2 秒写 /data/local/tmp/k40beat.log，用于确认内核仍存活",
        risk = "低",
    ),
    KSU(
        title = "5 · 加载 KernelSU LKM",
        subtitle = "absloader kernelsu.ko k40_skip=2（跳过 setenforce(true)），加载后 /proc/modules 显示 kernelsu Live",
        risk = "高",
    ),
    FIX(
        title = "6 · 修复 SELinux 状态 (k40fix)",
        subtitle = "absloader k40fix.ko：按 policydb.policycaps 重算被 credpunch 写脏的 selinux_state 字段，为强制模式做准备",
        risk = "中",
    ),
    ENFORCE(
        title = "7 · 切换到强制模式",
        subtitle = "echo 1 > /sys/fs/selinux/enforce，getenforce 变为 Enforcing；此后 credpunch 的 rootshell 通道失效",
        risk = "高",
    ),
    MANAGER(
        title = "8 · 启动 KernelSU Manager",
        subtitle = "am start me.weishu.kernelsu/.ui.MainActivity，确认 Manager 进程 Seccomp: 0 且 UI 显示「工作中」",
        risk = "低",
    ),
}
