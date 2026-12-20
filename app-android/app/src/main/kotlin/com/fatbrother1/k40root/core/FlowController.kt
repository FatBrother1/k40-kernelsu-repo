package com.fatbrother1.k40root.core

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fatbrother1.k40root.model.RunState
import com.fatbrother1.k40root.model.StageId
import com.fatbrother1.k40root.model.StageState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/**
 * Drives the full K40 chain. Two modes:
 *  - Local mode (app installed on the K40 itself): Shizuku (uid 2000 on the K40, or root)
 *    runs k40ctl.sh directly on this device. No IP, no port, no adb server.
 *  - Host mode (app on another phone, e.g. HONOR): Shizuku (uid 2000) -> bundled adb server
 *    -> adb connect <ip>:<port> -> K40 k40ctl.sh.
 */
class FlowController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val endpointProvider: () -> String,
) {
    private val main = Handler(Looper.getMainLooper())

    /** True when this app runs on the Redmi K40 itself (same kernel release). */
    val localMode: Boolean = RuntimeAssets.isLocalDevice()

    val logLines = mutableStateListOf<String>()

    var busy by mutableStateOf(false)
        private set
    var shizukuAlive by mutableStateOf(false)
        private set
    var shizukuGranted by mutableStateOf(false)
        private set
    var shizukuUid by mutableStateOf<Int?>(null)
        private set
    var runtimeReady by mutableStateOf(false)
        private set
    var serverUp by mutableStateOf(false)
        private set
    var connected by mutableStateOf(false)
        private set
    var deviceModel by mutableStateOf("—")
        private set
    var deviceKernel by mutableStateOf("—")
        private set
    var deviceSupported by mutableStateOf(false)
        private set
    var selinux by mutableStateOf("—")
        private set
    var enforceMode by mutableStateOf("—")
        private set
    var checkreqprot by mutableStateOf("—")
        private set
    var ksuLive by mutableStateOf(false)
        private set
    var fixLive by mutableStateOf(false)
        private set
    var beatLive by mutableStateOf(false)
        private set
    var managerPid by mutableStateOf("—")
        private set
    var managerSeccomp by mutableStateOf("—")
        private set
    var uptime by mutableStateOf("—")
        private set
    var currentAction by mutableStateOf("")
        private set
    var lastError by mutableStateOf<String?>(null)
        private set
    var hostAdbVersion by mutableStateOf("—")
        private set

    val stageStates = mutableStateMapOf<StageId, StageState>().apply {
        StageId.entries.forEach { put(it, StageState()) }
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener {
        log("Shizuku binder 已连接")
        refreshEnvironment()
    }
    private val binderDead = Shizuku.OnBinderDeadListener {
        shizukuAlive = false
        shizukuGranted = false
        log("Shizuku binder 已断开")
    }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == 1001) {
            shizukuGranted = result == PackageManager.PERMISSION_GRANTED
            if (shizukuGranted) {
                log("Shizuku 权限已授予")
                refreshEnvironment()
            } else {
                log("Shizuku 权限被拒绝")
                lastError = "未授予 Shizuku 权限"
            }
        }
    }

    init {
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceived)
            Shizuku.addBinderDeadListener(binderDead)
            Shizuku.addRequestPermissionResultListener(permissionResult)
        } catch (_: Throwable) {
        }
        log(if (localMode) "本机模式：在 K40 上直接通过 Shizuku 执行，无需 IP / 端口" else "主机模式：通过内置 adb 连接远程 K40")
        refreshEnvironment()
    }

    fun close() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceived)
            Shizuku.removeBinderDeadListener(binderDead)
            Shizuku.removeRequestPermissionResultListener(permissionResult)
        } catch (_: Throwable) {
        }
    }

    fun log(line: String) {
        if (line.isEmpty()) return
        main.post {
            logLines.add(line)
            if (logLines.size > 4000) logLines.subList(0, 1000).clear()
        }
    }

    fun clearLogs() = logLines.clear()

    fun requestShizuku() {
        if (!ShizukuShell.binderAlive()) {
            lastError = "Shizuku 未运行，请先打开 Shizuku 并启动服务"
            log(lastError!!)
            return
        }
        ShizukuShell.requestPermission(1001)
    }

    /* ---------------- local (on-K40) shell helpers ---------------- */

    private fun localEnv(): Map<String, String> = mapOf(
        "PATH" to "/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:/system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin",
        "HOME" to RuntimeAssets.PAYLOAD_DIR_REMOTE,
        "TMPDIR" to RuntimeAssets.PAYLOAD_DIR_REMOTE,
        "ANDROID_ROOT" to "/system",
        "ANDROID_DATA" to "/data",
        "EXTERNAL_STORAGE" to "/sdcard",
    )

    private fun localSh(
        script: String,
        timeoutSec: Long = 30,
        onLine: ((String) -> Unit)? = null,
    ): ShizukuShell.Result = ShizukuShell.exec(
        listOf("/system/bin/sh", "-c", script),
        env = localEnv(),
        cwd = RuntimeAssets.PAYLOAD_DIR_REMOTE,
        timeoutSec = timeoutSec,
        onLine = onLine,
    )

    /* ---------------- host environment ---------------- */

    fun refreshEnvironment() {
        scope.launch {
            shizukuAlive = withContext(Dispatchers.IO) { ShizukuShell.binderAlive() }
            shizukuGranted = withContext(Dispatchers.IO) { ShizukuShell.hasPermission() }
            shizukuUid = withContext(Dispatchers.IO) { ShizukuShell.uid() }
            if (!shizukuGranted) return@launch
            if (localMode) {
                val r = withContext(Dispatchers.IO) {
                    localSh(
                        "stat -c %s '${RuntimeAssets.PAYLOAD_DIR_REMOTE}/k40ctl.sh' 2>/dev/null; " +
                            "stat -c %s '${RuntimeAssets.PAYLOAD_DIR_REMOTE}/kernelsu.ko' 2>/dev/null; " +
                            "stat -c %s '${RuntimeAssets.PAYLOAD_DIR_REMOTE}/k40beat2.ko' 2>/dev/null",
                        timeoutSec = 15,
                    )
                }
                val l = r.output.lines().map { it.trim() }
                runtimeReady = l.getOrNull(0)?.toLongOrNull() == RuntimeAssets.K40CTL_SIZE &&
                    l.getOrNull(1)?.toLongOrNull() == RuntimeAssets.KSU_KO_SIZE &&
                    l.getOrNull(2)?.toLongOrNull() == RuntimeAssets.BEAT_KO_SIZE
                hostAdbVersion = "本机模式"
                serverUp = false
                refreshDeviceStateNow()
                return@launch
            }
            val r = withContext(Dispatchers.IO) {
                ShizukuShell.exec(
                    listOf(
                        "sh", "-c",
                        "test -x '${RuntimeAssets.ADB}' && '${RuntimeAssets.ADB}' version 2>/dev/null | head -n 1; " +
                            "cat /proc/net/tcp 2>/dev/null | grep -c ':3ABD '",
                    ),
                    env = mapOf("HOME" to RuntimeAssets.HOME, "LD_LIBRARY_PATH" to RuntimeAssets.LIB),
                    timeoutSec = 20,
                )
            }
            val lines = r.output.lines().map { it.trim() }
            hostAdbVersion = lines.firstOrNull { it.contains("Android Debug Bridge") } ?: "—"
            serverUp = (lines.lastOrNull { it.toIntOrNull() != null }?.toIntOrNull() ?: 0) > 0
            runtimeReady = hostAdbVersion != "—"
            if (connected) refreshDeviceState()
        }
    }

    fun ensureRuntime(force: Boolean = false, onDone: ((Boolean) -> Unit)? = null) {
        if (busy) return
        if (!requireShizuku()) { onDone?.invoke(false); return }
        scope.launch {
            busy = true
            currentAction = if (localMode) "部署载荷" else "部署运行时"
            lastError = null
            val ok = withContext(Dispatchers.IO) {
                if (localMode) {
                    RuntimeAssets.stageLocalPayload(context, force) { log(it) }
                } else {
                    RuntimeAssets.stage(context, force) { log(it) }
                }
            }
            runtimeReady = ok
            busy = false
            currentAction = ""
            onDone?.invoke(ok)
        }
    }

    fun startHostServer(onDone: ((Boolean) -> Unit)? = null) {
        if (busy) return
        if (localMode) {
            log("本机模式不需要 adb server")
            onDone?.invoke(true)
            return
        }
        if (!requireShizuku()) { onDone?.invoke(false); return }
        scope.launch {
            busy = true
            currentAction = "启动内置 adb server"
            lastError = null
            val ok = withContext(Dispatchers.IO) {
                if (!RuntimeAssets.stage(context, false) { log(it) }) return@withContext false
                RuntimeAssets.startServer { log(it) }
            }
            serverUp = ok
            if (!ok) lastError = "adb server 启动失败"
            busy = false
            currentAction = ""
            onDone?.invoke(ok)
        }
    }

    /* ---------------- adb wait helpers ---------------- */

    private fun hostAdb(args: String, timeoutSec: Long = 60, quiet: Boolean = false, onLine: ((String) -> Unit)? = null): ShizukuShell.Result {
        val r = ShizukuShell.exec(
            listOf("sh", "-c", RuntimeAssets.adbCmd(args)),
            env = mapOf("HOME" to RuntimeAssets.HOME, "LD_LIBRARY_PATH" to RuntimeAssets.LIB),
            timeoutSec = timeoutSec,
            onLine = onLine,
        )
        if (!quiet) r.output.lines().forEach { if (it.isNotBlank()) log("[adb] $it") }
        return r
    }

    private fun target(): String = endpointProvider()

    fun connect() {
        if (busy) return
        if (!requireShizuku()) return
        if (!localMode) {
            val ep = target()
            if (ep.isEmpty()) {
                lastError = "请先填写 K40 的 IP 和端口"
                log(lastError!!)
                return
            }
        }
        scope.launch {
            busy = true
            lastError = null
            currentAction = if (localMode) "读取本机状态" else "连接 K40"
            stageStates[StageId.CONNECT] = StageState(RunState.RUNNING, "")
            try {
                if (localMode) {
                    if (!connectLocalNow()) return@launch
                    return@launch
                }
                val ep = target()
                if (!ensureRuntimeNow()) return@launch
                if (!serverEnsureNow()) return@launch
                log("== 连接 $ep ==")
                // disconnect any stale transport for this ip:port, then connect
                val c = withContext(Dispatchers.IO) {
                    hostAdb("disconnect $ep 2>/dev/null; connect $ep", timeoutSec = 40)
                }
                val online = withContext(Dispatchers.IO) { waitOnline(ep, 12) }
                if (!online && c.output.contains("refused", ignoreCase = true)) {
                    log("连接被拒：K40 的无线调试端口可能已变化")
                }
                if (!online) {
                    stageStates[StageId.CONNECT] = StageState(RunState.FAIL, "连接失败")
                    lastError = "连接 $ep 失败（端口可能已变化或无线调试已关闭）"
                    log(lastError!!)
                    return@launch
                }
                connected = true
                refreshDeviceStateNow()
                stageStates[StageId.CONNECT] = StageState(
                    if (deviceSupported) RunState.PASS else RunState.FAIL,
                    if (deviceSupported) "已连接" else "内核不匹配",
                )
                if (!deviceSupported) {
                    lastError = "内核不匹配：${deviceKernel}（需要 ${RuntimeAssets.KERNEL_RELEASE}）"
                    log(lastError!!)
                }
            } finally {
                busy = false
                currentAction = ""
            }
        }
    }

    private suspend fun connectLocalNow(): Boolean {
        currentAction = "读取本机状态"
        refreshDeviceStateNow()
        stageStates[StageId.CONNECT] = StageState(
            if (deviceSupported) RunState.PASS else RunState.FAIL,
            if (deviceSupported) "本机 · $deviceModel" else "内核不匹配",
        )
        if (!deviceSupported) {
            lastError = "内核不匹配：${deviceKernel}（需要 ${RuntimeAssets.KERNEL_RELEASE}）"
            log(lastError!!)
            return false
        }
        return true
    }

    private suspend fun waitOnline(ep: String, tries: Int): Boolean {
        var ok = false
        for (i in 0 until tries) {
            val r = hostAdb("devices", timeoutSec = 15)
            if (r.output.lines().any { it.startsWith("$ep") && it.contains("\tdevice") }) { ok = true; break }
            // some adb versions print "<ip>:<port>\tdevice" with spaces
            if (r.output.lines().any { it.trim().startsWith("$ep") && it.trim().endsWith("device") }) { ok = true; break }
            Thread.sleep(1000)
        }
        return ok
    }

    fun refreshDeviceState() {
        if (busy) { scope.launch { refreshDeviceStateNow() }; return }
        scope.launch {
            busy = true
            refreshDeviceStateNow()
            busy = false
        }
    }

    private suspend fun refreshDeviceStateNow() {
        currentAction = "读取 K40 状态"
        if (localMode) {
            val script =
                "echo K=\$(uname -r); echo E=\$(cat /sys/fs/selinux/enforce 2>/dev/null); " +
                    "echo C=\$(cat /sys/fs/selinux/checkreqprot 2>/dev/null); echo U=\$(cut -d\" \" -f1 /proc/uptime 2>/dev/null); " +
                    "echo M=\$(getprop ro.product.model 2>/dev/null); " +
                    "echo MOD=\$(grep -E \"^(kernelsu|k40fix|k40beat) \" /proc/modules 2>/dev/null | cut -d\" \" -f1 | tr \"\\n\" \",\"); " +
                    "P=\$(pidof me.weishu.kernelsu 2>/dev/null); echo pid=\$P; " +
                    "[ -n \"\$P\" ] && grep -E \"^(State|Seccomp):\" /proc/\$P/status 2>/dev/null; true"
            val r = withContext(Dispatchers.IO) { localSh(script, timeoutSec = 25) }
            currentAction = ""
            val kv = r.output.lines().mapNotNull { line ->
                val t = line.trim()
                val idx = t.indexOf('=')
                if (idx in 1..3) t.substring(0, idx) to t.substring(idx + 1).trim() else null
            }.toMap()
            if (!kv.containsKey("K")) {
                connected = false
                log("读取本机状态失败：${r.output.trim().ifEmpty { "无输出" }}")
                return
            }
            connected = true
            deviceKernel = kv["K"] ?: "—"
            selinux = kv["E"] ?: "—"
            enforceMode = if (selinux == "Enforcing") "强制模式" else if (selinux == "Permissive") "宽容模式" else selinux
            checkreqprot = kv["C"] ?: "—"
            uptime = kv["U"] ?: "—"
            deviceModel = kv["M"] ?: "—"
            deviceSupported = deviceKernel == RuntimeAssets.KERNEL_RELEASE
            val mods = (kv["MOD"] ?: "").split(',').filter { it.isNotBlank() }
            ksuLive = mods.contains("kernelsu")
            fixLive = mods.contains("k40fix")
            beatLive = mods.contains("k40beat")
            managerPid = Regex("""pid=(\d+)""").find(r.output)?.groupValues?.get(1) ?: "—"
            managerSeccomp = Regex("""Seccomp:\s*(\d+)""").find(r.output)?.groupValues?.get(1) ?: "—"
            return
        }
        val ep = target()
        val r = withContext(Dispatchers.IO) {
            hostAdb(
                "-s $ep shell 'echo K=\$(uname -r); echo E=\$(cat /sys/fs/selinux/enforce 2>/dev/null); " +
                    "echo C=\$(cat /sys/fs/selinux/checkreqprot 2>/dev/null); echo U=\$(cut -d\" \" -f1 /proc/uptime 2>/dev/null); " +
                    "echo M=\$(getprop ro.product.model 2>/dev/null)'",
                timeoutSec = 25, quiet = true,
            )
        }
        currentAction = ""
        val kv = r.output.lines().mapNotNull { line ->
            val t = line.trim()
            val idx = t.indexOf('=')
            if (idx in 1..2) t.substring(0, idx) to t.substring(idx + 1).trim() else null
        }.toMap()
        if (!kv.containsKey("K")) {
            connected = false
            log("读取 K40 状态失败：${r.output.trim().ifEmpty { "无输出" }}")
            return
        }
        connected = true
        deviceKernel = kv["K"] ?: "—"
        selinux = kv["E"] ?: "—"
        enforceMode = if (selinux == "Enforcing") "强制模式" else if (selinux == "Permissive") "宽容模式" else selinux
        checkreqprot = kv["C"] ?: "—"
        uptime = kv["U"] ?: "—"
        deviceModel = kv["M"] ?: "—"
        deviceSupported = deviceKernel == RuntimeAssets.KERNEL_RELEASE
        val m = withContext(Dispatchers.IO) {
            hostAdb("-s $ep shell 'grep -E \"^(kernelsu|k40fix|k40beat) \" /proc/modules 2>/dev/null'", timeoutSec = 20, quiet = true)
        }
        ksuLive = m.output.contains("kernelsu ")
        fixLive = m.output.contains("k40fix ")
        beatLive = m.output.contains("k40beat ")
        val mgr = withContext(Dispatchers.IO) {
            hostAdb(
                "-s $ep shell 'P=\$(pidof me.weishu.kernelsu 2>/dev/null); echo pid=\$P; " +
                    "[ -n \"\$P\" ] && grep -E \"^(State|Seccomp):\" /proc/\$P/status 2>/dev/null'",
                timeoutSec = 20, quiet = true,
            )
        }
        managerPid = Regex("""pid=(\d+)""").find(mgr.output)?.groupValues?.get(1) ?: "—"
        managerSeccomp = Regex("""Seccomp:\s*(\d+)""").find(mgr.output)?.groupValues?.get(1) ?: "—"
    }

    /* ---------------- stage execution ---------------- */

    fun runStage(stage: StageId) {
        if (busy) return
        if (!requireShizuku()) return
        val ep = target()
        if (!localMode && ep.isEmpty()) { lastError = "请先填写 K40 的 IP 和端口"; log(lastError!!); return }
        scope.launch {
            busy = true
            lastError = null
            stageStates[stage] = StageState(RunState.RUNNING, "")
            try {
                if (!ensureRuntimeNow()) { stageStates[stage] = StageState(RunState.FAIL, "运行时未部署"); return@launch }
                if (!serverEnsureNow()) { stageStates[stage] = StageState(RunState.FAIL, "adb server 未运行"); return@launch }
                if (stage != StageId.CONNECT && (!connected || !deviceSupported)) {
                    if (!connectNow(ep)) { stageStates[stage] = StageState(RunState.FAIL, if (localMode) "内核不匹配" else "未连接"); return@launch }
                }
                when (stage) {
                    StageId.CONNECT -> connectNow(ep)
                    StageId.DEPLOY -> deployNow(ep)
                    StageId.ESCALATE -> escalateNow(ep)
                    StageId.HEARTBEAT -> heartbeatNow(ep)
                    StageId.KSU -> ksuNow(ep)
                    StageId.FIX -> fixNow(ep)
                    StageId.ENFORCE -> enforceNow(ep)
                    StageId.MANAGER -> managerNow(ep)
                }
                refreshDeviceStateNow()
            } finally {
                busy = false
                currentAction = ""
            }
        }
    }

    fun runFullFlow() {
        if (busy) return
        if (!requireShizuku()) return
        val ep = target()
        if (!localMode && ep.isEmpty()) { lastError = "请先填写 K40 的 IP 和端口"; log(lastError!!); return }
        scope.launch {
            busy = true
            lastError = null
            StageId.entries.forEach { stageStates[it] = StageState() }
            try {
                if (!ensureRuntimeNow()) return@launch
                if (!serverEnsureNow()) return@launch
                if (!connectNow(ep)) return@launch
                if (!deviceSupported) return@launch
                // If already loaded in this boot, skip the destructive load steps.
                refreshDeviceStateNow()
                if (!ksuLive) {
                    if (!deployNow(ep)) return@launch
                    if (!escalateNow(ep)) return@launch
                    if (!heartbeatNow(ep)) return@launch
                    if (!ksuNow(ep)) return@launch
                } else {
                    log("kernelsu 已在本 boot 加载，跳过部署/提权/加载")
                    stageStates[StageId.DEPLOY] = StageState(RunState.SKIP, "已加载")
                    stageStates[StageId.ESCALATE] = StageState(RunState.SKIP, "已加载")
                    stageStates[StageId.HEARTBEAT] = StageState(RunState.SKIP, "已加载")
                    stageStates[StageId.KSU] = StageState(RunState.SKIP, "已加载")
                }
                if (!fixLive) {
                    if (!fixNow(ep)) return@launch
                } else {
                    stageStates[StageId.FIX] = StageState(RunState.SKIP, "k40fix 已加载")
                }
                if (selinux != "Enforcing") {
                    if (!enforceNow(ep)) return@launch
                } else {
                    stageStates[StageId.ENFORCE] = StageState(RunState.SKIP, "已是 Enforcing")
                }
                managerNow(ep)
            } finally {
                busy = false
                currentAction = ""
                refreshDeviceState()
            }
        }
    }

    /* ---------------- individual stage bodies ---------------- */

    private suspend fun ensureRuntimeNow(): Boolean {
        if (runtimeReady) return true
        currentAction = if (localMode) "部署载荷" else "部署运行时"
        val ok = withContext(Dispatchers.IO) {
            if (localMode) {
                RuntimeAssets.stageLocalPayload(context, false) { log(it) }
            } else {
                RuntimeAssets.stage(context, false) { log(it) }
            }
        }
        runtimeReady = ok
        if (!ok) { lastError = "运行时部署失败"; log(lastError!!) }
        currentAction = ""
        return ok
    }

    private suspend fun serverEnsureNow(): Boolean {
        if (localMode) return true
        if (serverUp && withContext(Dispatchers.IO) { RuntimeAssets.serverRunning() }) return true
        currentAction = "启动内置 adb server"
        val ok = withContext(Dispatchers.IO) { RuntimeAssets.startServer { log(it) } }
        serverUp = ok
        if (!ok) { lastError = "adb server 启动失败"; log(lastError!!) }
        currentAction = ""
        return ok
    }

    private suspend fun connectNow(ep: String): Boolean {
        if (localMode) return connectLocalNow()
        currentAction = "连接 K40"
        log("== 连接 $ep ==")
        withContext(Dispatchers.IO) { hostAdb("disconnect $ep 2>/dev/null; connect $ep", timeoutSec = 40) }
        val online = withContext(Dispatchers.IO) { waitOnline(ep, 12) }
        if (!online) {
            stageStates[StageId.CONNECT] = StageState(RunState.FAIL, "连接失败")
            lastError = "连接 $ep 失败（端口可能已变化或无线调试已关闭）"
            log(lastError!!)
            currentAction = ""
            return false
        }
        connected = true
        refreshDeviceStateNow()
        stageStates[StageId.CONNECT] = StageState(
            if (deviceSupported) RunState.PASS else RunState.FAIL,
            if (deviceSupported) "已连接 · $deviceModel" else "内核不匹配",
        )
        currentAction = ""
        if (!deviceSupported) {
            lastError = "内核不匹配：$deviceKernel（需要 ${RuntimeAssets.KERNEL_RELEASE}）"
            log(lastError!!)
            return false
        }
        return true
    }

    private suspend fun k40ctl(ep: String, cmd: String, timeoutSec: Long): ShizukuShell.Result {
        currentAction = "K40: $cmd"
        log("$ k40ctl.sh $cmd")
        val r = if (localMode) {
            withContext(Dispatchers.IO) {
                localSh("sh ${RuntimeAssets.PAYLOAD_DIR_REMOTE}/k40ctl.sh $cmd", timeoutSec = timeoutSec, onLine = { log(it) })
            }
        } else {
            withContext(Dispatchers.IO) {
                ShizukuShell.exec(
                    listOf("sh", "-c", RuntimeAssets.adbCmd("-s $ep shell sh ${RuntimeAssets.PAYLOAD_DIR_REMOTE}/k40ctl.sh $cmd")),
                    env = mapOf("HOME" to RuntimeAssets.HOME, "LD_LIBRARY_PATH" to RuntimeAssets.LIB),
                    timeoutSec = timeoutSec,
                    onLine = { log(it) },
                )
            }
        }
        log("[k40ctl $cmd exit ${r.code}]")
        return r
    }

    private suspend fun deployNow(ep: String): Boolean {
        stageStates[StageId.DEPLOY] = StageState(RunState.RUNNING, "")
        currentAction = "部署载荷到 K40"
        if (localMode) {
            log("== 部署载荷到 /data/local/tmp（本机） ==")
            val ok = withContext(Dispatchers.IO) { RuntimeAssets.stageLocalPayload(context, true) { log(it) } }
            if (!ok) {
                stageStates[StageId.DEPLOY] = StageState(RunState.FAIL, "部署失败")
                lastError = "载荷部署失败"
                log(lastError!!)
                currentAction = ""
                return false
            }
            runtimeReady = true
            stageStates[StageId.DEPLOY] = StageState(RunState.PASS, "已部署")
            currentAction = ""
            return true
        }
        log("== 部署载荷到 K40 /data/local/tmp ==")
        // push each payload file from the host /data/local/tmp/k40root/payload to the K40
        val files = RuntimeAssets.PAYLOAD_FILES.joinToString(" ") { "${RuntimeAssets.PAYLOAD}/$it" }
        val r = withContext(Dispatchers.IO) {
            hostAdb("-s $ep push $files ${RuntimeAssets.PAYLOAD_DIR_REMOTE}/", timeoutSec = 180)
        }
        if (r.code != 0) {
            stageStates[StageId.DEPLOY] = StageState(RunState.FAIL, "push 失败")
            lastError = "adb push 失败（exit ${r.code}）"
            log(lastError!!)
            currentAction = ""
            return false
        }
        val chmod = withContext(Dispatchers.IO) {
            hostAdb(
                "-s $ep shell 'cd ${RuntimeAssets.PAYLOAD_DIR_REMOTE} && chmod 755 credpunch rootshell rootshelld run-alioth.sh k40-stage.sh absloader k40-ksu.sh k40ctl.sh && chmod 644 k40.sig *.ko && ls -l k40ctl.sh absloader kernelsu.ko k40fix.ko k40beat2.ko credpunch | wc -l'",
                timeoutSec = 30,
            )
        }
        log(chmod.output.trim())
        stageStates[StageId.DEPLOY] = StageState(RunState.PASS, "已推送")
        currentAction = ""
        return true
    }

    private suspend fun escalateNow(ep: String): Boolean {
        log("== credpunch 提权（k40-stage.sh）==")
        val r = k40ctl(ep, "escalate", timeoutSec = 240)
        val ok = r.output.contains("rootshell uid=0 OK")
        stageStates[StageId.ESCALATE] = StageState(if (ok) RunState.PASS else RunState.FAIL, if (ok) "uid=0" else "失败")
        if (!ok) { lastError = "credpunch 提权失败"; log(lastError!!) }
        return ok
    }

    private suspend fun heartbeatNow(ep: String): Boolean {
        log("== 加载心跳模块 k40beat2.ko ==")
        val r = k40ctl(ep, "heartbeat", timeoutSec = 60)
        val ok = r.output.contains("init_module -> 0")
        stageStates[StageId.HEARTBEAT] = StageState(if (ok) RunState.PASS else RunState.FAIL, if (ok) "k40beat Live" else "失败")
        if (!ok) { lastError = "心跳模块加载失败"; log(lastError!!) }
        return ok
    }

    private suspend fun ksuNow(ep: String): Boolean {
        log("== 加载 KernelSU LKM（k40_skip=2）==")
        val r = k40ctl(ep, "ksu", timeoutSec = 120)
        val ok = r.output.contains("init_module -> 0")
        if (ok) {
            // confirm modules
            val m = if (localMode) {
                withContext(Dispatchers.IO) { localSh("grep -E '^kernelsu ' /proc/modules", timeoutSec = 20) }
            } else {
                withContext(Dispatchers.IO) { hostAdb("-s $ep shell 'grep -E \"^kernelsu \" /proc/modules'", timeoutSec = 20) }
            }
            ksuLive = m.output.contains("kernelsu ")
            stageStates[StageId.KSU] = StageState(if (ksuLive) RunState.PASS else RunState.FAIL, if (ksuLive) "kernelsu Live" else "未出现")
            if (!ksuLive) { lastError = "kernelsu 模块未出现"; log(lastError!!) }
            return ksuLive
        }
        stageStates[StageId.KSU] = StageState(RunState.FAIL, "加载失败")
        lastError = "KernelSU 加载失败"
        log(lastError!!)
        return false
    }

    private suspend fun fixNow(ep: String): Boolean {
        log("== 修复 SELinux 状态（k40fix.ko）==")
        val r = k40ctl(ep, "fix", timeoutSec = 60)
        val ok = r.output.contains("k40fix: after:") || r.output.contains("init_module -> 0")
        val after = Regex("""k40fix: after:[^\n]*""").find(r.output)?.value
        stageStates[StageId.FIX] = StageState(if (ok) RunState.PASS else RunState.FAIL, after ?: if (ok) "已修复" else "失败")
        if (!ok) { lastError = "k40fix 加载失败"; log(lastError!!) }
        return ok
    }

    private suspend fun enforceNow(ep: String): Boolean {
        log("== 切换到 SELinux 强制模式 ==")
        val r = k40ctl(ep, "enforce", timeoutSec = 60)
        val ok = r.output.contains("write_rc=0") || r.output.lines().any { it.trim() == "1" }
        // verify
        Thread.sleep(2000)
        val en = if (localMode) {
            withContext(Dispatchers.IO) { localSh("getenforce; cat /proc/uptime", timeoutSec = 20) }
        } else {
            withContext(Dispatchers.IO) { hostAdb("-s $ep shell 'getenforce; cat /proc/uptime'", timeoutSec = 20) }
        }
        val enforcing = en.output.contains("Enforcing")
        selinux = if (enforcing) "Enforcing" else selinux
        enforceMode = if (enforcing) "强制模式" else enforceMode
        stageStates[StageId.ENFORCE] = StageState(if (enforcing) RunState.PASS else RunState.FAIL, if (enforcing) "Enforcing" else "仍为 $selinux")
        if (!enforcing) { lastError = "切换强制模式失败"; log(lastError!!) }
        return enforcing
    }

    private suspend fun managerNow(ep: String): Boolean {
        log("== 启动 KernelSU Manager ==")
        val r = k40ctl(ep, "manager", timeoutSec = 60)
        val pid = Regex("""manager pid=(\d+)""").find(r.output)?.groupValues?.get(1)
        val seccomp = Regex("""Seccomp:\s*(\d+)""").find(r.output)?.groupValues?.get(1)
        val ok = pid != null
        stageStates[StageId.MANAGER] = StageState(
            if (ok) RunState.PASS else RunState.WARN,
            if (ok) "pid=$pid Seccomp=${seccomp ?: "?"}" else "未检测到 Manager 进程",
        )
        return ok
    }

    private fun requireShizuku(): Boolean {
        if (!ShizukuShell.binderAlive()) {
            lastError = "Shizuku 未运行，请先打开 Shizuku 并启动服务"
            log(lastError!!)
            return false
        }
        if (!ShizukuShell.hasPermission()) {
            lastError = "未授予 Shizuku 权限"
            log(lastError!!)
            requestShizuku()
            return false
        }
        shizukuAlive = true
        shizukuGranted = true
        return true
    }
}
