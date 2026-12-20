# K40 KernelSU LKM adaptation — technical deep dive

This document describes how a KernelSU LKM (LKM = loadable kernel module) was
adapted to the Redmi K40 / POCO F3 / Mi 11X (**alioth**), HyperOS
OS1.0.10.0.TKHCNXM (Android 13), kernel
`4.19.157-perf-g92c089fc2d37`, and why each change was needed. It is the
English counterpart to §10.5–§10.11 of `docs/报告-K40适配.md`.

> **Authorized testing only.** The module writes kernel structures and patches
> kernel hook tables. It can lock up or reboot the device. Use only on devices
> you own or are authorized to test.

---

## 1. Target and kernel facts

| Item | Value |
|---|---|
| Device | Redmi K40 / POCO F3 / Mi 11X (alioth, M2012K11AC) |
| OS | HyperOS OS1.0.10.0.TKHCNXM (Android 13) |
| Kernel | `4.19.157-perf-g92c089fc2d37` — `#1 SMP PREEMPT Wed Oct 29 11:41:46 UTC 2025`, clang 10.0.7 for Android NDK, GNU ld 2.27 |
| Kernel `vermagic` | `4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64` |
| `CONFIG_MODVERSIONS` | `y`, but the tested module has an **empty `__versions` section** — `absloader` rewrites undefined symbols to absolute addresses (`SHN_ABS`), so the module carries no CRC dependencies. |
| `CONFIG_SECURITY_SELINUX` | `y`; SELinux is placed in permissive mode by credpunch and must stay permissive. |
| `/proc/sys/kernel/kptr_restrict` | Must be `0` while loading (otherwise `/proc/kallsyms` is zeroed for the loader). |
| Kernel image used for offset truth | `k40_vmlinux.elf` extracted from the device `boot.img` (same build as the running kernel). |

Important caveat: a `vmlinux.btf` extracted elsewhere was found **not** to
match this device (it contained 6.x fields such as `uclamp`/`user_cpus_ptr`).
Never use it for 4.19 offsets. The authoritative sources are disassembly of
the device `vmlinux.elf`, the device `/proc/config.gz`, and the offset test
module in `ksu/offtest/`.

---

## 2. `absloader` — loading a module with unresolved symbols

The module references a large number of kernel symbols that are not exported
(`undef=224 exported=165 patched=59 missing=0` for the final build). Normal
`init_module` would fail with unknown-symbol errors, so the module is loaded
by `payload/ksu/absloader` (`loader.c`, a freestanding aarch64 program, no
libc, static, built with `clang -O2 -nostdlib -Wl,-e,_start`).

How it works:

1. Reads `/proc/kallsyms` (needs `kptr_restrict=0`) into a hash map.
2. Maps the `.ko` file, parses the ELF64 section headers, finds `SHT_SYMTAB`
   and its linked string table.
3. For each symbol with `st_shndx == SHN_UNDEF`:
   - if `__ksymtab_<name>` or `__ksymtab_gpl_<name>` exists in kallsyms, leave
     it alone (the kernel resolves exported symbols itself);
   - otherwise look up `<name>` in kallsyms and rewrite the symbol entry's
     value to the runtime address and `st_shndx` to `SHN_ABS` (`0xfff1`).
4. If any symbol is missing, abort (exit code 4). `--dry` prints the patched
   addresses and stops without loading.
5. Calls `init_module(105)` with the (now self-contained) module image, and
   passes any remaining argument (e.g. `k40_skip=2`) as the module parameter
   string.
6. Appends `loader: calling init_module` / `loader: init_module returned 0`
   (or `failed`) to `/data/local/tmp/ksu-init.log`.

Example:

```
# kallsyms: 165422 syms
# undef=224 exported=165 patched=59 missing=0
# init_module -> 0
# loader: init_module returned 0
```

Usage:

```sh
absloader <module.ko> [--dry] [module_param_string]
absloader kernelsu.ko k40_skip=2
```

The module's `vermagic` must match the running kernel; check with
`strings kernelsu.ko | grep vermagic`.

---

## 3. Why the module is loaded with `k40_skip=2`

`k40_skip` is a module parameter (`module_param(k40_skip, int, 0)`) added to
the K40 build. It is a bit mask where a set bit **skips** an init step. The
value used in production is **2** (only bit 1), meaning every KernelSU
feature is enabled, with one exception.

