# 红米 K40（alioth）4.19.157 非 GKI 适配 KernelSU 调研报告

- 日期：2026-12-20
- 目标设备：Redmi K40 / POCO F3 / Mi 11X（alioth），HyperOS OS1.0.10.0.TKHCNXM
- 内核：`4.19.157-perf-g92c089fc2d37`，vermagic：`4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64`
- 约束：本轮只做服务器离线研究；未连接/操作手机，未重启、未刷机、未运行 exploit，不依赖手机临时 root。
- 服务器工作目录：`构建机:/root/k40adapt/`（通过 `ssh <构建机>` 访问 GitHub）。本地报告路径：`研究目录/kernelsu_report.md`。

## 0. 结论速览（先结论）

1. **官方 KernelSU（tiann/KernelSU）不支持本机做非 GKI 内核集成或官方 LKM。**
   - 自 v1.0 起放弃非 GKI（issue #1705），最后支持版本是 v0.9.5；v3.x 的 LKM 只面向 GKI 2.0（5.10+），v3.0 起连 GKI boot 镜像也不再发布；v4.0 计划进一步删除旧内核/内核内置（built-in）兼容代码（issue #3394）。
   - 5ec1cff/KernelSU 是 DDK 作者的开发分支，其 `syscallhook`/`syscall2`/`inlinehook`/`bootimg` 等分支 Kconfig 均依赖 `CONFIG_KPROBES`，不是 4.19 非 GKI LKM 方案；DDK 本身也只提供 GKI KMI 模块构建。
   - `github.com/Backslashxx/KernelSU` 当前已 404（第三方镜像称 2026-11-24 删除）。其快照 `rsuntk/KernelSU`、`Najip/xxKSU`、`W-874/KernelSU-backslashxx` 里的 **xxKSU** 才是面向非 GKI/旧内核（3.x–7.x）的分支：Kconfig 不依赖 `CONFIG_KPROBES`，明确支持 `CONFIG_KSU=m` 的 ARM64 LKM，并要求 `KALLSYMS_ALL`。
   - KernelSU-Next `legacy` 分支另有 `KSU_SYSCALL_TABLE_HOOK`（注释明确写“用于 kprobes 不可用/损坏的非 GKI 内核，>=4.17 pt_regs ABI”），是 xxKSU 之外的第二候选；未在 alioth 上验证。
   - SukiSU-Nova、BakaSU（原 ReSukiSU）对 4.19 主要是“自己编内核 + built-in/manual hook”，不是给 stock 4.19.157 直接用的 LKM。

2. **本机 stock 内核配置已从 vmlinux 内嵌 IKCONFIG 离线核实**（服务器已有离线提取的 stock `vmlinux.elf`，内嵌版本串与题述 vermagic 完全一致）：
   - `CONFIG_MODVERSIONS=y`、`CONFIG_KALLSYMS=y`、`CONFIG_KALLSYMS_ALL=y`、`CONFIG_KALLSYMS_BASE_RELATIVE=y`
   - `# CONFIG_MODULE_SIG is not set`、`# CONFIG_MODULE_FORCE_LOAD is not set`、`CONFIG_MODULE_UNLOAD=y`
   - **`# CONFIG_KPROBES is not set`**（`CONFIG_HAVE_KPROBES=y`）
   - `CONFIG_SMP=y`、`CONFIG_PREEMPT=y`、`CONFIG_SECURITY_SELINUX=y`、`CONFIG_SECURITY_SELINUX_DEVELOP=y`、`CONFIG_SECCOMP=y`、`CONFIG_EXT4_FS=y`
   - `CONFIG_RANDOMIZE_BASE=y`、`CONFIG_RANDOMIZE_MODULE_REGION_FULL=y`、`CONFIG_ARM64_MODULE_PLTS=y`、`CONFIG_STRICT_KERNEL_RWX=y`、`CONFIG_LTO_NONE=y`、`CONFIG_CC_IS_CLANG=y`（clang 10.0.7 for Android NDK）
   - `CONFIG_IKCONFIG_PROC=y`、`CONFIG_IKHEADERS=y`

3. **核心障碍：stock 内核没有导出 KernelSU 需要的 `kallsyms_lookup_name` 等符号，且不能用 kprobe 技巧取地址。**
   - 从 stock vmlinux 符号表核实：`kallsyms_lookup_name`、`kallsyms_lookup`、`kallsyms_lookup_size_offset`、`kallsyms_on_each_symbol`、`security_hook_heads`、`security_add_hooks`、`selinux_state`、`_stext`、`_etext`、`sys_call_table`、`aarch64_insn_patch_text` 等**存在于 kallsyms，但不在 `__ksymtab_*`（未导出）**。
   - 导出的只有 `sprint_symbol`、`sprint_symbol_no_offset`、`module_layout`、`prepare_creds`/`override_creds`/`revert_creds`、`tracepoint_probe_register*` 等。
   - 因为 `CONFIG_KPROBES=n`，经典的“register_kprobe 查 kallsyms_lookup_name 地址”不可用；因为 `CONFIG_MODULE_FORCE_LOAD=n`，也不能强制忽略符号/版本不匹配。
   - 可行解法是 **KernelSU 用户态加载器**（上游 `userspace/ksuinit` / `ksud insmod`）：读取 `.ko` 的未定义符号，临时把 `/proc/sys/kernel/kptr_restrict` 设为 1（用完恢复），从 `/proc/kallsyms`（KASLR 后的运行时地址）批量查地址，把 ELF 符号表里的 `SHN_UNDEF` 改写为 `SHN_ABS + st_value=地址`，再调用 `init_module`；若内核报 vermagic 不匹配，还会从 `/dev/kmsg` 读出内核要求的 vermagic、改写 `.modinfo` 后重试一次。这就是本题所说的 `kallsyms_lookup_name`/`kln` 的实际落点；上游 tiann/xxKSU 源码里目前并**没有**名为 `kln=` 的模块参数，需要靠 ksuinit/ksud 绑定，或自行给模块加 `kln=0x...` 参数并改解析函数。

4. **本轮已在服务器离线编译出一个 4.19.157 的 `kernelsu.ko` 候选并完成静态校验：**
   - 源码：`rsuntk/KernelSU`（backslashxx xxKSU 快照）内核部分；内核树：CAF `msm-4.19` 4.19.157；配置：从 stock vmlinux 提取的精确配置；工具链：Android clang 10.0.6 + GNU aarch64 binutils。
   - 产物：`构建机:/root/k40adapt/ksu_test_mod/kernelsu.ko`（约 353 KB，sha256 `131f7a41a3cf67fc6fa716b862740bd957e920bb3cb63677dbc9726cbea55e75`）
   - `modinfo` 的 vermagic 为：`4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64`（与设备一致）
   - `__versions` 段存在且 size=0（无 Module.symvers 时 modpost 生成空表）；利用 4.19 模块加载器的行为：只要 `__versions` 段存在，`same_magic()` 会忽略 `UTS_RELEASE` 部分只比较 flags；`check_version()` 面对空表会打印一次 `no symbol version for ...` 警告并返回 1（接受），因此不需要 `MODULE_FORCE_LOAD`。
   - 223 个未定义符号中：164 个 stock 内核有导出，**59 个 stock 内核存在但未导出**，0 个缺失；用官方 `kernel/tools/check_symbol` 对比 stock `vmlinux.elf` 返回 0（通过）。
   - **但这是“离线可编译、结构上可装载”的候选，不是 100% 适配证明**：编译用的是 CAF 源树而非 Xiaomi 4.19.157 vendor 精确源码，未真机加载，未验证 SELinux/加载权限/运行时钩子。

5. **100% 适配边界**：离线能确认“vermagic/符号存在性/ELF 结构/加载契约/编译流程”；必须真机确认“模块能否成功 init_module、SELinux 是否放行、kptr_restrict 能否改写、/proc/kallsyms 地址是否可见、symbol binder 改写后重定位是否成功、vendor 结构体布局是否一致、branch-link/syscall-table 钩子在本机 clang 10 编译的内核上是否命中、SELinux 规则是否生效、su/manager 功能、挂载/umount、稳定性与不 panic、boot/OTA 风险”。离线无法给出 100%。

6. **不建议当前做任何真机加载/刷写。** LKM 实验路线先以只读方式准备 boot 备份、确认解锁状态与 SELinux policy；若必须走“编译进 boot 镜像”，则需解锁 BL + 刷 boot + 处理 AVB/dm-verity，风险和变砖代价最高，且没有找到已独立验证的 4.19.157 alioth 预编译镜像。

---

## 1. KernelSU 官方与各分支对 4.19 非 GKI 的支持方式

### 1.1 官方 tiann/KernelSU

来源：`构建机:/root/k40adapt/tiann_KernelSU`（clone 于 2026-12-19，commit `aa2bf79f14b2ccb416f6e9cf5cc7ff3d76210e15`）。

- 官方文档明确：
  - `website/docs/guide/how-to-integrate-for-non-gki.md`：**archived**，“Since KernelSU v1.0, we have dropped official support for non-GKI devices”；最后支持版本 `v0.9.5`；两种集成方式：自动 `kprobe` 集成、手动改内核源码（fs/exec.c、fs/open.c、fs/read_write.c、fs/stat.c、drivers/input/input.c、fs/devpts/inode.c）；还说明 pre-5.9 需要回移 `path_umount`，否则 Umount modules 无效。
  - `website/docs/guide/installation.md`：v3.0 起 GKI image 模式停止官方支持/分发，当前版本只提供 LKM；LKM 通过 `ksud boot-patch` 把 `kernelsu.ko` 放进 ramdisk，由 `ksuinit` 在 init 阶段 `insmod`。
  - `website/docs/guide/how-to-build.md`：v3.0 起不再维护内置 GKI 构建，推荐用 `Ylarod/ddk` 构建 GKI LKM。
