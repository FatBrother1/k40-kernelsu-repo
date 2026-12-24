# Redmi K40 (alioth) — credpunch + KernelSU LKM adaptation

Temporary root and a working **KernelSU LKM** on the **Redmi K40 / POCO F3 / Mi 11X (alioth)**
running **HyperOS OS1.0.10.0.TKHCNXM (Android 13)**, kernel
`4.19.157-perf-g92c089fc2d37` — using the **credpunch** exploit
(CVE-2026-43499, "GhostLock") followed by an adapted **xxKSU** KernelSU module
(version 32733, UAPI 6) loaded with a freestanding loader. The KernelSU Manager
reports the kernel as active and holds a live driver fd.

> ## ⚠️ Authorized testing only
>
> This repository is a research record. It **writes kernel memory**, turns
> SELinux permissive (and optionally enforcing after `k40fix.ko`), loads an **unsigned kernel module** and relies on a
> **temporary root that is lost on every reboot**. Mistakes can lock up the
> kernel, panic the device or force a watchdog reset. Use it only on devices
> you own or are explicitly authorized to test. No bootloader unlock, no
> flashing and no persistent modification is involved — nothing is installed
> to the boot image or any partition.

---

## Status (verified on device, 2026-12-20)

Target: Redmi K40 (alioth / M2012K11AC), Android 13, HyperOS
OS1.0.10.0.TKHCNXM, kernel `4.19.157-perf-g92c089fc2d37`
(`#1 SMP PREEMPT Wed Oct 29 11:41:46 UTC 2025`, clang 10.0.7 for Android NDK).
Root shell is uid 2000 (`u:r:shell:s0`) over wireless ADB; no reboot or flash
was performed by the exploit itself.

| Step | What was verified | Result |
|---|---|---|
| 1. credpunch (`k40-stage.sh`) | Runs from adb shell (uid 2000); finishes in **7 s** | **PASS** — `/sys/fs/selinux/enforce` = `0`, `/data/local/tmp/root-ready-alioth.txt` written, `rootshell -c 'id'` → `uid=0`, `CapEff=0x3fffffffff`, `getenforce` = `Permissive` |
| 2. Heartbeat module (`k40beat2.ko`) | Loaded with `absloader`; kernel writes `/data/local/tmp/k40beat.log` every 2 s | **PASS** — `init_module -> 0`, `k40beat ... Live`, sequence keeps increasing |
| 3. KernelSU LKM (`kernelsu-k40-munch.ko`, `k40_skip=2`) | `absloader kernelsu.ko k40_skip=2` | **PASS** — `loader: init_module returned 0`; `/proc/modules`: `kernelsu 176128 1 - Live`; init completes every stage: `apply_kernelsu_rules → cache_sid → setup_ksu_cred → escape_to_root_forced → track_throne → on_post_fs_data → on_boot_completed → ksu_feature_apply_forced` |
| 4. KernelSU Manager (xxKSU release 32762, `v3.3.1-xx-20261207-42423a37`, kernel-side `32733-6`) | Manager process after launch | **PASS** — Manager process has `Seccomp: 0`, fd 64 → `anon_inode:[ksu_driver]`; ksud child obtains the driver fd via `reboot(0xdeadbeef, 0xcafebabe)`; UI shows 「工作中 🍉 / 越狱模式 / 版本：32733-6」; `ksud debug info` → `version: 32733`, `uapi_version: 6`, `flags: 0x5`, `lkm: true`, `late_load: true` |
| 5. Stability | After load, 300+ s uptime, no oops / RCU stall, heartbeat continuous, SELinux stays permissive | **PASS** |
| 6. Enforcing mode (`k40fix.ko` → `echo 1 > /sys/fs/selinux/enforce`) | Repairs the credpunch-dirtied `selinux_state` fields, then switches SELinux to enforcing via the normal sysfs path | **PASS** — `k40fix: before: checkreqprot=80 initialized=248 policycap=139,152,255,255,1,80 …` → `after: checkreqprot=0 initialized=1 policycap_mask=0x27`; `getenforce` = `Enforcing`; Manager UI 「SELinux 状态：强制执行」; `zygote`/`surfaceflinger`/`netd`/`adbd` running, ping 0% loss, uptime keeps growing; only AVC denials are the heartbeat module writing its log (expected) |
| 7. Android app (k40-root v1.0.0, local mode on device) | 8-stage chain through on-device Shizuku (uid 2000), no IP/port; `k40ctl.sh` escalate/fix/enforce/manager | **PASS** (2026-12-21, after reboot) — credpunch → k40beat Live → kernelsu Live (`k40_skip=2`) → k40fix → Enforcing → Manager `pid=14391 Seccomp=0`; app shows SELinux 1, checkreqprot 0, Shizuku uid 2000 |

