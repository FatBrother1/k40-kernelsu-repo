package com.fatbrother1.k40root.core

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/**
 * Thin wrapper around Shizuku's shell-uid process API.
 *
 * The 99235 chain must run as uid 2000 in the `shell` SELinux domain, which is
 * exactly what Shizuku provides when started over wireless debugging / adb.
 */
object ShizukuShell {

    data class Result(val code: Int, val output: String)

    fun binderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        binderAlive() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun requestPermission(requestCode: Int = 1001) {
        try {
            Shizuku.requestPermission(requestCode)
        } catch (_: Throwable) {
        }
    }

    fun uid(): Int? = try {
        if (binderAlive()) Shizuku.getUid() else null
    } catch (_: Throwable) {
        null
    }

    fun selinuxContext(): String? = try {
        if (binderAlive()) Shizuku.getSELinuxContext() else null
    } catch (_: Throwable) {
        null
    }

    /**
     * Run [command] as the Shizuku server's uid. Output lines from both
     * stdout and stderr are passed to [onLine] as they arrive.
     *
     * ShizukuRemoteProcess.waitFor(timeout) can return while the remote
     * exitValue() state is not ready ("process hasn't exited"). We therefore
     * wait in a helper thread and never call exitValue(); stdout/stderr are
     * read to EOF, and the process is destroyed if the helper does not finish
     * within [timeoutSec].
     */
    fun exec(
        command: List<String>,
        env: Map<String, String> = emptyMap(),
        cwd: String? = "/",
        timeoutSec: Long = 180,
        stdin: ByteArray? = null,
        onLine: ((String) -> Unit)? = null,
    ): Result {
        val sb = StringBuilder()
        val lock = Any()
        var process: Process? = null
        try {
            val p = Shizuku.newProcess(
                command.toTypedArray(),
                env.map { "${it.key}=${it.value}" }.toTypedArray(),
                cwd ?: "/",
            )
            process = p
            fun emit(line: String) {
                synchronized(lock) { sb.append(line).append('\n') }
                onLine?.invoke(line)
            }
            val out = Thread {
                try {
                    p.inputStream.bufferedReader().useLines { lines -> lines.forEach(::emit) }
                } catch (_: Throwable) {
                }
            }
            val err = Thread {
                try {
                    p.errorStream.bufferedReader().useLines { lines -> lines.forEach(::emit) }
                } catch (_: Throwable) {
                }
            }
            val writer = Thread {
                try {
                    if (stdin == null) {
                        p.outputStream.close()
                    } else {
                        p.outputStream.use { it.write(stdin) }
                    }
                } catch (_: Throwable) {
                }
            }
            out.isDaemon = true
            err.isDaemon = true
            writer.isDaemon = true
            out.start()
            err.start()
            writer.start()

            var code = -1
            var exited = false
            val waiter = Thread {
                try {
                    code = p.waitFor()
                    exited = true
                } catch (_: Throwable) {
                }
            }
            waiter.isDaemon = true
            waiter.start()
            waiter.join(timeoutSec * 1000)
            if (waiter.isAlive) {
                try {
                    p.destroy()
                } catch (_: Throwable) {
                }
                waiter.join(3000)
            }
            out.join(5000)
            err.join(5000)
            writer.join(3000)
            if (out.isAlive || err.isAlive) {
                try {
                    p.destroy()
                } catch (_: Throwable) {
                }
            }
            return Result(if (exited) code else -1, synchronized(lock) { sb.toString() })
        } catch (t: Throwable) {
            return Result(-2, "Shizuku process failed: ${t.message}")
        } finally {
            try {
                process?.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    /** Stream [bytes] into [path] as shell, then chmod. */
    fun writeFile(path: String, bytes: ByteArray, mode: String = "644"): Result {
        val quoted = path.replace("'", "'\\''")
        return exec(
            command = listOf("sh", "-c", "cat > '$quoted' && chmod $mode '$quoted'"),
            cwd = "/",
            timeoutSec = 120,
            stdin = bytes,
        )
    }
}