- 相关 issue/PR（已读正文/评论）：
  - #1705 Announcement：v1.0 放弃非 GKI；建议旧内核继续用 v0.9.5；v1 会移除 non-GKI 代码。https://github.com/tiann/KernelSU/issues/1705
  - #3394 Future of KernelSU（2026-04-02）：v4.0 前明确停止不支持内核（老内核、非 Android、x86_64）兼容，不再维护直接内置（built-in/GKI mode），只支持 DDK 构建环境。https://github.com/tiann/KernelSU/issues/3394
  - #2993 “最新版ksu编译不支持4.19”：维护者回复“早就不支持 Non-GKI，切换到 SukiSU、ReSukiSU 等”。https://github.com/tiann/KernelSU/issues/2993
  - #3022 请求为 non-GKI 4.19 单独分支支持原模块：已关闭，无支持承诺。https://github.com/tiann/KernelSU/issues/3022
  - #1588 问 non-GKI 内核能否用 LKM 新版：tiann 回复“针对某一款具体设备，自行编译出 LKM 然后加载，可能可行；通用 LKM 方案不适用于 non-GKI，无此计划”。https://github.com/tiann/KernelSU/issues/1588
  - #1917 `current_sid` 重定义（旧内核 SELinux 兼容历史）。https://github.com/tiann/KernelSU/issues/1917
  - PR #1464 建议 non-GKI 回移 `path_umount`；PR #1694 从设备列表移除 alioth（POCO F3/Redmi K40/Mi 11X）。https://github.com/tiann/KernelSU/pull/1694
- 代码现状（现代 3.x）：`kernel/Kconfig` 的 `config KSU` 是 `tristate`，但 `depends on KPROBES && EXT4_FS`。源码依赖 kprobe/kretprobe（`runtime/ksud_integration.c`、`supercall/supercall.c`、`hook/syscall_hook_manager.c`）、syscall tracepoints 以及 `kallsyms_lookup_name`/`kallsyms_on_each_symbol`；`KSU=m` LKM 由 `ksuinit` 做未定义符号绑定和 vermagic 重试。
- v0.9.5（tag `b766b98513b5a7eb33bc1c4a76b5702bf1288f07`，2024-05-29）：`kernel/Kconfig` 为 `tristate`、`depends on OVERLAY_FS`，代码里保留 `#ifdef MODULE` LKM 路径；但 LKM 路径用 `register_kprobe`（`export_symbol.txt` 列出 `register_kprobe/unregister_kprobe`）、`kallsyms_lookup_name` 以及 `security_hook_heads` hack，并且非 GKI 文档仍要求 kprobe 或手工补丁；在本机 `KPROBES=n` + `kallsyms_lookup_name` 未导出下不能直接使用，需改源代码或走内置路线。

### 1.2 5ec1cff/KernelSU

来源：`构建机:/root/k40adapt/5ec1cff_KernelSU`（commit `6a4cac03f35751b066fcbb08e24fb8198ca354e1`，2026-09-01）及分支探测：

- 分支：`main`、`lkm`、`syscallhook`、`syscall2`、`inlinehook`、`bootimg`、`x86`、`x64lkm` 等。
- `main` 与现代 tiann 类似：`KSU` 为 tristate，`depends on KPROBES && EXT4_FS`，仍是 GKI LKM 思路。
- `syscallhook`、`syscall2`、`inlinehook`、`bootimg` 的 `kernel/Kconfig` 也依赖 `KPROBES`（`syscall2` 还依赖 `EXT4_FS`）。
- `lkm` 分支在 2025-10-17 有 commit `98468f18cfbe`（“Upload LKM from e8cf...”），原始 raw 文件 404，属于 LKM 产物/开发分支，未看到 4.19 非 GKI 文档。
- 该账号是 DDK 维护方之一；DDK README 说明其为 GKI 内核模块快速开发工具包，且“不保证完全兼容对应内核版本；需要完全兼容需下载完整内核并自行编译；NDK Clang 可能导致结构体偏移不同”。

结论：5ec1cff 不是 4.19 非 GKI LKM 的现成解，只能参考其 LKM/ksuinit 机制和 DDK 工具。

### 1.3 Backslashxx/KernelSU（xxKSU）与其镜像

- `https://api.github.com/repos/Backslashxx/KernelSU` 返回 `Not Found`；原仓库已不可用。第三方镜像 `Najip/xxKSU` README 明确写“backslashxx 的最后一个 commit `9a02a5c1` 在 final 分支”“deleted upstream in 24th of Nov 2026”。镜像列表（均为第三方维护，不是官方）：
  - `https://github.com/rsuntk/KernelSU`：clone commit `078583bef7ff`（2026-11-24，snapshot of Backslashxx's KernelSU v3.3.1+）。
  - `https://github.com/Najip/xxKSU`：commit `42423a37555c`（2026-12-03），每日把 xxKSU 提交 rebase 到 tiann main。
  - `https://github.com/W-874/KernelSU-backslashxx`：commit `033b7cf9abc6`（2026-11-25），为 Xiaomi Mi 6（sagit）Linux 4.19 非 GKI 保存的归档；README 很审慎，明确说明保留历史里存在公开测试签名者、不要用于生产签名/分发。
  - `https://github.com/itsshashanksp/KernelSU`：commit `4f538c9`（2025-04-01，导入 backslashxx v1.0.3-55 的扁平旧树，仅 built-in 说明）。
- xxKSU Kconfig 关键点：
  - `config KSU` 为 `tristate`，`depends on !CPU_BIG_ENDIAN`、`depends on SECURITY_SELINUX`、`select SECCOMP`，**不依赖 KPROBES**。
  - `KSU_HACK_ARM64_BRANCH_LINK`（ARM64 bl insn inline call-site hijack，default `y if KSU = m`，要求 `ARM64 && KALLSYMS`，声称验证 3.10–7.1，推荐 4.4+；失败时保留 syscall table hook）。
  - `KSU_TAMPER_SYSCALL_TABLE`（ARM/ARM64，替换 sys_call_table 条目，声称验证 3.0–7.1）。
  - `KSU_LSM_SECURITY_HOOKS`、`KSU_FEATURE_ADBROOT` 等。
  - `ksu.c` 在 `#ifdef MODULE` 下明确检查：ARM64、`CONFIG_KALLSYMS_ALL`（否则 `#error "LKM requires KALLSYMS_ALL!"`），并启用 LSM hooks/branch link/adb root/throne threaded。
  - `KALLSYMS_ALL` 下会使用 `kallsyms_lookup_name`（直接引用，未导出符号）、`_stext/_etext`、`sys_call_table`、`security_hook_heads`、`selinux_state` 等，因此**必须通过 ksuinit/ksud 的符号绑定加载**，不能普通 insmod。
  - `feature/kernel_umount.c` 在 pre-5.9 尝试 weak `path_umount`（LKM 分支下该 weak 检查被 `#ifndef MODULE` 排除，改用 `ksyscall(umount,...)` fallback）；库存内核没有 `path_umount` 符号。
  - `downstream/vmap_patch.h` 用 `__pa` + `vmap` 对 RO page 写入 syscall table 槽位；不依赖 `pmd_leaf`/`pud_leaf`（与 SukiSU PR #1095 描述的 4.19 页表问题不同路径，但分支链接写内核 text 仍需真机验证）。
- 旧 `itsshashanksp`（v1.0.3-55 扁平树）有 `Kconfig` bool、要求手动补 `path_umount`/`get_cred_rcu`，只给了 built-in 集成步骤，不适用 LKM。

### 1.4 其他分支（4.19 相关）

- **KernelSU-Next**（`KernelSU-Next/KernelSU-Next`，`legacy` 分支 commit `e5f5ec99`，2026-11-09）：
  - `kernel/Kconfig` 有 `KSU_MANUAL_HOOK`（`depends on KSU && KSU != m`，仅 built-in）和 choice：`KSU_KPROBES_HOOK`（依赖 `KRETPROBES && KPROBES && HAVE_SYSCALL_TRACEPOINTS`，注释“不要用于 5.10 以下”）与 **`KSU_SYSCALL_TABLE_HOOK`**（`depends on ARM64 || X86_64`，注释“在 kprobes 不可用/损坏的非 GKI 内核上直接 patch sys_call_table；需要内核 >=4.17（pt_regs syscall ABI）”）。
  - `hook_manager.c` / `extras.c` / `runtime/ksud_integration.c` 的 kprobe 代码用 `KSU_KPROBES_HOOK` 包住；`KSU=m` 可选 syscall table hook，源码裁剪后理论上可无 kprobe 编译。
  - 同样直接依赖 `kallsyms_lookup_name` / `kallsyms_lookup`（未导出），需要 ksuinit/ksud 或改源码；`hook/syscall_table_hook.c` 查找 `sys_call_table`。
  - 仓库 `legacy` 分支只有 kernel/uapi，没有 manager/website，配套用户态与 manager 兼容性需另查。
- **SukiSU-Nova**（原 SukiSU-Ultra，`https://github.com/SukiSU-Nova/SukiSU-Nova`，main commit `4d2be92`，2026-12-19，7898 stars）：
  - README：GKI 2.0（5.10+）LKM 推荐；老内核 4.14+ 需自己编译内核；non-GKI 走内核集成指南；KPM 需要 `CONFIG_KALLSYMS`/`KALLSYMS_ALL`，<4.19 还需回移 `set_memory.h`。
  - `kernel/Kconfig`：`depends on KPROBES && EXT4_FS`，无 syscall table hook 选项；不适合 stock KPROBES=n 直接编 LKM。
  - issue #728（2025-12-20）4.19 非 GKI 编译失败，维护者让用 `tmp-builtin` 分支/`setup.sh nongki`。
  - PR #1095（2026-12-16，open）：4.19 vendor 内核（4.19.325-cip137）缺 `pud_leaf`/`pmd_leaf`，`phys_from_virt()` 页表遍历失败，sys_call_table 补丁静默失败，init 被打成 `-ENOSYS` 导致 kernel panic。说明现代 KSU 4.19 兼容仍有未合并修复。