Notes:

- **`/system/bin/su` does not exist in the init / Shizuku namespaces.** KernelSU's
  sucompat intercepts `execve("/system/bin/su")` in the kernel, but the shell
  (uid 2000) is only allowed if it is granted in the Manager's Superuser page
  (or `allow_shell` is enabled). An **allowlisted app** (e.g. uid added in
  `/data/adb/ksu/.allowlist`) sees a per-namespace `/system/bin/su` (320,368 B,
  `root:shell 0755`) inside its own mount namespace and `su -c id` returns
  `uid=0(root)` with SELinux context `u:r:ksu:s0`; `adb shell` (uid 2000) still
  gets `su: inaccessible or not found`. This is sucompat + mount-namespace
  provisioning (`feature/sucompat.c`, `infra/su_mount_ns.c`), not a real su
  binary on disk. `ls /data/data` inside an app only shows two entries because
  of the app mount namespace, not because KernelSU hides data.
- The root is **temporary**: a reboot clears the module and the SELinux state.
  Re-run the steps below after every boot.
- The binaries extracted from the third-party RMOP Find X3 package
  (`credpunch`, `rootshell`, `rootshelld`) are **not redistributed** in this
  repository. `payload/k40/` holds the adaptation scripts and signature table
  (`run-alioth.sh`, `k40-stage.sh`, `k40.sig`); see `docs/报告-K40适配.md` §9–§10
  for how the binaries are obtained and patched
  (one two-instruction change in `credpunch`: `0x8e8` → `0x8d8`).

---

## Android app (`k40-root`) and releases

