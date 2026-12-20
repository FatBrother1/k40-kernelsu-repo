package com.fatbrother1.k40root.core

import android.content.Context
import java.io.File

/**
 * Deploys the bundled runtime (self-contained adb + libraries + adbkey + K40 payload)
 * to /data/local/tmp/k40root as uid 2000 through Shizuku.
 *
 * The app's private data dir is not executable on Android (W^X), so the adb client and
 * the K40 payload scripts must live under /data/local/tmp where uid 2000 can execute them.
 */
object RuntimeAssets {

    const val DIR = "/data/local/tmp/k40root"
    const val ADB = "$DIR/adb"
    const val LIB = "$DIR/lib"
    const val HOME = "$DIR/home"
    const val PAYLOAD = "$DIR/payload"
    const val TARBALL = "$DIR/runtime.tar"
    const val SERVER_LOG = "$DIR/adb-server.log"
    const val SERVER_PORT = 15037

    const val KERNEL_RELEASE = "4.19.157-perf-g92c089fc2d37"
    const val PAYLOAD_DIR_REMOTE = "/data/local/tmp"
    const val ADB_SIZE = 3532296L
    const val KSU_KO_SIZE = 369008L
    const val K40CTL_SIZE = 5478L
    const val BEAT_KO_SIZE = 283200L

    /**
     * True when this app runs on the Redmi K40 itself (same kernel release).
     * In that case the chain runs directly through the on-device Shizuku
     * (uid 2000 shell or root) and no wireless-debugging IP/port is needed.
     */
    fun isLocalDevice(): Boolean {
        val rel = try {
            System.getProperty("os.version")?.trim()
        } catch (_: Throwable) {
            null
        } ?: try {
            File("/proc/sys/kernel/osrelease").readText().trim()
        } catch (_: Throwable) {
            null
        }
        return rel == KERNEL_RELEASE
    }

    /** Deploy the K40 payload (assets/payload.tar) into /data/local/tmp via on-device Shizuku. */
    fun stageLocalPayload(context: Context, force: Boolean = false, onProgress: (String) -> Unit): Boolean {
        val bytes = context.assets.open("payload.tar").use { it.readBytes() }
        if (!force) {
            val probe = ShizukuShell.exec(
                listOf(
                    "sh", "-c",
                    "stat -c %s '$PAYLOAD_DIR_REMOTE/k40ctl.sh' 2>/dev/null; " +
                        "stat -c %s '$PAYLOAD_DIR_REMOTE/kernelsu.ko' 2>/dev/null; " +
                        "stat -c %s '$PAYLOAD_DIR_REMOTE/k40beat2.ko' 2>/dev/null",
                ),
                timeoutSec = 15,
            )
            val lines = probe.output.lines().map { it.trim() }
            if (probe.code == 0 && lines.size >= 3 &&
                lines[0].toLongOrNull() == K40CTL_SIZE &&
                lines[1].toLongOrNull() == KSU_KO_SIZE &&
                lines[2].toLongOrNull() == BEAT_KO_SIZE
            ) {
                onProgress("载荷已部署：$PAYLOAD_DIR_REMOTE")
                return true
            }
        }
        onProgress("部署载荷 (${bytes.size / 1024} KB) → $PAYLOAD_DIR_REMOTE …")
        val r = ShizukuShell.exec(
            listOf(
                "sh", "-c",
                "cd '$PAYLOAD_DIR_REMOTE' && cat > .k40payload.tar && " +
                    "toybox tar xf .k40payload.tar && rm -f .k40payload.tar && " +
                    "chmod 755 credpunch rootshell rootshelld run-alioth.sh k40-stage.sh absloader k40-ksu.sh k40ctl.sh 2>/dev/null; " +
                    "chmod 644 k40.sig *.ko 2>/dev/null; " +
                    "ls -l k40ctl.sh absloader kernelsu.ko k40fix.ko k40beat2.ko credpunch | wc -l",
            ),
            timeoutSec = 120,
            stdin = bytes,
            onLine = { onProgress(it) },
        )
        if (r.code != 0) {
            onProgress("部署载荷失败：${r.output.trim().takeLast(300)}")
            return false
        }
        onProgress("载荷部署完成：$PAYLOAD_DIR_REMOTE")
        return true
    }

    /** Files in payload/ that are pushed to the K40's /data/local/tmp and made executable. */
    val PAYLOAD_FILES = listOf(
        "credpunch", "rootshell", "rootshelld", "k40.sig", "run-alioth.sh", "k40-stage.sh",
        "absloader", "k40beat2.ko", "kernelsu.ko", "k40fix.ko", "k40-ksu.sh", "k40ctl.sh",
    )

    val EXECUTABLES = setOf(
        "adb", "credpunch", "rootshell", "rootshelld", "run-alioth.sh", "k40-stage.sh",
        "absloader", "k40-ksu.sh", "k40ctl.sh",
    )