- **BakaSU**（原 ReSukiSU，`https://github.com/Baka-SU/BakaSU`，main，2472 stars）：
  - README：支持 non-GKI 和 GKI 1.0；Manual Hook 支持 3.4–6.18；Tracepoint Syscall Redirect 仅 GKI2 5.10+；SUSFS 4.3+。
  - `kernel/Kconfig`：`KSU_MANUAL_HOOK depends on KSU != m`（LKM 不能用 manual hook）；LKM 走 tracepoint hook，不适合 4.19 非 GKI/GKI1；非 GKI 需自己编译内置内核。
  - issue #657：non-GKI manual/SuSFS 链接 `ksu_preinit_release` 未定义；issue #388：非 GKI 编译刷入后卡第一屏无限重启，说明老内核支持仍在修补。
- **KernelPatch/APatch**：
  - APatch README：仅 arm64，内核 3.18–6.12；要求 `CONFIG_KALLSYMS=y`，`KALLSYMS_ALL=y` 或 `=n`（初始支持）。
  - KernelPatch README：Linux 3.18–6.6（理论），`CONFIG_KALLSYMS=y`；通过 stripped kernel image 获取符号 + inline hook/syscall table hook + KPM，不是 LKM；需改 boot 镜像/解锁 BL。
  - alioth/K40 4.19 issue：#104 “Patch Failed (xiaomi k40) (4.19.312) on A14 QPR3”、#146 “Can't boot on F3”（patch 成功但卡 POCO logo，recovery 也坏，靠 fastboot 恢复）、#287 “Patch Failed (Alioth) (4.19)”。说明 APatch 在 alioth 4.19 有补丁失败/不开机案例，未找到成功验证教程。

### 1.5 4.19 非 GKI 已知限制汇总

1. 官方 v1.0+ 放弃支持；v3.x/4.x 代码逐步删除旧内核兼容；最新 4.19 编译/运行失败见 issue #2993。
2. `path_umount()` 5.9 才引入；4.19 无此符号，Umount modules 需回移或 fallback（fallback 行为未真机验证）。
3. kprobe 是 v0.9.5 非 GKI 自动集成的核心，但很多 4.19 vendor kernel 未开 `CONFIG_KPROBES`（本机即 `n`），或 kprobe 有 bug；现代 KSU 的 LKM 特性（ksud execve/read/fstat/input hook、reboot kprobe、syscall kretprobe 跟踪）在 `KPROBES=n` 下不可用/不可编译。
4. `kallsyms_lookup_name` 在 Android 4.19 common/vendor（含 Xiaomi）已被取消导出（mainline v4.19 原本 `EXPORT_SYMBOL_GPL`，CAF/Xiaomi 源码中只剩 `sprint_symbol`/`sprint_symbol_no_offset` 导出）；需用户态 ksuinit 绑定或内核重新导出。
5. `CONFIG_MODVERSIONS=y`：模块必须带 `__versions`（或利用空 `__versions` 的 4.19 行为），CRC 与 vendor 源码/配置对齐困难；`CONFIG_MODULE_FORCE_LOAD=n` 无法强制加载；`CONFIG_MODULE_SIG=n` 倒是不拦未签名模块。
6. KASLR（`RANDOMIZE_BASE=y`、`RANDOMIZE_MODULE_REGION_FULL=y`）不能硬编码地址；需 `/proc/kallsyms` 运行时解析，同时 `kptr_restrict`/`perf_event_paranoid`/SELinux 可能阻止读取或改写 sysctl。
7. 4.19 页表 API 差异：无 `pmd_leaf`/`pud_leaf`（5.7 引入），新 KSU `phys_from_virt` 会失败（SukiSU PR #1095；ltlly 文档也强调此点）；`set_memory.h`/`copy_from_kernel_nofault`/`strscpy_from_user_nofault`/`get_cred_rcu`/`MODULE_IMPORT_NS`/`TWA_RESUME` 等需 compat/backport。
8. SELinux 4.19 有 `struct selinux_state` 和 `current_sid()`，但内部 policydb/avc 符号未导出、策略版本/字段需匹配；加载模块需要 `CAP_SYS_MODULE` + SELinux `allow <domain> self:system module_load`（见 `security/selinux/hooks.c` `selinux_kernel_module_from_file(NULL)`）。
9. 设备是 spreadtrum? 不是；alioth 是 sm8250，HyperOS 使用 4.19.157 vendor 树，官方未公开 4.19.157 源；Xiaomi MiCode 只有 `alioth-r-oss` 4.19.113（2021）。
10. 安全模式/输入钩子：manual 集成参考 `drivers/input/input.c`；LKM 依赖 volume-key kprobe 的 safe mode 在 `KPROBES=n` 下不可用，boot 失败恢复能力更差。

---

## 2. 在 alioth 4.19.157 上构建 kernelsu.ko 的步骤（含本轮实测命令）

### 2.1 需要的内核配置/源码

**从 stock boot 镜像离线提取内核和配置**（只读，不碰手机）：

```sh
# 从 HyperOS OS1.0.10.0.TKHCNXM 官方 fastboot 包取 boot.img 副本，在服务器目录工作
magiskboot unpack boot.img               # 得到 kernel 等
# kernel 可能需 magiskboot decompress 解压；IKCONFIG 内嵌在 vmlinux 里
python3 - <<'PY'
import gzip, zlib
data=open('vmlinux.elf','rb').read()     # 由 boot kernel 用 vmlinux-to-elf 还原
i=data.find(b'IKCFG_ST'); j=data.find(b'IKCFG_ED', i)
cfg=zlib.decompress(data[i+8:j], 16+15)
open('alioth_4.19.157.config','wb').write(cfg)
PY
```
- 也可在设备只读查看：`zcat /proc/config.gz`（`CONFIG_IKCONFIG_PROC=y`）；`/sys/kernel/kheaders.tar.xz`（`CONFIG_IKHEADERS=y`，只有头文件，不是完整源码/Module.symvers）。
- 本报告实测使用服务器已有离线提取文件：
  - `构建机:/root/k40adapt/vmlinux.elf`（57 MB，重建 ELF，symtab 完整；内嵌字符串 `Linux version 4.19.157-perf-g92c089fc2d37 (builder@pangu-build-component-vendor-727090-8pdx4-w2b4x-lb74b) (clang version 10.0.7 for Android NDK, GNU ld (binutils-2.27-bd24d23f) 2.27.0.20170315) #1 SMP PREEMPT Wed Oct 29 11:41:46 UTC 2025` 与题述 vermagic 一致）
  - `构建机:/root/k40adapt/k40_extracted.config`（173,483 bytes，Extracted IKCONFIG）
  - `构建机:/root/k40adapt/kallsyms_nm.txt`（约 5.9 MB，全部 kallsyms 符号，134,893 个）

**源码难点与候选**：
- 精确匹配 `g92c089fc2d37` 的 Xiaomi HyperOS 4.19.157 源码树未在 `MiCode/Xiaomi_Kernel_OpenSource` 公开：该仓库 `alioth-r-oss` 分支是 2021-03-19 提交、Linux 4.19.113（Android R），且 `arch/arm64/configs/vendor/alioth_user_defconfig` 与 HyperOS 配置有差异（如 `CONFIG_MODULE_SIG`/`KPROBES`）。
- 第三方 4.19.157 候选：
  1. `https://github.com/VastCore/Android_Alioth_KernelSU`（`HyperOS` 分支，commit `71622289`，2026-08-07，单 commit “Add files via upload”）：Makefile 4.19.157、alioth_defconfig/alioth_perf_defconfig、集成 backslashxx KernelSU 子模块（`.gitmodules` 指向已删除的 backslashxx/KernelSU）和 Baseband-guard；**已修改/分歧**：源码树里 `fs/namespace.c` 已有 `path_umount()`（stock vmlinux 无此符号），SELinux `objsec.h` 带 `bbg_cred` 字段/`bbg_tracing.h`（stock vmlinux 搜不到 bbg/baseband 符号），defconfig 里 `KPROBES=y`/`MODULE_SIG=y` 与 stock 提取配置不符。不能当作 stock 精确源。
  2. CAF `https://git.codelinaro.org/clo/la/kernel/msm-4.19`（服务器已有 `构建机:/root/k40adapt/caf-14700`，Makefile 4.19.157，commit `363d67322d18`）：标准 4.19.157 基线，不含 Xiaomi vendor 改动，但用于编译测试最干净；本轮用它编出测试 ko。
  3. LineageOS `https://github.com/LineageOS/android_kernel_xiaomi_sm8250`：官方 LOS sm8250 树，但 lineage-20 已是 4.19.312，lineage-21 4.19.318，lineage-22/23 4.19.325，不是 4.19.157。
- 结论：**不存在公开可验证的“g92c089fc2d37 精确 vendor 源码”**；任何 ko 的结构体布局（`struct module`/`cred`/`task_security_struct`/SELinux policydb 等）都有与 stock 二进制不一致的风险；必须用真机/BTF 校验。离线只能用 CAF 或第三方树做“可编译性 + 符号存在性”验证。