### The `setenforce(true)` trap

At the end of `kernelsu_lkm_init()` the upstream code does:

```c
if (k40_skip & 2)
    return 0;
if (!!getenforce())
    return 0;
setenforce(true);
```

credpunch puts SELinux into permissive mode with an unaligned write that
clears `selinux_state.enforcing` (offset +1) to 0, but in doing so it also
writes garbage over adjacent bytes (`checkreqprot`, `initialized`,
`policycap[]`). If KernelSU then writes `enforcing = 1` and SELinux starts
enforcing with that corrupted policy state, the whole system **hard-locks**
within seconds: the heartbeat module stops, and the PMIC watchdog resets the
device.

This cost several boots to find: earlier attempts used masks that accidentally
always had bit 1 set to 0 (`17`, `225`, `8181`, `16373`, `67108853`,
`134217717`, `268435445`), so the last two lines always executed. With
`k40_skip=2` the device stays online and stable (verified 1000+ seconds in
early tests, and 300+ s in the final run).

**`k40_skip=2` is the tested, working configuration.** Keeping SELinux
permissive while the module loads is what `k40_skip=2` does; it does not mean
the device has to stay permissive.

### Switching to enforcing: `k40fix.ko` (verified 2026-12-20)

The real reason enforcing failed is the corrupted `selinux_state` cache, not
enforcing itself. credpunch's GL_PERM write is an 8-byte pointer
(`base + 0x3b05000`) written unaligned at `selinux_state + 1` (and a second
write at `+8`), so the bytes become:

| offset | field | dirty value | correct value |
|---|---|---|---|
| +1 | `enforcing` | 0x00 | 0 while permissive |
| +2 | `checkreqprot` | 0x50 = 80 | 0 |
| +3 | `initialized` | 0x80 | 1 |
| +4..+9 | `policycap[0..5]` | 139,152,255,255,1,80 | 1,1,1,0,0,1 (mask `0x27`) |
| +0xa | `android_netlink_route` | 248 | 1 (from policydb) |
| +0xb | `android_netlink_getneigh` | 139 | 1 (from policydb) |

The killer is `policycap[3]` = `ALWAYSNETWORK` (should be 0). With it set,
`selinux_secmark_enabled()` / `selinux_peerlbl_enabled()` are always true, and
the moment `enforcing` becomes 1 every packet is checked against SECMARK/peer
labels, denied and dropped: Wi-Fi/adb die instantly, which looked like a
kernel hang. `policycap[4]` (`CGROUPSECLABEL`) and `checkreqprot` are also
wrong.

`ksu/k40fix/k40fix.c` is a ~50-line module that reproduces the kernel's own
`security_load_policycaps()` (device offsets confirmed from the
`security_load_policycaps` disassembly: `policycap[i]` at `state+4+i`,
`android_netlink_route/getneigh` at `state+0xa/+0xb`, `policydb.policycaps`
ebitmap at `ss+0x1c0`):

1. `policycap[i] = ebitmap_get_bit(&ss->policydb.policycaps, i)` for i in 0..5
2. `android_netlink_route/getneigh` from the `policydb` ints
3. `checkreqprot = 0`, `initialized = 1`

It does **not** touch `enforcing`. Loaded with `absloader k40fix.ko`, then
`echo 1 > /sys/fs/selinux/enforce` (the normal `sel_write_enforce` path, which
also calls `avc_ss_reset` and updates the status page). Result: `getenforce`
returns `Enforcing`, the Manager UI shows 「SELinux 状态：强制执行」, the
framework (`zygote`, `surfaceflinger`, `netd`) keeps running, ping/adb stay
up, and the only AVC denials are the heartbeat module's write to its log file
(kernel domain → shell_data_file, expected). `k40fix.ko` is 40,224 bytes, md5
`3f1d543d2b0972339b7f07563be89a08`.

Order of operations: `k40-stage.sh` (permisive) → `kernelsu.ko k40_skip=2` →
`k40fix.ko` → `echo 1 > /sys/fs/selinux/enforce`. After the switch, the
credpunch `rootshell` channel no longer works (shell domain cannot connect to
`rksh.sock` under enforcing), so root access is through KernelSU from then on.

---

## 4. Module changes

Source: `ksu/ksu_k40_safe/` (unity build: `ksu.c` includes everything). Based
on the Najip/xxKSU kernel source (GPL-2.0, see `ksu/ksu_k40_safe/LICENSE`).

