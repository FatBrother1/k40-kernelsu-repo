# Security policy

## Scope

This repository documents offensive-security research on one specific
device: the Redmi K40 / POCO F3 / Mi 11X (alioth) running HyperOS
OS1.0.10.0.TKHCNXM with kernel `4.19.157-perf-g92c089fc2d37`.

It contains:

- notes and scripts to adapt the RMOP `credpunch` temporary-root payload
  (CVE-2026-43499, "GhostLock") to the K40 kernel;
- a modified KernelSU LKM tree (based on Najip/xxKSU) and build recipe
  that reaches a working KernelSU Manager on this kernel;
- a freestanding module loader (`absloader`) that resolves non-exported
  symbols from `/proc/kallsyms`.

It is **not** a supported product, not a universal root tool, and it does
not contain an exploit for any other kernel release or device.

## Authorized use only

- Run it only on a device you own or are explicitly authorized in writing
  to test.
- credpunch writes kernel memory (`task->cred`/`real_cred`, `selinux_state`,
  `pi_blocked_on`).  A wrong address, offset or KASLR slide can panic the
  kernel or corrupt the device.  Have a backup and know how to hard-reboot.
- The root obtained this way is temporary: it is gone after a reboot.
  SELinux is left permissive with a dirty `selinux_state`; do not switch it
  back to enforcing on such a boot.
- Do not add persistence, do not target devices you do not own, and do not
  redistribute third-party binaries (the RMOP payload) beyond the research
  release APK attached here.
- The kernel module cannot be unloaded (`module_exit` is `__builtin_trap`)
  and a wrong module can lock the device; test changes with a heartbeat
  module (`ksu/k40beat`) and be ready to reboot.

## Reporting

This is personal research; no security response process is offered.