**必须保证的配置（来自 stock IKCONFIG）**：
```text
CONFIG_LOCALVERSION="-perf"        # 原配置还有 LOCALVERSION_AUTO=y；构建时关闭 AUTO 并注入 -g92c089fc2d37
CONFIG_CC_IS_CLANG=y / CONFIG_CLANG_VERSION=100007
CONFIG_SMP=y
CONFIG_PREEMPT=y
CONFIG_MODULES=y
CONFIG_MODULE_UNLOAD=y
CONFIG_MODVERSIONS=y
# CONFIG_MODULE_SIG is not set
# CONFIG_MODULE_FORCE_LOAD is not set
# CONFIG_KPROBES is not set
CONFIG_HAVE_KPROBES=y
CONFIG_KALLSYMS=y
CONFIG_KALLSYMS_ALL=y
CONFIG_KALLSYMS_BASE_RELATIVE=y
CONFIG_SECURITY_SELINUX=y
CONFIG_SECURITY_SELINUX_DEVELOP=y
CONFIG_SECCOMP=y
CONFIG_EXT4_FS=y
CONFIG_RANDOMIZE_BASE=y
CONFIG_RANDOMIZE_MODULE_REGION_FULL=y
CONFIG_ARM64_MODULE_PLTS=y
CONFIG_STRICT_KERNEL_RWX=y
CONFIG_LTO_NONE=y
CONFIG_IKCONFIG=y / CONFIG_IKCONFIG_PROC=y / CONFIG_IKHEADERS=y
```
说明：题述“CONFIG_MODULE_SIG 未开、MODVERSIONS=y、KALLSYMS_ALL=y”与提取配置一致。

### 2.2 选择 KernelSU 源码

本轮实测用 `rsuntk/KernelSU`（backslashxx xxKSU 快照，commit `078583bef`）的内核目录。镜像后可替换为 `Najip/xxKSU` 或 `W-874/KernelSU-backslashxx`；若选 KernelSU-Next legacy 需改用其 `kernel/` 并配置 `KSU_SYSCALL_TABLE_HOOK=y`（未在 alioth 编译实测）。不要用现代 tiann/5ec1cff/SukiSU 的 `depends on KPROBES` 树直接对 stock 配置编译。

```sh
git clone --depth 1 https://github.com/rsuntk/KernelSU.git 构建机:/root/k40adapt/xxksu
# 或 git clone --depth 1 https://github.com/Najip/xxKSU.git
cp -a 构建机:/root/k40adapt/xxksu/kernel 构建机:/root/k40adapt/ksu_test_mod   # 本轮实测拷贝路径
```

### 2.3 配置准备、生成头文件和精确 vermagic（本轮实测流程）

工具链：服务器 `构建机:/root/k40adapt/toolchains/clang-r377782d/bin/clang-10`（Android clang 10.0.6，与 stock 的 10.0.7 接近）+ `/usr/bin/aarch64-linux-gnu-gcc`/binutils（GNU ld/as；stock 为 GNU ld 2.27/NDK clang 10.0.7）。注意该 clang 的 `clang` 包装脚本依赖 python，直接指定 `CC=clang-10`，并通过 make 命令行参数覆盖 Makefile 里的 `CC=$(CROSS_COMPILE)gcc`，否则 CAF Makefile 会用错编译器。

```sh
export KDIR=构建机:/root/k40adapt/caf-14700       # 本轮实测 4.19.157 CAF 树
export OUT=构建机:/root/k40adapt/ksu_test_out_caf
export MOD=构建机:/root/k40adapt/ksu_test_mod
export ARCH=arm64
export PATH=构建机:/root/k40adapt/toolchains/clang-r377782d/bin:$PATH
export CC=clang-10 CLANG_TRIPLE=aarch64-linux-gnu- CROSS_COMPILE=aarch64-linux-gnu-

cp 构建机:/root/k40adapt/k40_extracted.config $OUT/.config
cd $KDIR
# 保留 stock 的模块/SELinux/追踪选项；只改 LOCALVERSION 以复现 vermagic 且避免 git hash 不可复现
scripts/config --file $OUT/.config \
  --set-str LOCALVERSION "-perf" -d LOCALVERSION_AUTO \
  -d KPROBES -d MODULE_SIG -d MODULE_FORCE_LOAD \
  -e MODULES -e MODVERSIONS -e MODULE_UNLOAD -e SMP -e PREEMPT \
  -e KALLSYMS -e KALLSYMS_ALL -e SECURITY_SELINUX -e SECCOMP -e EXT4_FS
# CAF 树里 stock 配置没见过的 Kconfig 新符号（VastCore 树也遇到 LITTLE/BIG/PRIME_CPU_MASK 无 default 会卡住 syncconfig）
scripts/config --file $OUT/.config --set-val LITTLE_CPU_MASK 0 --set-val BIG_CPU_MASK 0 --set-val PRIME_CPU_MASK 0

export LOCALVERSION="-g92c089fc2d37"
make O=$OUT ARCH=arm64 CC=clang-10 CLANG_TRIPLE=aarch64-linux-gnu- \
  CROSS_COMPILE=aarch64-linux-gnu- HOSTCC=gcc HOSTCXX=g++ olddefconfig
make O=$OUT ARCH=arm64 CC=clang-10 CLANG_TRIPLE=aarch64-linux-gnu- \
  CROSS_COMPILE=aarch64-linux-gnu- HOSTCC=gcc HOSTCXX=g++ modules_prepare -j8
cat $OUT/include/generated/utsrelease.h
# 期望：#define UTS_RELEASE "4.19.157-perf-g92c089fc2d37"

# 4.19 外部模块构建缺以下生成文件，本轮手工生成（完整内核构建会自动生成）
(cd $OUT && sh $KDIR/scripts/mkcompile_h include/generated/compile.h aarch64 y y \
   "clang version 10.0.7 for Android NDK" ld \
 && mkdir -p security/selinux \
 && $OUT/scripts/selinux/genheaders/genheaders security/selinux/flask.h security/selinux/av_permissions.h)

# 关键：不提供匹配的 Module.symvers（本轮 OUT 下没有 Module.symvers），
# 让 modpost 生成空 __versions 段；KBUILD_MODPOST_WARN=1 允许未导出符号通过链接阶段
make O=$OUT M=$MOD CONFIG_KSU=m KBUILD_MODPOST_WARN=1 modules -j8 \
  ARCH=arm64 CC=clang-10 CLANG_TRIPLE=aarch64-linux-gnu- \
  CROSS_COMPILE=aarch64-linux-gnu- HOSTCC=gcc HOSTCXX=g++
```

本轮命令结果（日志 `构建机:/root/k40adapt/ksu_test_out_caf/modbuild.log`）：
```text
WARNING: Symbol version dump ./Module.symvers is missing; modules will have no dependencies and modversions.
-- KernelSU/compat: iterate_dir found!
-- KernelSU/compat: f_op->read_iter found!
CC [M] .../ksu.o; LD [M] .../kernelsu.o; MODPOST 1 modules; LD [M] .../kernelsu.ko
```

若用 VastCore `HyperOS` 树，还需：`mkdir -p KernelSU/kernel` 放入 KernelSU 源、补空的 `security/baseband-guard/Kconfig`（其子模块缺失），并注意其 `bbg_cred` SELinux 字段与 stock 不一致；不建议未经验证直接使用。

### 2.4 vermagic 完全一致的要点

- 4.19 的 modpost **没有 `--vermagic` 选项**；`scripts/mod/modpost.c` 生成 `MODULE_INFO(vermagic, VERMAGIC_STRING);`，`VERMAGIC_STRING` 来自 `include/linux/vermagic.h`：
  ```text
  UTS_RELEASE + " " + (SMP ) + (preempt ) + (mod_unload ) + (modversions ) + "aarch64"
  ```
  （arm64 `MODULE_ARCH_VERMAGIC` = `"aarch64"`）。
- 设备 release = `4.19.157` + `CONFIG_LOCALVERSION="-perf"` + `LOCALVERSION="-g92c089fc2d37"`。设备原配置 `LOCALVERSION_AUTO=y`，`-g92c089fc2d37` 来自 Xiaomi 构建机 git hash；外部重建树无法复现同一 git 对象，所以：
  - 关闭 `LOCALVERSION_AUTO`，设 `CONFIG_LOCALVERSION="-perf"` 并 `export LOCALVERSION="-g92c089fc2d37"`（本轮实测，与 VastCore workflow 相同）；或
  - 直接 `CONFIG_LOCALVERSION="-perf-g92c089fc2d37"` 并注意脚本在 `LOCALVERSION` 未设置时会追加 `+`（本轮首次出现过 `"4.19.157-perf-g92c089fc2d37+"`，因此务必用前一种方式或显式 export `LOCALVERSION`）。
- 校验：
  ```sh
  modinfo 构建机:/root/k40adapt/ksu_test_mod/kernelsu.ko | grep -E 'vermagic|name|license'
  readelf -p .modinfo 构建机:/root/k40adapt/ksu_test_mod/kernelsu.ko
  ```
  本轮输出：`vermagic: 4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64`，与设备完全一致。

### 2.5 CONFIG_MODVERSIONS / CRC 对齐与空 `__versions` 机制

4.19 `kernel/module.c` 关键逻辑（已读 `torvalds/linux v4.19` 源码）：

- `setup_load_info()`：`info->index.vers = find_sec(info, "__versions")`；`find_sec` 只要节存在且 `SHF_ALLOC` 就返回节索引（不要求 size>0）。
- `check_modinfo()`：有 `__versions`（`has_crcs=true`）时，`same_magic()` 跳过 release 字符串（第一个空格前），只比较后面的 flags；没有 `__versions` 时比较完整 vermagic 字符串。
- `check_version()`：
  - 模块没有 `__versions` 节（`versindex==0`）→ `try_to_force_load()`；本机 `CONFIG_MODULE_FORCE_LOAD=n` → 返回 `-ENOEXEC`，**加载失败**。
  - 有 `__versions` 节但 size=0 → `num_versions=0`，循环不命中任何符号，打印一次 `no symbol version for <sym>` 后 **return 1（接受）**（对 `module_layout` 和每个导入符号都如此）。
  - 有匹配条目但 CRC 不同 → `disagrees about version of symbol`，失败。