An Android app that automates the whole chain is in [`app-android/`](app-android/)
(package `com.fatbrother1.k40root`, v1.0.0, UI built with
[COUI](https://github.com/suqi8/coui) 2.3.0). It runs in **local mode** on the
K40 itself (through the on-device Shizuku, uid 2000 — no IP/port needed) or in
**host mode** from another phone (bundled adb over wireless debugging).
Verified on device 2026-12-21: all 8 stages pass (credpunch → k40beat →
kernelsu `k40_skip=2` → k40fix → Enforcing → Manager `Seccomp: 0`).

GitHub Releases carry the prebuilt artifacts:

- `k40-root-1.0.0.apk` — the app (signed with a research key; embeds the
  adapted payload so it works as a single install; the adbkey inside is a
  freshly generated placeholder, not the author's);
- `KernelSU_xxKSU_32762.apk` — the matching KernelSU Manager (Najip/xxKSU
  `v3.3.1-xx-20261207-42423a37`, UAPI 6, GPL-2.0);
- `kernelsu-k40-munch.ko`, `k40fix.ko`, `k40beat2.ko` — the tested module
  builds (same files as `payload/ksu/`).

## Repository layout

```
README.md                     this file
docs/
  报告-K40适配.md              full adaptation report (Chinese); §10.5–§10.11 is the LKM debug log
  RMOP-FindX3-32715-拆解报告.md  teardown of the original RMOP Find X3 package (Chinese)
  k40-lkm-adaptation.md       English deep-dive: offsets, hooks, build steps
  checksums-原始.txt           md5 of the original delivery bundle
app-android/                  Android app source (k40-root, COUI UI, local/host modes)
payload/
  k40/                        K40 adaptation scripts: run-alioth.sh, k40-stage.sh, k40.sig, k40ctl.sh
                              (the RMOP binaries credpunch/rootshell/rootshelld are not included;
                              see docs/报告-K40适配.md §9–§10)
  ksu/                        absloader + loader.c, k40beat2.ko, kernelsu-k40-munch.ko, k40fix.ko, k40-ksu.sh
  ksu2_unpack.py              RMOP KSU2 container verifier/decryptor (reference)
ksu/
  ksu_k40_safe/               modified xxKSU kernel source (the LKM that was built and tested)
  k40fix/                     selinux_state repair module source (enables clean enforcing mode)
  k40beat/                    heartbeat module source (beat.c)
  hello/                      minimal test module used to validate the loader path
  offtest/                    offsetof() test module used to verify struct layouts
build/                        build notes/scripts and the munch tree patch
loader/                       (if present) loader build helpers
```

---

## Quick start (after a reboot)

Everything below runs from an `adb shell` (wireless debugging) as uid 2000.
The files in `payload/` must be pushed to `/data/local/tmp/` first.

```sh
# 0. push the payload (from a host with adb).
#    credpunch, rootshell and rootshelld are the adapted RMOP binaries (not in this repo):
#    put them next to these files on the device as /data/local/tmp/{credpunch,rootshell,rootshelld}
adb push payload/k40/k40.sig payload/k40/run-alioth.sh payload/k40/k40-stage.sh \
         payload/ksu/absloader payload/ksu/k40beat2.ko payload/ksu/kernelsu-k40-munch.ko \
         /data/local/tmp/
adb push credpunch rootshell rootshelld /data/local/tmp/    # adapted RMOP binaries, see docs/报告-K40适配.md §9–§10
adb shell 'chmod 755 /data/local/tmp/credpunch /data/local/tmp/rootshell \
  /data/local/tmp/rootshelld /data/local/tmp/run-alioth.sh /data/local/tmp/k40-stage.sh \
  /data/local/tmp/absloader'
```

```sh
# 1. privilege escalation (temporary root, ~7 s)
sh /data/local/tmp/k40-stage.sh
# expect: enfor=0 ready=1 rksh=sock

# 2. heartbeat module (lets you tell whether the kernel is still alive)
/data/local/tmp/rootshell -c '/data/local/tmp/absloader /data/local/tmp/k40beat2.ko'

# 3. KernelSU LKM — note the mandatory k40_skip=2
/data/local/tmp/rootshell -c 'echo 0 > /proc/sys/kernel/kptr_restrict; \
  /data/local/tmp/absloader /data/local/tmp/kernelsu-k40-munch.ko k40_skip=2'
# expect: undef=224 exported=165 patched=59 missing=0
#         loader: init_module returned 0
grep '^kernelsu ' /proc/modules    # expect: kernelsu 176128 1 - Live ...

# 4. open the Manager (Najip/xxKSU release 32762, UAPI 6)
#    UI should show 工作中 🍉 / 越狱模式 / 版本：32733-6

# 5. (optional) switch SELinux to ENFORCING — requires the k40fix module first
/data/local/tmp/rootshell -c '/data/local/tmp/absloader /data/local/tmp/k40fix.ko'
#    expect: k40fix: before: ... checkreqprot=80 ... policycap ... (dirty bytes)
#            k40fix: after: checkreqprot=0 initialized=1 policycap_mask=0x27 ...
/data/local/tmp/rootshell -c 'echo 1 > /sys/fs/selinux/enforce'
getenforce    # expect: Enforcing
#    Manager UI then shows 「SELinux 状态：强制执行」; device stays online and stable.
```

- The module is loaded with `k40_skip=2`, which **skips `setenforce(true)`**.
  Without it the kernel locks up shortly after load (see below).
- **Enforcing mode**: after `k40fix.ko` repairs the `selinux_state` bytes that
  credpunch's unaligned write corrupted (`checkreqprot`, `policycap[]`,
  `android_netlink_*`, `initialized`), `echo 1 > /sys/fs/selinux/enforce`
  switches to enforcing cleanly (verified 2026-12-20: `getenforce` = Enforcing,
  Manager UI 「强制执行」, framework/netd/surfaceflinger running, device online).
  `k40fix.ko` must be loaded *after* `kernelsu.ko` (or at least after credpunch
  dirtied the state) and *before* writing `enforce`. Without it, enforcing with
  the dirty `policycap[3]` (always_check_network) drops all network traffic.
- `kernelsu-k40-munch.ko` in `payload/ksu/` is the exact tested build
  (369,008 bytes, md5 `1b3e4a92144bec5dafcb08815c80e482`); the device copy was
  `/data/local/tmp/kernelsu.ko`.
- `kptr_restrict` must be `0` so that `absloader` can read `/proc/kallsyms`.
- `k40-ksu.sh load|status|pstore` is a small wrapper around the same steps.

---

## What went wrong, and how it was fixed

Getting the Manager to report "root" took three boots. The two failures are
worth knowing because both are **silent struct-layout mismatches** that no
compiler warns about.

### 1. Wrong kernel source tree: `task_struct` was 8 bytes short

The first modules were compiled against the Qualcomm **CAF** `msm-4.19.157`
tree (`caf-14700`). The K40 HyperOS kernel is built from Xiaomi's
`munch-s-oss` 4.19.157 tree, which carries vendor fields in `task_struct`
(`top_app`, `inherit_top_app`, `critical_task`, `critical_rt_task`,
`sf_binder_task`, …). Every offset from `cred` onward was shifted by **8
bytes** in the CAF build:

| Field | CAF build (wrong) | K40 actual (`k40_vmlinux.elf` disassembly) |
|---|---|---|
| `task->cred` | 2016 | **2024** |
| `task->sighand` | 2080 | **2088** |
| `task->seccomp.mode` | 2184 | **2192** |
| `task->parent` | 1600 | **1608** |

Consequences: `disable_seccomp()` zeroed the wrong offset (the `blocked`
signal set) and took a spinlock at a `cred` pointer, so the Manager process
stayed `Seccomp: 2` forever and ksud kept logging
`KernelSU driver install syscall was blocked by seccomp`.

**Fix:** compile against the Xiaomi `munch-s-oss` 4.19.157 source tree with
the device's own `/proc/config.gz` as `.config`. All offsets were then
cross-checked against the device `vmlinux` disassembly and an `offsetof()`
test module (`ksu/offtest/`).

### 2. Missing `policydb.android_netlink_getneigh`: init spun on a wrong lock

Even with the right `task_struct`, `init_module` never returned: the module
sat in `Loading` while the loader thread spun. The RCU stall trace pointed at
`apply_kernelsu_rules+0xb8 → _raw_write_lock → queued_write_lock_slowpath`.

The HyperOS kernel's `struct policydb` has one extra field compared with the
munch source tree: `int android_netlink_getneigh` (present in CAF, absent in
munch). That makes `sizeof(struct policydb)` **0x1f0** on the device but
**0x1e8** in a stock munch build, so `selinux_ss.policy_rwlock` is at
`ss+0x1f8` on the device but was computed as `ss+0x1f0` — the module locked
memory that is not the rwlock and spun forever.

**Fix:** add back `int android_netlink_getneigh;` to
`security/selinux/ss/policydb.h` and `bool android_netlink_getneigh;` to
`security/selinux/include/security.h` in the munch tree
(`build/munch-selinux-getneigh.patch`), rebuild. After that, `policy_rwlock`
= `ss+0x1f8`, `latest_granting` = `ss+0x200`, `policydb` = `ss+0x8`, matching
the device, and `init_module` returns 0 with the module `Live`.

---

## KernelSU LKM changes at a glance

Source: `ksu/ksu_k40_safe/` (based on the Najip/xxKSU kernel tree, GPL-2.0).
Full list, hook details and the complete bit table are in
[`docs/k40-lkm-adaptation.md`](docs/k40-lkm-adaptation.md).

| Area | Change |
|---|---|
| `k40_skip` module parameter | Bit mask that gates every init step; `k40_skip=2` is the working configuration. **Bit 1 (value 2) skips `setenforce(true)`** — credpunch leaves `selinux_state` partially dirty (`policycap`/`checkreqprot`), so turning enforcement back on locks up the device. |
| Checkpoint log | `k40_mark()` appends to `/data/local/tmp/ksu-init.log` via `filp_open` + `kernel_write`. Note: it uses the caller's credentials, so writes from non-root processes (the Manager) fail with `-EACCES` even in permissive mode — absence of a mark does not prove a hook did not run. |
| LSM hooks enabled | `#define CONFIG_KSU_LSM_SECURITY_HOOKS 1` in `ksu.c`; hooks `task_fix_setuid`, `inode_rename`, `setprocattr`, `inode_setxattr` are installed after symbol-name verification (`ksu_hack_lsm_slot`). |
| Syscall table hooks | `CONFIG_KSU_TAMPER_SYSCALL_TABLE`: execve/execveat/faccessat/newfstatat/reboot/newfstat/read plus **`prctl` (#167)** and **`seccomp` (#277)**. For the Manager uid, `prctl(PR_SET_SECCOMP)` and `seccomp(SECCOMP_SET_MODE_FILTER)` are skipped (gated by bit 29) so zygote cannot re-install the seccomp filter after `disable_seccomp()`. |
| Manager fd + seccomp | `task_fix_setuid` → `ksu_handle_setresuid_cred()`: when uid 0 → Manager uid, `ksu_install_fd()` installs the `anon_inode:[ksu_driver]` fd and `disable_seccomp()` clears `seccomp.mode` and `TIF_SECCOMP`. |

`k40_skip` bits (all enabled when the bit is clear; `k40_skip=2` disables only
`setenforce(true)`):

| Bit | Value | Skips |
|---|---|---|
| 0 | 1 | preinit kthread |
| **1** | **2** | **`setenforce(true)` at the end of init (the critical one)** |
| 2 | 4 | `ksu_throne_tracker_init` |
| 4 | 16 | `ksu_syscall_table_hook_init` |
| 5 | 32 | ksud syscall hooks + unhook kthread |
| 6 | 64 | `ksu_adb_root_execve` |
| 7 | 128 | `ksu_preinit_execve` |
| 8 | 256 | `ksu_selinux_hide_init` |
| 9 | 512 | `ksu_lsm_hook_init` |
| 10 | 1024 | `ksu_file_wrapper_init` |
| 11 | 2048 | `ksu_ksud_init` |
| 12 | 4096 | `ksu_feature_apply_forced` |
| 13 | 8192 | `apply_kernelsu_rules` |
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
| 26 | 67108864 | `kobject_del(&THIS_MODULE…)` |
| 27 | 134217728 | `ksu_module_blacklist_init` |
| 28 | 268435456 | prctl/seccomp interception hooks for the Manager |

---

## Manager version matching

| Manager APK | UAPI | Result |
|---|---|---|
| Official v3.3.1 (32680) | 5 | "Manager needs update" (kernel is UAPI 6) |
| Official v3.3.2 (32767) | 7 | "Kernel needs update" (kernel is UAPI 6) |
| **xxKSU release 32762** (`v3.3.1-xx-20261207-42423a37`) | **6** | **Works**; its signing certificate hash is in the module's `is_manager_apk()` whitelist |

The Manager app id is claimed at init (`Crowning manager: uid=10241`).
Reinstalling the Manager changes its uid, so reinstall requires a reboot (or
re-running the module init) before the Manager is recognized again.

---

## Further reading

- `docs/k40-lkm-adaptation.md` — English deep-dive: loader, hooks, struct
  offset tables, build procedure, verification evidence, limitations.
- `docs/报告-K40适配.md` — Chinese full adaptation report. §9 is the live
  credpunch run; §10.1–§10.4 are the exploit-side derivations; **§10.5–§10.11
  are the complete LKM debugging log** (k40_skip gating, setenforce root cause,
  LSM hooks, Manager matching, the two struct-offset fixes and the successful
  run).
- `docs/RMOP-FindX3-32715-拆解报告.md` — teardown of the original RMOP Find X3
  package (CVE-2026-43499 root cause, KSU2 container, credpunch internals).
- `docs/适配材料清单与技术要求-AI.md` — **device-agnostic AI execution spec**
  (Chinese): materials checklist (D/K/P/S/A classes), Phase 0–9 process with
  hard gates G0–G9, DoD command table, 17 failure modes with root causes and
  fixes, compliance rules, and a K40 reference-instance appendix. Use this
  when adapting the chain to a different device/kernel.
- `build/` — build instructions and the `munch-selinux-getneigh.patch` patch
  for the Xiaomi munch tree.

## Credits and license

- **KernelSU** by tiann and contributors — GPL-2.0.
- **xxKSU** (Najip/xxKSU) — the downstream KernelSU fork whose kernel source
  and Manager release (32762) were used.
- **Xiaomi `munch-s-oss`** kernel source (MiCode/Xiaomi_Kernel_OpenSource) —
  the 4.19.157 tree used to build the module.
- The **RMOP Find X3** one-click root package — source of the credpunch
  exploit; not redistributed here.
- The exploit and all adaptations are for authorized security research only.

KernelSU-derived source in `ksu/ksu_k40_safe/` is licensed under **GPL-2.0**
(see `ksu/ksu_k40_safe/LICENSE`). Scripts and documentation in this repository
are likewise provided under GPL-2.0 unless noted otherwise.