Modified files relative to the xxKSU kernel tree:

```
ksu.c
hook/lsm_hooks_list.c
hook/setuid_hook.c
hook/syscall_table_hook_arm64.c
policy/app_profile.c
supercall/supercall.c
supercall/dispatch.c
feature/selinux_hide.c
feature/selinux_hide.h
feature/selinux_hide_arm64.c
feature/sucompat.c
manager/throne_tracker.c
setup.sh
```

### 4.1 `k40_skip` gating and `k40_mark()` checkpoints

`ksu.c` defines `k40_mark(const char *s)`, which opens
`/data/local/tmp/ksu-init.log` with `filp_open(..., O_WRONLY|O_CREAT|O_APPEND, 0644)`
and appends a line with `kernel_write`. Every init stage is bracketed by a
`k40_mark("KSU-INIT: ...")` / `k40_mark("KSU-LKM: ...")` line, and each stage
is wrapped in `if (!(k40_skip & BIT)) { ... }`.

Caveat: `filp_open` runs with the **caller's credentials**. The log file is
root-owned 0644, so marks written from a non-root process (for example the
Manager app, uid 10241) fail with `-EACCES` even with SELinux permissive.
Therefore, absence of a `HOOK:` mark in the log does **not** prove that a hook
did not run. This misled one debugging round; struct offsets are the only
trustworthy way to check.

### 4.2 Complete `k40_skip` bit table

Bit numbers are 0-based; "value" is the mask value to set.

| Bit | Value | Skips |
|---:|---:|---|
| 0 | 1 | `ksu_preinit_init` kthread |
| **1** | **2** | **`setenforce(true)` at end of init (the critical one)** |
| 2 | 4 | `ksu_throne_tracker_init` |
| 3 | 8 | (unused in this build) |
| 4 | 16 | `ksu_syscall_table_hook_init` (all syscall hooks) |
| 5 | 32 | ksud syscall hooks (`prctl`/`seccomp`/`reboot`/`newfstat`/`read`) and the `unhook` restore kthread |
| 6 | 64 | `ksu_adb_root_execve` (in sucompat) |
| 7 | 128 | `ksu_preinit_execve` (in sucompat) |
| 8 | 256 | `ksu_selinux_hide_init` |
| 9 | 512 | `ksu_lsm_hook_init` (LSM slot hooks) |
| 10 | 1024 | `ksu_file_wrapper_init` |
| 11 | 2048 | `ksu_ksud_init` |
| 12 | 4096 | `ksu_feature_apply_forced` |
| 13 | 8192 | `apply_kernelsu_rules` (SELinux policy patch) |
| 14 | 16384 | `ksu_kernel_umount_init` |
| 15 | 32768 | `ksu_sulog_init` |
| 16 | 65536 | `ksu_adb_root_init` |
| 17 | 131072 | `ksu_supercalls_init` |
| 18 | 262144 | `ksu_feature_init` |
| 19 | 524288 | `ksu_sucompat_init` |
| 20 | 1048576 | `ksu_preinit_init` |
| 21 | 2097152 | `ksu_shell_su_adb_only_init` |
| 22 | 4194304 | `ksu_allowlist_init` |
| 23 | 8388608 | `cache_sid` / `setup_ksu_cred` / `escape_to_root_forced` |
| 24 | 16777216 | `track_throne` / `on_post_fs_data` / `on_boot_completed` |
| 25 | 33554432 | `stop_init_rc_hook` |
| 26 | 67108864 | `kobject_del(&THIS_MODULE->mkobj.kobj)` |
| 27 | 134217728 | `ksu_module_blacklist_init` |
| 28 | 268435456 | prctl/seccomp interception hooks for the Manager uid |

### 4.3 LSM hooks

`ksu.c` defines `CONFIG_KSU_LSM_SECURITY_HOOKS 1` (line 9) for the LKM build.
At init, `ksu_lsm_hook_init()` patches slots in `security_hook_heads`:

- `task_fix_setuid` → `ksu_task_fix_setuid`
- `inode_rename`, `setprocattr`, `inode_setxattr` → selinux/ksu handlers