- 因此有两条路：
  1. **精确 CRC**：用与 stock 完全一致的源码+配置+headers 完整构建 vmlinux 生成 `Module.symvers`，外部模块构建时 `KBUILD_EXTRA_SYMBOLS=/path/Module.symvers` 注入 CRC；`modinfo --dump-modversions` 检查。CRC 由 genksyms 根据头文件/源码声明与配置计算，理论上与编译器无关；但 exact vendor 源不可得，不能保证对齐。`KBUILD_MODPOST_WARN=1` 只把缺失符号错误降级，不能修复 CRC 不一致。
  2. **本轮采用：空 `__versions`**：不提供 Module.symvers，modpost 生成：
     ```c
     static const struct modversion_info ____versions[]
     __attribute__((section("__versions"))) = { };
     ```
     实测 `readelf -SW kernelsu.ko` 显示 `__versions PROGBITS ... 000000 A`（size 0），官方 `check_symbol` 也要求该段 size=0。注意：**不要用 objcopy 删除 `__versions` 节**（会让 `versindex=0`，触发 force_load 并失败）；若完整构建产生非空 `__versions` 且 CRC 不匹配，应删除/清空条目但保留 section（例如生成一版无 Module.symvers 的模块，或把 `__versions` 内容清零保留 size），否则会加载失败。
  - 风险：这一行为依赖 4.19 模块加载器实现（准确定位 `check_version`/`same_magic`）；内核日志会出现无版本警告、OOT taint；未来若内核安全强化修改此逻辑将失效。

### 2.6 `kallsyms_lookup_name`/`kln`、符号绑定与 insmod 参数

**stock 符号现状（从 vmlinux.elf symtab 解析）**：

| 符号 | 存在于 kallsyms | 有 `__ksymtab_` 导出 |
|---|---:|---:|
| `kallsyms_lookup_name` | 是 | 否 |
| `kallsyms_lookup` / `kallsyms_lookup_size_offset` | 是 | 否 |
| `kallsyms_on_each_symbol` | 是 | 否 |
| `sprint_symbol` / `sprint_symbol_no_offset` | 是 | 是 |
| `security_hook_heads` / `security_add_hooks` | 是 | 否 |
| `selinux_state` / `_stext` / `_etext` | 是 | 否 |
| `sys_call_table` / `aarch64_insn_patch_text` | 是 | 否 |
| `module_layout` / `prepare_creds` / `override_creds` / `revert_creds` | 是 | 是 |
| `tracepoint_probe_register*` | 是 | 是 |

- xxKSU 模块编译后的 223 个未定义符号中：164 个有导出；**59 个存在但未导出**（syscall 包装 `__arm64_sys_*`、`__entry_text_start/end`、`_stext/_etext`、`aarch64_insn_*`、`avc_ss_reset`/`avtab_*`/`ebitmap_*`/`hashtab_*`/`security_*`/`selinux_state`/`security_hook_heads`/`sys_call_table`/`tasklist_lock`/`uts_sem`/`kallsyms_lookup_name` 等）；0 个缺失。官方 `check_symbol` 对 stock `vmlinux.elf` 返回 0。
- **kprobe 路径不可用**：`CONFIG_KPROBES=n`，stock vmlinux 里没有 `register_kprobe`；不能照搬“register_kprobe(symbol_name=kallsyms_lookup_name) 取 kp.addr”的经典做法。
- **上游实际机制**（tiann 3.x `userspace/ksuinit/src/lib.rs`）：
  1. 解析 ko 符号表，收集所有 `SHN_UNDEF` 符号；
  2. 临时把 `/proc/sys/kernel/kptr_restrict` 写为 `1`（退出时恢复原值）；注意这是写 sysctl，若 SELinux/权限拒绝，函数直接报错，加载失败；
  3. 顺序扫描 `/proc/kallsyms`（读到 module 符号即停；去掉 `$`/`.llvm.` 后缀；依赖 `KALLSYMS_ALL=y` 才有全部非导出符号）；
  4. 将每个未定义符号表项改成 `st_shndx=SHN_ABS`、`st_value=运行时地址`，再 `init_module(buffer, params)`；KASLR 地址由 `/proc/kallsyms` 提供，无硬编码；
  5. 若内核返回失败，从 `/dev/kmsg` 读取 `version magic '...' should be '...'`，改写 `.modinfo` 中的 vermagic 后重试一次（解决 release/flags 不匹配；不能解决非空且不匹配的 `__versions` CRC）。
  - 用户态命令：`ksud insmod <path/to/kernelsu.ko> [params...]`（源码 `ksud/src/debug.rs`，注释“Load a kernel module with kallsyms access”）；`ksud late-load [--allow-shell] [--kmi <X>]` 仅加载内嵌资产里的 `<kmi>_kernelsu.ko`，自定义 ko 用 `insmod` 或把资产 repack/放进 ramdisk。`init_module` 路径会经过 SELinux `kernel_load_data` → `selinux_kernel_module_from_file(NULL)` → `allow <sid> self:system module_load`，以及 `may_init_module()` 的 `CAP_SYS_MODULE` 检查。
- **自定义 `kln=` 参数方案（需自行改源码，不是现成功能）**：
  - 可给模块增加 `module_param(kln, ulong, 0)`，把 `kallsyms_lookup_name` 等直接引用替换为通过该地址调用；地址由用户态从 `/proc/kallsyms` 计算（需 `CAP_SYSLOG`/kptr_restrict 放开）。KASLR 开启，不能用静态地址。
  - 现有 tiann/xxKSU/KernelSU-Next 源码中未检索到 `kln`/`kallsyms_lookup_name` module_param；不要假设存在 `kernelsu.ko kln=0x...` 参数。
  - `ksuinit` 绑定方案等价且更完整（会绑定全部未导出符号，包括 SELinux/页表/entry text 符号），优先用它。
- **insmod 参数**：
  - xxKSU 源码：`allow_shell=<bool>`（默认 0；`KSU_DEBUG` 下默认 1；`ksud late-load --allow-shell` / `insmod ... allow_shell=1` 会在 init 阶段允许 shell su）、`preinit=<bool>`（`preinit=0` 关闭 preinit）、`force_feature`、`block_modules`、`ksu_debug_manager_appid`（仅 debug 配置）。可通过 `/sys/module/kernelsu/parameters/` 查看。
  - tiann 3.x/KernelSU-Next：还有 `norc=<bool>`、`bundled=<bool>`、`preinit=<bool>`、`force_feature`、`block_modules`。
  - 无 `late_load=` 参数：xxKSU LKM 的 `kernelsu_lkm_init()` 判断 `current->pid != 1` 则设置 `ksu_late_loaded=true`，执行 late-load 路径（`apply_kernelsu_rules`、`cache_sid`、`setup_ksu_cred`、`escape_to_root_forced`、`on_post_fs_data`/`on_boot_completed` 等）；由 PID 1 的 ksuinit 加载则是正常 boot LKM 路径。
- **SELinux 处理**：
  - 模块自身初始化时调用 `ksu_selinux_inode_init()` / `apply_kernelsu_rules()` / `cache_sid()` / `setup_ksu_cred()`，直接改 `selinux_state`/policydb 并创建 `u:r:ksu:s0` 域规则；需要 `CONFIG_SECURITY_SELINUX` 和未导出的 SELinux 符号（ksuinit 绑定）。
  - 4.19 兼容检测（xxKSU Makefile）：`current_sid()` 存在 → `-DKSU_COMPAT_HAS_CURRENT_SID`；`struct selinux_state` 存在 → `-DKSU_COMPAT_HAS_SELINUX_STATE`。本机两者都有（已核对 CAF/HP 源）。
  - 晚加载（`ksud insmod` 在系统启动后）：当前进程必须 `CAP_SYS_MODULE`，且 SELinux 需允许 `self:system module_load`；普通 shell/未知临时 root 域很可能被拒。`CONFIG_SECURITY_SELINUX_DEVELOP=y` 允许内核层面 `setenforce 0`，但写 `/sys/fs/selinux/enforce` 仍受策略约束（且这是改设备状态，本轮不做）。
  - 最稳方式是 **boot 阶段 LKM**：修改 boot.img ramdisk，让 `ksuinit` 在 SELinux policy 加载前用 `init_module` 加载 ko（官方 LKM 流程），再 exec stock init；该路径避开运行期 SELinux module_load 限制，但需要解锁 BL/刷 boot 和完整真机验证。
  - 离线可做：从固件提取 vendor/plat sepolicy（在 vendor_boot/super，非 boot）静态检查目标 domain 的 `module_load` 规则；本轮未提取。真机需 `dmesg | grep -i -E 'avc|module|kernelsu'` 验证。

### 2.7 产物静态检查命令与结果（本轮实测）

```sh
cd 构建机:/root/k40adapt/ksu_test_mod
modinfo kernelsu.ko
readelf -SW kernelsu.ko | grep -E '__versions|.modinfo|.text'
nm -u kernelsu.ko | wc -l          # 223
# 与 stock vmlinux 对比：
构建机:/root/k40adapt/check_symbol 构建机:/root/k40adapt/ksu_test_mod/kernelsu.ko 构建机:/root/k40adapt/vmlinux.elf
# rc=0；检查 __versions size==0 且所有 undefined 符号在 vmlinux 存在
python3 - <<'PY'   # 分类结果：164 exported / 59 non-exported / 0 absent
PY
```
- 产物属性：AArch64 relocatable ELF；`license=GPL`、`author=weishu`、`description=Android KernelSU`、`name=kernelsu`；`+arm64_branch_link +lkm` 特性串；`parm: allow_shell:bool`；无签名段（stock 也未开 MODULE_SIG）。
- `readelf -SW`：`.text` 0x19274、`.init.text` 0xcd8、`.exit.text`、`.gnu.linkonce.this_module`、`__ex_table`、`__bug_table`、`.text.ftrace_trampoline`、`__versions` size 0；`module_layout` 遵循 CAF 4.19.157 头文件布局。
- 服务器路径：
  - 源码：`构建机:/root/k40adapt/ksu_test_mod`（`rsuntk_KernelSU/kernel` 拷贝）
  - 内核树/输出：`构建机:/root/k40adapt/caf-14700`、`构建机:/root/k40adapt/ksu_test_out_caf`
  - 产物：`构建机:/root/k40adapt/ksu_test_mod/kernelsu.ko`（353 KB）
  - 提取配置/符号：`构建机:/root/k40adapt/k40_extracted.config`、`构建机:/root/k40adapt/kallsyms_nm.txt`、`构建机:/root/k40adapt/vmlinux.elf`
  - 失败/对比用 VastCore：`构建机:/root/VastCore_hyperos`（仅 clone 测试旧defconfig/modules_prepare；不要作为精确 stock 源）