    fun envPrefix(): String =
        "HOME='$HOME' LD_LIBRARY_PATH='$LIB'"

    fun adbCmd(args: String): String =
        "HOME='$HOME' LD_LIBRARY_PATH='$LIB' '$ADB' -L tcp:$SERVER_PORT $args"

    /**
     * Deploy the runtime tarball and unpack it on the host as uid 2000.
     * Idempotent: skips when the deployed adb binary has the same size as the asset.
     */
    fun stage(context: Context, force: Boolean = false, onProgress: (String) -> Unit): Boolean {
        // NOTE: aapt2 auto-decompresses assets ending in .gz (runtime.tar.gz would be
        // stored as assets/runtime.tar), so the asset is shipped as an uncompressed tar.
        val bytes = context.assets.open("runtime.tar").use { it.readBytes() }
        if (!force) {
            val probe = ShizukuShell.exec(
                listOf("sh", "-c", "stat -c %s '$ADB' 2>/dev/null; stat -c %s '$PAYLOAD/kernelsu.ko' 2>/dev/null"),
                timeoutSec = 15,
            )
            val lines = probe.output.lines().map { it.trim() }
            if (probe.code == 0 && lines.size >= 2 && lines[0].toLongOrNull() == ADB_SIZE &&
                lines[1].toLongOrNull() == KSU_KO_SIZE
            ) {
                onProgress("运行时已部署：$DIR")
                return true
            }
        }
        onProgress("部署运行时 (${bytes.size / 1024} KB) → $DIR …")
        val r = ShizukuShell.exec(
            listOf(
                "sh", "-c",
                "mkdir -p '$DIR' && chmod 700 '$DIR' && cd '$DIR' && " +
                    "cat > '$TARBALL' && chmod 600 '$TARBALL' && " +
                    "toybox tar xf '$TARBALL' && " +
                    "chmod 755 '$ADB' '$PAYLOAD'/* 2>/dev/null; " +
                    "chmod 644 '$PAYLOAD'/k40.sig '$PAYLOAD'/*.ko 2>/dev/null; " +
                    "chmod 700 '$HOME' '$HOME/.android' 2>/dev/null; chmod 600 '$HOME/.android/adbkey'; " +
                    "chmod 644 '$HOME/.android/adbkey.pub' 2>/dev/null; " +
                    "ls -l '$ADB' '$PAYLOAD' | head -20",
            ),
            timeoutSec = 120,
            stdin = bytes,
            onLine = { onProgress(it) },
        )
        if (r.code != 0) {
            onProgress("部署运行时失败：${r.output.trim().takeLast(300)}")
            return false
        }
        onProgress("运行时部署完成：$DIR")
        return true
    }

    fun serverRunning(): Boolean {
        val r = ShizukuShell.exec(
            listOf("sh", "-c", "pidof adb 2>/dev/null | tr ' ' '\\n' | wc -l; cat /proc/net/tcp 2>/dev/null | grep -c ':3ABD '"),
            timeoutSec = 15,
        )
        val lines = r.output.lines().map { it.trim() }
        // 15037 == 0x3ABD
        return (lines.getOrNull(1)?.toIntOrNull() ?: 0) > 0
    }

    /** Start the bundled adb server as uid 2000 in nodaemon mode (detached). */
    fun startServer(onLine: (String) -> Unit): Boolean {
        val r = ShizukuShell.exec(
            listOf(
                "sh", "-c",
                "cd '$DIR' && " +
                    "( setsid '$ADB' -L tcp:$SERVER_PORT server nodaemon >>'$SERVER_LOG' 2>&1 & ) ; " +
                    "sleep 2; " +
                    "cat /proc/net/tcp 2>/dev/null | grep -c ':3ABD '",
            ),
            env = mapOf("HOME" to HOME, "LD_LIBRARY_PATH" to LIB),
            timeoutSec = 30,
            onLine = onLine,
        )
        val listening = (r.output.lines().lastOrNull { it.trim().toIntOrNull() != null }?.trim()?.toIntOrNull() ?: 0) > 0
        if (!listening) {
            val log = ShizukuShell.exec(
                listOf("sh", "-c", "tail -n 15 '$SERVER_LOG' 2>/dev/null"),
                timeoutSec = 10,
            )
            onLine("adb server 未监听 $SERVER_PORT：${log.output.trim()}")
        }
        return listening
    }

    fun stopServer() {
        ShizukuShell.exec(
            listOf("sh", "-c", "'$ADB' -L tcp:$SERVER_PORT kill-server 2>/dev/null; pkill -f 'k40root/adb' 2>/dev/null; true"),
            env = mapOf("HOME" to HOME, "LD_LIBRARY_PATH" to LIB),
            timeoutSec = 15,
        )
    }
}