`ksu_hack_lsm_slot()` validates the symbol name of the currently installed hook
with `sprint_symbol_no_offset()` (matching substrings like `cap_task_fix_setuid`
or `selinux_*`) before writing a new slot pointer; if the direct symbol lookup
fails, `ksu_bruteforce_lsm_slot()` scans `security_hook_heads` and matches by
symbol name. All four hooks installed successfully on the device (see dmesg
`LSM: 0x... found at ... slot, name: capability/selinux` lines and the
`LSM: task_fix_setuid first call` mark).

The `task_fix_setuid` hook is what gives the Manager its driver fd:

- old uid 0 → new uid is the Manager uid (10241, crowned at init):
  `ksu_install_fd()` installs an `anon_inode:[ksu_driver]` fd, then
  `disable_seccomp()` runs; the task gets `TIF_KSU_MANAGED`.
- old uid 0 → new uid is in the allowlist: `disable_seccomp()` only.
- sequence in `ksu-init.log`: `LSM: task_fix_setuid first call` →
  `SETUID: manager -> install fd` → `FD: anon fd installed` →
  `SETUID: install fd done` → `SETUID: before disable_seccomp` →
  `SECCOMP: disable enter` → `SECCOMP: got siglock` → `SECCOMP: disabled ok` →
  `SETUID: after disable_seccomp`.

### 4.4 `disable_seccomp()` and the syscall hooks

`disable_seccomp()` (in `policy/app_profile.c`, inlined into the setuid hook)
takes `current->sighand->siglock`, sets `current->seccomp.mode = 0`, does
`smp_mb()`, clears `TIF_SECCOMP` (bit 11; on arm64 `thread_info.flags` sits at
offset 0 of `task_struct`), and unlocks.

On Android 13, zygote later re-installs the seccomp filter with
`prctl(PR_SET_SECCOMP)` / `seccomp(SECCOMP_SET_MODE_FILTER)`. To prevent this,
the syscall-table hooks added for the K40 build intercept:

- `__arm64_sys_prctl` (#167): if `option == 22` (`PR_SET_SECCOMP`) and
  `is_uid_manager(current_uid().val)`, return 0 without calling the original.
- `__arm64_sys_seccomp` (#277): if `op == 1` (`SECCOMP_SET_MODE_FILTER`) and
  `is_uid_manager(current_uid().val)`, return 0.

Both are gated by bit 28 (`268435456`), and both are active with
`k40_skip=2`.

Syscall table hooks (`CONFIG_KSU_TAMPER_SYSCALL_TABLE`) on the native table:

| nr | syscall | purpose |
|---:|---|---|
| 221 | `execve` | sucompat, ksud integration |
| 281 | `execveat` | sucompat |
| 48 | `faccessat` | hide `/system/bin/su` probe |
| 79 | `newfstatat` | same |
| 167 | `prctl` | skip seccomp re-install for Manager |
| 277 | `seccomp` | skip seccomp re-install for Manager |
| 142 | `reboot` | `ksu_handle_sys_reboot` — magic fd handoff |
| 80 | `newfstat` | sucompat (restored by the unhook kthread once the read hook is off) |
| 63 | `read` | sucompat (restored likewise) |

Arm32 compat equivalents (execve #11, execveat #387, faccessat #334,
fstatat64 #327, reboot #88, fstat64 #197, read #3) are also hooked.

### 4.5 Driver fd handoff via `reboot()`

Manager's child process (`libksud.so`) calls

```c
syscall(142 /* reboot */, 0xDEADBEEF, 0xCAFEBABE, 0, &fd);
```

`hook_aarch64_reboot()` calls `ksu_handle_sys_reboot(magic1, magic2, cmd, &regs->regs[3])`,
which recognises the two magic values, calls `ksu_install_fd()` and copies
the resulting fd number back to userspace. dmesg shows:

```
KernelSU: sys_reboot: magic: 0xdeadbeef id: 0xcafebabe pid: 9136 comm: libksud.so
KernelSU: ksu fd installed: 5 for pid 9136
KernelSU: [9136] install ksu fd: 5
```

Before the seccomp problem was fixed this call was blocked by the
untrusted_app seccomp filter (`KernelSU driver install syscall was blocked by
seccomp`). With `disable_seccomp()` working and the prctl/seccomp hooks
skipping re-installation, both the Manager main process and its ksud children
obtain the fd.

---

## 5. Struct offset tables (device truth)

All offsets were verified two ways: (1) an `offsetof()` test module,
`ksu/offtest/off.c`, compiled against the patched munch tree with the device
`.config` and loaded on the phone; (2) disassembly of the device
`k40_vmlinux.elf` (for example `__arm64_sys_getuid` loads
`ldr x8, [sp_el0, #2024]`; `__lock_task_sighand` loads `[x20, #2088]`;
`__secure_computing` loads `[x8, #2192]`; `__set_task_comm` uses comm offset
`0x7f0`; `__arm64_sys_getppid` loads parent at `#1608`).

### 5.1 `task_struct` (size 0xf00)

| Field | Device (correct) | Old CAF-14700 build (wrong) |
|---|---:|---:|
| `cred` | **2024** (0x7e8) | 2016 (0x7e0) |
| `real_cred` | 2016 (0x7e0) | 2008 |
| `comm` | 0x7f0 (2032) | 0x7e8 |
| `fs` | 2056 | 2048 |
| `files` | 2064 | 2056 |
| `nsproxy` | 2072 | 2064 |
| `signal` | 2080 | 2072 |
| `sighand` | **2088** (0x828) | 2080 |
| `seccomp` | **2192** (0x890) | 2184 |
| `pid` | 1592 | 1584 |
| `tgid` | 1596 | 1588 |
| `mm` | 1416 | 1408 |
| `group_leader` | 1656 | 1648 |
| `flags` | 108 | 108 |
| `audit_context` | 2176 | 2168 |
| `parent` | 1616 | 1600 |
| `thread_pid` | 1696 | 1688 |
| `sizeof(task_struct)` | 0xf00 | 0xef8 |

Why the difference: the K40 HyperOS kernel is built from Xiaomi's
`munch-s-oss` 4.19.157 tree, which adds vendor fields in `task_struct`
(`top_app`, `inherit_top_app`, `critical_task`, `critical_rt_task` under
`CONFIG_PERF_CRITICAL_RT_TASK`, `sf_binder_task` under `CONFIG_SF_BINDER`,
plus `kperfevents_lock`/`kperfevents` under `CONFIG_KPERFCOUNTER`-style
options). The CAF tree lacks them, shifting everything after `cred` by 8
bytes.

The failure mode was silent: `disable_seccomp()` zeroed offset 2184 (the
`blocked` signal set) and used the value at 2080 as `sighand` (it is `signal`
in the real layout) to take a spinlock; the Manager process stayed
`Seccomp: 2`.

### 5.2 `cred` (size 168)

| Field | Offset |
|---|---:|
| `uid` | 4 |
| `cap_permitted` | 48 |
| `cap_effective` | 56 |
| `security` | 120 (0x78) |
| `user_ns` | 136 |

### 5.3 `seccomp`

| Field | Offset |
|---|---:|
| `mode` | 0 |
| `filter` | 8 |

### 5.4 `policydb` and `selinux_ss` / `selinux_state`

| Struct / field | Device | munch without the getneigh fix |
|---|---:|---:|
| `policydb.symtab` | 0x10 | 0x8 |
| `sizeof(struct policydb)` | 0x1f0 | 0x1e8 |
| `selinux_ss.policydb` | 0x8 | 0x8 |
| `selinux_ss.policy_rwlock` | **0x1f8** | 0x1f0 |
| `selinux_ss.latest_granting` | **0x200** | 0x1f8 |
| `selinux_state.disabled` | 0 | 0 |
| `selinux_state.enforcing` | 1 | 1 |
| `selinux_state.checkreqprot` | 2 | 2 |
| `selinux_state.initialized` | 3 | 3 |
| `selinux_state.avc` | 0x10 | 0x10 |
| `selinux_state.ss` | 0x18 | 0x18 |

The device kernel's `struct policydb` has `int android_netlink_getneigh;`
right after `android_netlink_route` (matching the CAF tree; the munch tree
lacks it), which adds 8 bytes of padding before the 8-byte-aligned `symtab`.
With the wrong size, `apply_kernelsu_rules()` computed the lock address as
`selinux_state.ss + 0x1f0` instead of `+0x1f8`, and spun forever in
`queued_write_lock_slowpath` (RCU stall, `init_module` never returned,
`/proc/modules` showed `kernelsu ... Loading`).

Disassembly evidence from the device:

- `security_load_policy`: `ldr x8, [x20, #24]` (= `state->ss`), then
  `add x0, x8, #0x1f8` before `_raw_write_lock_irq`, and `ldr w9, [x8, #512]`
  for `latest_granting`; `policydb_read` `memset`s `0x1f0` bytes and calls
  `symtab_init(&p->symtab[i])` starting at `p + 0x10`.
- `policydb_read` also reads `android_netlink_getneigh` from the policy
  config flags (CAF code path, absent in munch).

Fix applied to the munch tree (`build/munch-selinux-getneigh.patch`):

```diff
--- a/security/selinux/ss/policydb.h
+++ b/security/selinux/ss/policydb.h
@@ -239,6 +239,7 @@
 struct policydb {
 	int mls_enabled;
 	int android_netlink_route;
+	int android_netlink_getneigh;
--- a/security/selinux/include/security.h
+++ b/security/selinux/include/security.h
@@ -105,6 +105,7 @@
 	bool initialized;
 	bool policycap[__POLICYDB_CAPABILITY_MAX];
 	bool android_netlink_route;
+	bool android_netlink_getneigh;
 	struct selinux_avc *avc;
 	struct selinux_ss *ss;
```

Only the layout matters for the module (the KSU code does not use the
getneigh capability itself).

---

## 6. Manager version matching and app id

| Manager APK | UAPI | Outcome |
|---|---:|---|
| Official v3.3.1 (32680) | 5 | "Manager needs update" (kernel is UAPI 6) |
| Official v3.3.2 (32767) | 7 | "Kernel needs update" (kernel is UAPI 6) |
| Najip/xxKSU release 32762 (`KernelSU_v3.3.1-xx-20261207-42423a37`, build `32762-6`) | **6** | Works. Its APK signing certificate SHA-256 (`4359c171f32543394cbc23ef908c4bb94cad7c8087002ba164c8230948c21549`, size 0x363) is in the module's `is_manager_apk()` whitelist. |

The module is `KSU_VERSION=32733`, UAPI 6. At init, `throne_tracker` scans
for the Manager package and logs `Crowning manager: uid=10241`. The Manager
uid is cached from that point; reinstalling the Manager changes its appId
(observed 10240 → 10241), so after reinstall the module must re-run its init
(reboot) to crown the new uid.

`ksud debug info` on the device:

```
version: 32733
flags: 0x5
uapi_version: 6
features: 0x7
lkm: true
bundled: false
late_load: true
runtime_mode: late-load
pr_build: false
```

---

## 7. Build procedure

The build host is a Linux x86_64 machine with `clang-10` (Android clang
r377782d, 10.0.6) and `aarch64-linux-gnu-ld`; an equivalent toolchain is fine
as long as the vermagic matches. Scripts referenced below live in `build/`.

### 7.1 Get the kernel source tree

Use Xiaomi's `munch-s-oss` branch (4.19.157):

```
https://github.com/MiCode/Xiaomi_Kernel_OpenSource (branch munch-s-oss)
```

(`alioth-r-oss` is 4.19.113 and does not match; `caf-14700` from CodeLinaro
`msm-4.19` has the wrong `task_struct` layout.)

### 7.2 Apply the munch SELinux patch

```sh
cd munch-s-oss
patch -p1 < /path/to/k40-kernelsu-repo/build/munch-selinux-getneigh.patch
```

### 7.3 Configure and prepare

```sh
# extract the device config (from the phone)
adb shell 'cat /proc/config.gz' | gzip -dc > munch_out/.config

# set the release string to the device's, and disable auto localversion
sed -i 's/^CONFIG_LOCALVERSION=.*/CONFIG_LOCALVERSION="-perf-g92c089fc2d37"/' munch_out/.config
sed -i 's/^CONFIG_LOCALVERSION_AUTO=.*/# CONFIG_LOCALVERSION_AUTO is not set/' munch_out/.config

export PATH=/path/to/clang-r377782d/bin:$PATH
make -C munch-s-oss O=$PWD/munch_out ARCH=arm64 \
     CC=clang-10 CLANG_TRIPLE=aarch64-linux-gnu- \
     CROSS_COMPILE=aarch64-linux-gnu- LD=aarch64-linux-gnu-ld \
     olddefconfig
make -C munch-s-oss O=$PWD/munch_out ARCH=arm64 \
     CC=clang-10 CLANG_TRIPLE=aarch64-linux-gnu- \
     CROSS_COMPILE=aarch64-linux-gnu- LD=aarch64-linux-gnu-ld \
     modules_prepare
```

Two generated headers are not produced by `modules_prepare` and must be
created by hand (the kernel's own scripts produce them during a full build):

1. `munch_out/include/generated/compile.h` — e.g.

   ```c
   /* This file is auto generated, version 1 */
   /* SMP PREEMPT */
   #define UTS_MACHINE "aarch64"
   #define UTS_VERSION "#1 SMP PREEMPT Wed Oct 29 11:41:46 UTC 2025"
   #define LINUX_COMPILE_BY "builder"
   #define LINUX_COMPILE_HOST "pangu-build-component-vendor-727090-8pdx4-w2b4x-lb74b"
   #define LINUX_COMPILER "Android (6364210 based on r377782d) clang version 10.0.6 ..."
   ```

2. `munch_out/security/selinux/{flask.h,av_permissions.h}` — generate with
   `scripts/selinux/genheaders/genheaders` (build it with host gcc; it reads
   `security/selinux/include/classmap.h`):

   ```sh
   gcc -I munch-s-oss/security/selinux/include -I munch-s-oss/security/selinux/ss \
       -o munch_out/scripts/selinux/genheaders/genheaders \
       munch-s-oss/scripts/selinux/genheaders/genheaders.c
   ./munch_out/scripts/selinux/genheaders/genheaders \
       munch_out/security/selinux/flask.h munch_out/security/selinux/av_permissions.h
   ```

### 7.4 Build the module

```sh
make -j$(nproc) -C munch-s-oss O=$PWD/munch_out M=$PWD/ksu/ksu_k40_safe \
     ARCH=arm64 CC=clang-10 CLANG_TRIPLE=aarch64-linux-gnu- \
     CROSS_COMPILE=aarch64-linux-gnu- LD=aarch64-linux-gnu-ld \
     CONFIG_KSU=m modules
```

Relevant compile-time flags come from the source itself (`ksu.c`):
`CONFIG_KSU_LSM_SECURITY_HOOKS 1`, `CONFIG_KSU_TAMPER_SYSCALL_TABLE 1`,
`CONFIG_KSU_FEATURE_ADBROOT 1`, `CONFIG_KSU_THRONE_TRACKER_ALWAYS_THREADED 1`.
`KSU_VERSION=32733`, the manager package name `me.weishu.kernelsu` and the
expected signature hash `c371061b…d2d6` are set in `ksu/ksu_k40_safe/Makefile`.

Verify the build:

```sh
strings kernelsu.ko | grep vermagic
# vermagic=4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64

# confirm the critical offsets in the disassembly
aarch64-linux-gnu-objdump -d kernelsu.ko | grep -E '#2024|#2088|#2192|#0x1f8|#512'
```

Expected final artifact: `kernelsu.ko`, 369,008 bytes, md5
`1b3e4a92144bec5dafcb08815c80e482`.

### 7.5 Build `absloader`

`payload/ksu/loader.c` is the freestanding loader source. Build statically:

```sh
clang -O2 -nostdlib -static -Wl,-e,_start loader.c -o absloader
```

(also works with `aarch64-linux-gnu-gcc -O2 -nostdlib -static`). The tested
build forwards a non-`--dry` argument to `init_module` as the module
parameter string (`args` passed as the 3rd argument), and writes
`loader: calling init_module` / `loader: init_module returned 0|failed` marks
into `/data/local/tmp/ksu-init.log`. The tested `absloader` is 6832 bytes,
md5 `f9a5024dbc804d0d7c94b017e6ec9a71`; `loader.c` md5
`d059b466a8dd68ae5fa331af304d1d6f` — make sure the binary in `payload/ksu/`
matches this source, otherwise `k40_skip=2` is never passed.

### 7.6 Offset verification module

`ksu/offtest/off.c` is a tiny module (`ksu/offtest/Makefile`) that exports
`offsetof()` values for `task_struct`, `cred`, `seccomp`, `policydb`,
`selinux_ss`, `selinux_state`. Build it with the same tree and compare the
`.data` values with the device disassembly. `ksu/hello/hello.c` is a minimal
module used to validate the loader path and `struct module` layout;
`ksu/k40beat/beat.c` is the heartbeat module.

---

## 8. Verification evidence

Successful run (2026-12-20, after reboot; wireless adb):

- `k40-stage.sh`: `[stage] after 7s: enfor=0 ready=1 rksh=sock`,
  `/sys/fs/selinux/enforce` = `0`, root shell uid=0.
- `absloader k40beat2.ko`: `undef=19 exported=19 patched=0 missing=0`,
  `init_module -> 0`; `k40beat 16384 0 - Live`, heartbeat lines advancing.
- `absloader kernelsu.ko k40_skip=2`: `undef=224 exported=165 patched=59 missing=0`,
  `init_module -> 0`; `/proc/modules`: `kernelsu 176128 1 - Live`.
- `ksu-init.log` ends with the full init chain:

```
KSU-INIT: ksu_lsm_hook_init
KSU-LKM: stop_init_rc_hook
KSU-LKM: apply_kernelsu_rules
KSU-LKM: cache_sid
KSU-LKM: setup_ksu_cred
KSU-LKM: escape_to_root_forced
KSU-LKM: track_throne
KSU-LKM: on_post_fs_data
KSU-LKM: on_boot_completed
KSU-LKM: ksu_feature_apply_forced
loader: init_module returned 0
```

- dmesg: `KernelSU: Crowning manager: uid=10241`; on Manager launch:
  `SECCOMP: disabled ok` (from the LSM setuid hook mark),
  `KernelSU: ksu fd installed: 64 for pid 0`.
- Manager process after launch: `Uid: 10241`, `Seccomp: 0`, fd 64 →
  `anon_inode:[ksu_driver]`.
- ksud children: `KernelSU: sys_reboot: magic: 0xdeadbeef id: 0xcafebabe pid: 9136 comm: libksud.so` →
  `KernelSU: ksu fd installed: 5 for pid 9136`; no more
  `blocked by seccomp` in logcat.
- Manager UI (xxKSU 32762): 「工作中 🍉」「越狱模式」「版本：32733-6」
  「宽容模式」「Seccomp 状态：未启用」; no 「获取 Root 失败」.
- `ksud debug info`: version 32733, flags 0x5, uapi_version 6, lkm true,
  late_load true, runtime_mode late-load.
- Stability: uptime 300+ s after load with heartbeat running, no oops and no
  RCU stall in dmesg; SELinux remained permissive (`enforce=0`).

---

## 9. Known limitations

- **Temporary root only.** A reboot clears the module and the SELinux state.
  Re-run `k40-stage.sh` and the two `absloader` commands after every boot.
- **SELinux**: the module is loaded with `k40_skip=2` to skip `setenforce(true)`.
  To switch to enforcing afterwards, load `k40fix.ko` first (repairs the
  credpunch-corrupted `selinux_state` fields), then
  `echo 1 > /sys/fs/selinux/enforce`. Verified working on device (see §3).
  Never write `enforce=1` with the dirty state: `policycap[3]` (ALWAYSNETWORK)
  is set there and drops all network packets.
- **`/system/bin/su` does not exist in the init/Shizuku namespaces.** The shell
  uid 2000 only gets su through sucompat after being granted in the Manager's
  Superuser page (or with `allow_shell`). An allowlisted app sees a per-namespace
  `/system/bin/su` (320,368 B, `root:shell 0755`) in its own mount namespace and
  `su -c id` → `uid=0(root)`, context `u:r:ksu:s0` (sucompat + `su_mount_ns`);
  `adb shell` still reports `su: inaccessible or not found`.
- **No unload.** `kernelsu_lkm_exit()` is `__builtin_trap()`, and the module
  is also removed from sysfs (`kobject_del`) and added to the module
  blacklist, so `rmmod` is not possible; changing the module requires a
  reboot.
- **`selinux_hide` branch patches are best-effort.** Several
  `arm64_branch_patch` sites fall outside the reachable 128 MB range or lack a
  code cave (log: `arm64_branch_patch: ... out of range!`,
  `create_landing_pad_kernel: no sizeable code cave found!`,
  `hook_site: ... ret: -34`). These are non-fatal; the hooks that matter
  (LSM slots, syscall table) are installed directly.
- **`k40_mark()` credential limitation**: checkpoints written from non-root
  processes (the Manager) cannot open the root-owned log file; do not use
  missing marks as evidence that a hook did not fire.
- **Do not use `vmlinux.btf` from other devices** for offsets; always verify
  against the device `vmlinux.elf` and the `offtest` module.
- **Toolchain**: the module was built with clang-10 (`clang-r377782d`,
  10.0.6). Other compiler versions may change the vermagic or code layout;
  re-verify vermagic and the offsets above if you rebuild with a different
  toolchain.