---

## 3. LKM 可行性评估与“不可行时编译进 boot 镜像”的路径

### 3.1 LKM 可行性结论

- **普通 `insmod`/`finit_module` 不可行**：未导出符号多（59 个），`CONFIG_KPROBES=n` 无法用 kprobe 取地址，`CONFIG_MODULE_FORCE_LOAD=n` 无法强制加载；`ksuinit/ksud insmod` 的 `/proc/kallsyms` 绑定是必要前提。
- **`ksuinit` 绑定 + 空 `__versions` + 精确 vermagic**在静态契约上成立，且本轮离线产物已通过 `check_symbol`；但这是基于 CAF 4.19.157 源树编译的 ko，存在以下必须真机验证的点：
  1. `/proc/kallsyms` 地址是否可见 / `kptr_restrict` 可写（晚加载尤其依赖当前 SELinux 域权限；boot 早期更稳）。
  2. 59 个未导出符号的**类型/结构体布局**是否与 CAF 源一致（尤其 `selinux_state`、`security_hook_heads`、`task_security_struct`、`modversion_info`/`struct module`；VastCore 树的 bbg_cred 示例说明 vendor 改动可能改变布局；stock vmlinux 未见 bbg/baseband 符号是好迹象，但无法离线 100% 保证）。
  3. `module_layout` 与 4.19 loader 空 `__versions` 行为在设备上是否如源码分析（需 dmesg 看到 `no symbol version` 但加载成功）。
  4. SELinux `SYSTEM__MODULE_LOAD` 权限与 `CAP_SYS_MODULE`。
  5. xxKSU 运行时钩子：`arm64_branch_link`（`aarch64_insn_patch_text` 写 text、扫描 `_stext.._etext`）在 clang 10 编译的 stock 内核上命中率/稳定性；`sys_call_table` mirror/vmap patch；`STRICT_KERNEL_RWX` 下页表；KASLR 下地址均来自 kallsyms 但分支偏移/函数签名需匹配。
  6. 4.19 API 兼容与已知坑：无 `path_umount`（xxKSU LKM fallback `ksyscall(umount)`，功能可能受限/失败）、`pmd_leaf` 问题（xxKSU 不走该路径但需实测）、SELinux 隐藏/Audit、`ksud` 版本与 manager UAPI/签名（`KSU_VERSION=32733`，package/hash 与官方一致）。
  7. 稳定性与可恢复性：模块 panic/死锁/启动卡屏；没有 volume-key safe mode（kprobe disabled）时恢复困难。
- 因此当前状态应标注为：**候选 LKM 方案，离线可编译/静态校验通过，真机成功率未知，不能称 100% 可用**。

### 3.2 编译进 boot 镜像（built-in）路径（LKM 不行/不想依赖 ksuinit 时）

原理：不加载 `.ko`，把 KernelSU 内核代码直接编进 vmlinux/Image；需要解锁 bootloader 并刷 `boot` 分区（alioth 是 A/B 设备，需确认 `boot_a/boot_b`、vbmeta、dtbo；ltlly 文档提到 alioth Virtual A/B 只有 boot_a 可启动，n/boot image 布局需以 stock boot.img 验证）。

步骤（离线准备，不在本轮执行）：

1. 备份：从 HyperOS 固件取 `boot.img`（及 `dtbo.img`/`vbmeta.img` 副本）；用 `magiskboot unpack` 检查压缩格式/ramdisk/header；记录 sha256。
2. 选源树：
   - VastCore `HyperOS` 分支（4.19.157）或自备精确 alias vendor 源（不可得）/CAF 4.19.157+必要 vendor 驱动（不完整）；用从 stock vmlinux 提取的 IKCONFIG，关闭 `LOCALVERSION_AUTO` 并设 `CONFIG_LOCALVERSION="-perf"` + `LOCALVERSION="-g92c089fc2d37"` 保持 vermagic 字符串（built-in 时非必须，但有利模块兼容）。
   - 若用 xxKSU：将 `KernelSU/kernel` 拷贝为 `drivers/kernelsu`（或按 `kernel/setup.sh`），在 `drivers/Kconfig`/`drivers/Makefile` 加引用，defconfig 设置：
     ```text
     CONFIG_KSU=y
     CONFIG_KSU_LSM_SECURITY_HOOKS=y
     CONFIG_KSU_HACK_ARM64_BRANCH_LINK=y   # 或 CONFIG_KSU_TAMPER_SYSCALL_TABLE=y
     CONFIG_KSU_FEATURE_ADBROOT=y
     # 可选 CONFIG_KSU_THRONE_TRACKER_ALWAYS_THREADED=y
     CONFIG_KALLSYMS=y
     CONFIG_KALLSYMS_ALL=y
     CONFIG_SECURITY_SELINUX=y
     CONFIG_SECCOMP=y
     CONFIG_EXT4_FS=y
     ```
     注意 VastCore workflow 仅追加了 `CONFIG_KSU=y`、`CONFIG_KSU_THRONE_TRACKER_ALWAYS_THREADED=y` 到 `alioth_perf_defconfig`（并依赖 backslashxx 子模块，现 URL 已失效，需换镜像）。xxKSU 内置模式通过 LSM hooks + branch link/syscall table hook，不强制 KPROBES；但 `CONFIG_KALLSYMS_ALL` 必须开。
   - 若用 tiann v0.9.5 非 GKI：按官方 `how-to-integrate-for-non-gki.md` 走 kprobe 自动集成（需 `CONFIG_KPROBES=y`、`CONFIG_HAVE_KPROBES=y`、`CONFIG_KPROBE_EVENTS=y`；kprobe 异常则按文档手动改 fs/exec.c、fs/open.c、fs/read_write.c、fs/stat.c、drivers/input/input.c、fs/devpts/inode.c，并回移 `fs/namespace.c` 的 `path_umount`）。
   - 若用 KernelSU-Next legacy / BakaSU：选 `KSU_MANUAL_HOOK=y` 并按各自文档做 manual hook（`KSU_MANUAL_HOOK` 只允许 built-in）；SukiSU 用 builtin 分支（自带 SUSFS）。
3. 编译：与 stock 相同的 clang 10 + GNU binutils，`make O=out ARCH=arm64 alioth_perf_defconfig`（或提取配置）后追加 KSU 选项，`make -j... O=out Image` / `Image.gz-dtb`（按设备 `BOARD_KERNEL_IMAGE_NAME`）；VastCore workflow 产出 `out/arch/arm64/boot/Image`、dtb、`dtbo.img`。本轮未做完整内核编译（服务器资源/时间/不影响他人构建），仅验证了 CAF 树 `modules_prepare`。
4. 打包与刷写风险（未执行）：
   - 用 `magiskboot` 把新 kernel 换进 `boot.img`（或 AnyKernel3 在 TWRP 刷入）；匹配原压缩格式（Xiaomi 常见 gz/uncompressed，必须以 `magiskboot` 解析结果为准）。
   - 解锁 bootloader 是前提（Xiaomi HyperOS 中国区解锁政策受限）；刷入会触发 AVB/verity 校验，通常需处理 `vbmeta`（disable-verity/verification 或刷 vbmeta），会破坏 OTA/增量更新，可能导致数据/系统验证失败。
   - 风险：bootloop/卡第一屏/黑屏/相机/显示/DRM 异常（参见 nianjiu 配置注释：HyperOS 需要 MIUI 变体 msm/drm，否则物理 OLED 黑屏）；recovery/fastboot 恢复需 `fastboot flash boot` 原镜像；本篇不建议执行。
   - 恢复：保留 stock boot/dtbo/vbmeta 备份，掌握 fastboot 刷回；不要依赖临时 root 或 TWRP 恢复。
   - 已有第三方现成路径（均需真机验证，不保证 stock 4.19.157）：VastCore Actions（built-in，backslashxx，4.19.157 源）、nianjiu6 actions（built-in AnyKernel3，HyperOS 配置，但源树当前 4.19.325 且 kprobe 模式易失败）、donvito007 actions（built-in）。没有发现可验证的 4.19.157 alioth KernelSU `.ko` 或 boot.img 成品。

---

## 4. GitHub 现有 alioth / 4.19.157 相关仓库、教程与可信度

> 可信度定义：高=官方/源码可追溯且大量社区使用；中=活跃分支/有明确工程文档但非官方；低=单次上传/少量 star/描述与代码不一致或未验证；警示=来源/目的可疑，不要运行。

| 仓库/链接 | 内容/版本 | 可信度与说明 |
|---|---|---|
| https://github.com/tiann/KernelSU | 官方 KernelSU 3.x/4.0 规划；v0.9.5 为 last non-GKI；Docker/DDK LKM 面向 GKI | 高（官方），但明确不支持 4.19 非 GKI；issue #1705/#3394/#2993/#3022/#1588 |
| https://github.com/5ec1cff/KernelSU | 5ec1cff 开发分支；lkm/x86/lkm artifact；Kconfig 依赖 KPROBES | 中高（DDK 维护者），无 4.19 non-GKI 支持 |
| https://github.com/rsuntk/KernelSU | backslashxx xxKSU 快照 v3.3.1+，commit 078583bef (2026-11-24)；Kconfig 不依赖 KPROBES，支持 ARM64 LKM+KALLSYMS_ALL | 中（第三方快照，本轮实测可编出 ko；未上机） |
| https://github.com/Najip/xxKSU | 每日同步 xxKSU 到 tiann main；README 说明原 backslashxx 删除、final 分支 | 中（第三方维护） |
| https://github.com/W-874/KernelSU-backslashxx | sagit（Mi 6）4.19 非 GKI 归档；保留原始历史与审查记录；不提供 alioth 资产 | 中低（谨慎归档，非 alioth） |
| https://github.com/KernelSU-Next/KernelSU-Next/tree/legacy | KernelSU-Next legacy（commit e5f5ec99，2026-11-09）；有 KSU_SYSCALL_TABLE_HOOK（4.17+，无 kprobe）与 manual hook（built-in） | 中（官方 fork 的 legacy 分支；需自行适配/测试） |
| https://github.com/SukiSU-Nova/SukiSU-Nova | 原 SukiSU-Ultra，7898 stars；4.14+ 需自行编内核；non-GKI builtin；4.19 pmd_leaf 修复 PR #1095 仍 open | 中（活跃；主要 built-in，不是 stock LKM） |
| https://github.com/Baka-SU/BakaSU | 原 ReSukiSU，2472 stars；non-GKI/GKI1 manual hook 3.4–6.18；manual 仅 built-in；non-GKI 有链接/卡屏 issue | 中（活跃；需编内核） |
| https://github.com/MiCode/Xiaomi_Kernel_OpenSource/tree/alioth-r-oss | 官方 Xiaomi 源，但 4.19.113（2021-03-19, commit 2fdca387）；vendor/alioth_user_defconfig | 高（官方），但版本不是 4.19.157 |
| https://github.com/VastCore/Android_Alioth_KernelSU/tree/HyperOS | 4.19.157 HyperOS 源（commit 71622289，2026-08-07，单 commit “Add files via upload”）；backslashxx KernelSU 子模块（原 URL 已失效）；workflow 设 LOCALVERSION=-g92c089fc2d37；built-in；代码含 path_umount/Baseband-guard 修改；1 star | 低-中（具体 alioth 4.19.157 案例但来源/改动未验证，不是 stock 精确源，无预编译 boot） |
| https://github.com/nianjiu6/k40-kernelsu-alioth | KernelSU Action（0 star）；config.env 指向 liyafe1997/kernel_xiaomi_sm8250_mod `android15-lineage22-mod`（当前 4.19.325），alioth_defconfig；KSU latest-test/v0.9.5 fallback；KSU_HOOK_MODE=kprobes（README 自述旧内核 kprobes 易导致 su 无反应，建议 manual）；built-in AnyKernel3，需 TWRP | 低（配置注释与当前源版本不一致；无成品 release 验证） |
| https://github.com/liyafe1997/kernel_xiaomi_sm8250_mod/tree/android15-lineage22-mod | Mod sm8250 源，当前 4.19.325，alioth_defconfig（MODVERSIONS/KALLSYMS_ALL/MODULE_SIG=y）；HyperOS MIUI 变体说明 | 低-中（社区 mod 内核源；非 4.19.157，MODULE_SIG 与 stock 不符） |
| https://github.com/donvito007/KernelSU_Actions_Alioth_M （及 _Nexus/_Marisa/_tHeDoN-Immen、https://github.com/donvito007/KernelSU_Action_Alioth-Nexus） | KernelSU Action 变体，宣称支持 4.19/4.14 non-GKI，built-in AnyKernel3 | 低（0–2 stars，通用模板，无 4.19.157 验证） |
| https://github.com/raystef66/InfiniR_kernel_alioth | 106 stars；分支持 12.1–16.0、ksu_next、redline-ksu；README 让运行 tiann setup.sh；内核 4.19.298–322 built-in | 中（较流行 alioth 第三方内核，但不是 stock 4.19.157，不是 LKM） |
| https://github.com/LineageOS/android_kernel_xiaomi_sm8250 | 官方 LineageOS sm8250 源；lineage-20=4.19.312、21=4.19.318、22/23=4.19.325 | 高（官方 LOS），非 HyperOS 4.19.157 |
| https://github.com/ltlly/KernelSU-alioth-4.19-research 及 https://github.com/ltlly/alioth-kernel-research 、https://github.com/ltlly/android_kernel_xiaomi_sm8250-bpf-research | 2026-04 研究：KSU v3.2.4 fork 针对 Linux 4.19-cip（LineageOS 23.2 4.19.325）、BTF/ftrace/BPF trampoline 回移、boot_a 刷写、手动补丁文档 | 低（0–2 stars，未经独立验证；目标不是 stock 4.19.157；文档中 pmd_leaf 修复与 SukiSU PR #1095 描述相符，可作技术参考，不建议直接刷） |
| https://github.com/topjohnwu/Magisk | 官方 Magisk；非 GKI 用 app patch boot.img，需解锁 BL | 高（官方通用方案；未发现 alioth 专用仓库；HyperOS 解锁限制） |
| https://github.com/bmax121/APatch 、https://github.com/bmax121/KernelPatch | 官方 APatch/KernelPatch；arm64 3.18–6.12，要求 KALLSYMS（KALLSYMS_ALL 良好）；改 boot 镜像；alioth issue #104/#146/#287 有 patch 失败/卡 logo | 高（官方项目），但 alioth 4.19.157 无成功案例，风险高 |
| 搜索结果中 `ghostlock-cve-2026-43499-4.19-alioth` 等仓库 | 宣称 bootloader locked 下 4.19 alioth 提权 exploit | 警示：不属于 KernelSU 适配、未验证、不要运行 |

### 特别说明：4.19.157 alioth 案例检索结果

- GitHub issue/仓库搜索没有找到“alioth 4.19.157 + kernelsu.ko 成品”或“4.19.157 alioth KernelSU LKM 成功”公开案例。
- 最接近的 4.19.157 alioth 实体是 `VastCore/Android_Alioth_KernelSU`（HyperOS 分支，built-in，单次上传）与 `nianjiu6/k40-kernelsu-alioth`（built-in action，指向 4.19.325 mod 源，配置注释提到 stock 4.19.157-perf-g92c089fc2d37）。二者均无独立第三方验证、无现成可下载验证过的 boot 镜像；不能视为“4.19.157 已验证”。
- 4.19 相关的公开讨论多为 K40/F3 的 APatch/KernelPatch 失败（#104/#146/#287）或其他设备的 KSU 4.19 修复（SukiSU #728、PR #1095）。ltlly 文档以 LineageOS 4.19.325-cip 为目标，不是 HyperOS stock 4.19.157。

---

## 5. “100% 适配”的真实边界

### 5.1 离线/服务器可以做到（本轮已验证部分）

- 从官方固件/stock boot 离线提取 `vmlinux`、IKCONFIG、kallsyms、vermagic、编译工具链信息。
- 核对内核配置：`MODVERSIONS=y`、`KALLSYMS_ALL=y`、`MODULE_SIG=n`、`KPROBES=n`、`FORCE_LOAD=n`、SELinux/KASLR/PLTS/SMEP 等。
- 判断符号表：哪些符号存在、哪些导出、哪些只能靠 ksuinit/ksud 绑定；静态验证 `check_symbol` 通过。
- 构建 `.ko`：匹配 vermagic 字符串（`LOCALVERSION` 注入）、生成空/匹配 `__versions`、检查 `.modinfo`/relocations/PLT/未定义符号；编译 4.19 源码。
- 构建完整内核/AnyKernel3/boot.img 并做静态校验（若源树可用）——但精确 vendor 源缺失，结构体/布局仍无法离线 100% 保证。
- 提取固件 sepolicy 离线检查 `module_load` 规则（本轮尚未做，可补）。
- 评估风险、准备恢复方案与校验和；本轮未做任何刷写/加载。

### 5.2 必须真机验证（离线无法保证）

1. `ksuinit/ksud insmod` 是否能读取/改写 `kptr_restrict` 并读到非零 `/proc/kallsyms` 地址；`init_module` 返回 0，dmesg 出现 `welcome to KernelSU`，无 panic。
2. `__versions` 空表 + vermagic 校验在设备 4.19.157 的实际 loader 是否如源码分析通过（出现 `no symbol version` 警告但成功）。
3. 59 个未导出符号的 ABI/结构体偏移在 Xiaomi vendor 内核上与 CAF 编译头文件一致（`struct module`/`cred`/`task_security_struct`/SELinux policydb 等）；任何偏移错误都可能导致崩溃/静默错乱。
4. SELinux：加载进程域是否允许 `self:system module_load`；`CAP_SYS_MODULE`；KSU 规则注入是否成功、`su` 域切换、sepolicy 版本兼容；`/sys/fs/selinux/enforce` 写入（若需）策略是否允许。
5. 钩子实际生效：arm64 branch-link/syscall-table 补丁在 stock clang 10 代码布局上是否命中；`sys_call_table` mirror/`vmap` 写 RO 页；`pmd_leaf`/页表路径；`path_umount` fallback 的 umount modules 行为；`su`、manager 识别、模块挂载/隐藏/卸载、重启后稳定性。
6. selinux_hide、adb_root、throne_tracker、preinit、manager 签名/版本（KSU_VERSION 32733 / package `me.weishu.kernelsu` / hash）与所选 manager APK 是否匹配。
7. 多场景回归：冷启动、软重启、OTA 后、SELinux enforcing/permissive、多用户、32/64 位应用、module 安装/卸载、崩溃恢复。LKM 在 KPROBES=n 下 safe mode 可能不可用。
8. 若走 built-in：boot 镜像与设备 slot/dtbo/vbmeta/AVB/压缩格式兼容、是否可开机、外设/显示/相机/指纹/DRM、recovery 与 fastboot 恢复、OTA 是否可恢复；所有变砖风险都在真机。

### 5.3 现实结论

- **离线能做到的是“候选 LKM 的编译与装载契约校验”，不是 100% 适配**。
- 在本机配置（`KPROBES=n`、`kallsyms_lookup_name` 未导出、`MODVERSIONS=y`、`FORCE_LOAD=n`、KASLR）下，**xxKSU + KernelSU ksuinit/ksud 符号绑定 + 空 `__versions`** 是逻辑上最可行的 LKM 路线；**生产可用性必须真机验证**。若真机加载失败或 SELinux/ABI 不匹配，下一个选项是 built-in boot 镜像（有解锁 BL/刷机/恢复风险），而不是强推 LKM。
- 不建议把“编译成功 / check_symbol 通过”宣传为“100% 适配”。

---

## 6. 未验证风险清单（按严重度）

1. **内核恐慌/启动卡屏**：ko 编译自 CAF 4.19.157，非 Xiaomi vendor 精确源码；模块 struct/SELinux 布局、入口代码、branch-link 修改 text 可能崩溃；KPROBES=n 无 safe mode。
2. **加载被拒**：SELinux `SYSTEM__MODULE_LOAD`、缺 `CAP_SYS_MODULE`、`kptr_restrict` 写失败、/proc/kallsyms 地址被清零、`init_module` 权限——晚加载尤其明显。
3. **版本/CRC**：空 `__versions` 依赖 4.19 源码行为；如未来内核或做法改动（提供不匹配 Module.symvers）会 `disagrees about version of symbol` 失败；无 FORCE_LOAD 兜底。
4. **符号 ABI 不一致**：59 个未导出符号在 CAF 头文件下的类型/结构可能与 stock 二进制不同；结构体成员偏移、回调和函数签名（如 `selinux_state`、`policydb`、`avc`、`security_hook_heads`、`__arm64_sys_*`）风险高。
5. **4.19 API 缺陷**：无 `pmd_leaf`/`pud_leaf`（SukiSU PR #1095 已报告 4.19 上 syscall 补丁失败致 panic）；无 `path_umount`；旧 `copy_from_user`/`strscpy` compat；`set_memory`/text patching 在 `STRICT_KERNEL_RWX` 下行为。
6. **KASLR 与地址**：硬编码地址绝对不可用；/proc/kallsyms 不同启动地址变化；模块若绕过 ksuinit 自行解析需自己处理 KASLR。
7. **SELinux/Manager 兼容**：KSU 策略版本、hide 功能、manager 身份/signature hash、ksud UAPI 版本若不匹配会功能缺失或 manager 不识别。
8. **boot 镜像/刷机风险**（如走 built-in 或 boot-LKM）：解锁 BL、HyperOS 解锁限制、AVB/dm-verity/OTA、slot_a/b、dtbo/vbmeta、压缩格式、相机/显示 MIUI 变体、错刷变砖、备份恢复要求；任何刷写都不应在本轮执行。
9. **第三方资产可信度**：Backslashxx 原仓库已删、镜像作者多；VastCore 单次 upload 源码非精确 stock；W-874 警告公开测试签名者/历史秘密；ltlly 研究仓库低星未独立复现；ghostlock 类 exploit 仓库危险，勿运行。
10. **签名**：stock `MODULE_SIG=n`，但 KernelSU 管理器 APK 校验依赖内置 EXPECTED_SIZE/HASH；自定义 manager/重打包需遵守其签名策略，不要分发带公开测试签名的构建。

---

## 7. 后续（真机验证窗口才做，且先征得同意）

离线下一步（不做设备操作）：
1. 从 HyperOS 固件 `boot.img`（若获取）解析 `ramdisk.cpio`/压缩格式、slot/AVB 信息；从 `vendor_boot`/`super` 提取 sepolicy 检查 shell/su/ksu 相关 `module_load` 规则。
2. 用 VastCore HyperOS 4.19.157 树与 stock 提取配置 diff，定位 vendor 与 CAF 结构体差异（特别 SELinux、module、cred、task、fs）；用 stock BTF（服务器有 `vmlinux.btf`）核对我们编译用头文件的 `struct` 布局。
3. 尝试用 KernelSU-Next legacy（`KSU_SYSCALL_TABLE_HOOK=y`）在同一 CAF 配置下编译第二个 ko，并比较未定义符号与 hook 路径；对比 xxKSU。
4. 离线用 `ksud`/`ksuinit` 源码 review 空 `__versions` + 符号绑定流程及 `ksud insmod` 在本机 APK 版本中的可用性；评估 boot ramdisk 注入脚本（只生成到副本）。
5. 若用户之后允许真机验证：先完整备份 boot/vbmeta/dtbo，确认解锁状态；在临时 root/测试窗口用 `ksud insmod` 观察 dmesg，随时准备重启恢复；先不刷 boot。任何刷写/重启仍需用户明确执行/批准。

---

## 8. 参考链接与环境记录

官方文档/源码：
- https://github.com/tiann/KernelSU （本地 `构建机:/root/k40adapt/tiann_KernelSU`，commit aa2bf79f，2026-12-19）
- https://github.com/tiann/KernelSU/tree/v0.9.5 （本地 `构建机:/root/k40adapt/tiann_v095`，commit b766b985）
- https://kernelsu.org/guide/how-to-integrate-for-non-gki.html
- https://kernelsu.org/guide/installation.html
- https://kernelsu.org/guide/how-to-build.html
- https://github.com/tiann/KernelSU/issues/1705, /3394, /2993, /3022, /1588, /1917
- https://github.com/tiann/KernelSU/pull/1464, /1694
- https://github.com/5ec1cff/KernelSU （本地 `构建机:/root/k40adapt/5ec1cff_KernelSU`，main commit 6a4cac03）
- https://github.com/rsuntk/KernelSU （本地 `构建机:/root/k40adapt/rsuntk_KernelSU`，commit 078583bef）
- https://github.com/Najip/xxKSU （本地 `构建机:/root/k40adapt/Najip_xxKSU`，commit 42423a37）
- https://github.com/W-874/KernelSU-backslashxx （本地 `构建机:/root/k40adapt/W-874_KernelSU-backslashxx`，commit 033b7cf9）
- https://github.com/itsshashanksp/KernelSU （本地 `构建机:/root/k40adapt/itsshashanksp_KernelSU`，commit 4f538c9）
- https://github.com/KernelSU-Next/KernelSU-Next/tree/legacy （本地 `构建机:/root/k40adapt/ksunext_legacy`，commit e5f5ec99）
- https://github.com/SukiSU-Nova/SukiSU-Nova （本地 `构建机:/root/k40adapt/suksu`，commit 4d2be92）
- https://github.com/Baka-SU/BakaSU （本地 `构建机:/root/k40adapt/bakasu`）
- https://github.com/Ylarod/ddk / https://github.com/5ec1cff/ddk

Linux 4.19 源码参考（已读）：
- https://raw.githubusercontent.com/torvalds/linux/v4.19/kernel/module.c （本地 `构建机:/root/k40adapt/linux419_module.c`；check_version、same_magic、find_sec、simplify_symbols、copy_module_from_user）
- https://raw.githubusercontent.com/torvalds/linux/v4.19/scripts/mod/modpost.c （本地 `构建机:/root/k40adapt/linux419_modpost.c`）
- https://raw.githubusercontent.com/torvalds/linux/v4.19/include/linux/vermagic.h
- https://raw.githubusercontent.com/torvalds/linux/v4.19/arch/arm64/include/asm/module.h （MODULE_ARCH_VERMAGIC "aarch64"）
- https://raw.githubusercontent.com/torvalds/linux/v4.19/kernel/kallsyms.c （kptr_restrict / CAP_SYSLOG）
- CAF msm-4.19 4.19.157 本地 `构建机:/root/k40adapt/caf-14700`（commit 363d67322d18，origin git.codelinaro.org/clo/la/kernel/msm-4.19）

alioth/第三方相关：
- https://github.com/MiCode/Xiaomi_Kernel_OpenSource/tree/alioth-r-oss （4.19.113，commit 2fdca387，2021-03-19）
- https://github.com/VastCore/Android_Alioth_KernelSU/tree/HyperOS （commit 71622289，2026-08-07；本地 `构建机:/root/VastCore_hyperos`）
- https://github.com/nianjiu6/k40-kernelsu-alioth （config.env 指向 https://github.com/liyafe1997/kernel_xiaomi_sm8250_mod/tree/android15-lineage22-mod）
- https://github.com/raystef66/InfiniR_kernel_alioth
- https://github.com/LineageOS/android_kernel_xiaomi_sm8250
- https://github.com/donvito007/KernelSU_Actions_Alioth_M
- https://github.com/ltlly/KernelSU-alioth-4.19-research
- https://github.com/ltlly/alioth-kernel-research
- https://github.com/ltlly/android_kernel_xiaomi_sm8250-bpf-research
- https://github.com/bmax121/APatch , https://github.com/bmax121/KernelPatch
- https://github.com/bmax121/KernelPatch/issues/104, /146, /287
- https://github.com/SukiSU-Nova/SukiSU-Nova/issues/728 , /pull/1095
- https://github.com/Baka-SU/BakaSU/issues/657, /388
- https://github.com/topjohnwu/Magisk

本轮离线实测命令要点见第 2 节；产物 `构建机:/root/k40adapt/ksu_test_mod/kernelsu.ko`（353 KB，sha256 `131f7a41a3cf67fc6fa716b862740bd957e920bb3cb63677dbc9726cbea55e75`），`modinfo` vermagic 已核对；`check_symbol` rc=0。本报告未进行任何手机端操作。
