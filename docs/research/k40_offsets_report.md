# Redmi K40 (alioth) 内核符号与偏移提取报告

目标：Redmi K40 / alioth，内核 `4.19.157-perf-g92c089fc2d37`
（banner：`#1 SMP PREEMPT Wed Oct 29 11:41:46 UTC 2025`，`clang version 10.0.7 for Android NDK` + GNU ld 2.27）。
全部操作只在 构建机 的离线副本上进行，未触碰手机上的任何 exploit/模块/重启/刷机行为。

## 0. 结论摘要

- 工具成功：`vmlinux-to-elf 1.3.6` 从原始 arm64 Image 恢复出带完整 kallsyms 符号表的 ELF；另用独立 Python 解析脚本复核了全部 134,893 个 kallsyms 名称与偏移。
- ELF 路径（构建机）：`构建机:/root/k40adapt/vmlinux.elf`（57,126,645 字节，`file` 识别为 ELF 64-bit LSB executable, ARM aarch64, statically linked, not stripped；sha256 `d716f8a1714751615e196b46a7217babafa8c7e7d29cc490014374089312cd0d`）。
- 链接基址：`_text = 0xffffff8008080000`（`KIMAGE_VADDR = 0xffffff8008000000`，`TEXT_OFFSET = 0x80000`；`_stext = _text + 0x800`）。
  `CONFIG_RANDOMIZE_BASE=y`，运行期地址 = 运行期 `_text` + 下表偏移。
- 符号表完整列表（构建机）：`构建机:/root/k40adapt/kallsyms_nm.txt`（134,892 行）、`构建机:/root/k40adapt/kallsyms_parsed.txt`（134,893 行，离线解析结果）。
- 关键结论：`user_fpsimd_state` 栈局部 与 旧 `rt_mutex_waiter` 的相对偏移为 **`rt_waiter = fpsimd_local + 0xE8`**（64 位 syscall 路径），与 Find X3 的 `fpsimd+0xe8` 一致。32 位 compat 路径则是 `+0x118`（见 §5.4）。

### 关键符号一览（地址 / 相对 `_text` 偏移）

| 符号 | 链接地址 | 相对 `_text` 偏移 | 状态 |
|---|---|---|---|
| `_text` | `0xffffff8008080000` | `0x00000000` | 精确 |
| `_stext` | `0xffffff8008080800` | `0x00000800` | 精确（注意与 `_text` 差 0x800） |
| `init_task` | `0xffffff800ae1bfc0` | `0x02d9bfc0` | 精确 |
| `init_cred` | `0xffffff800ae2bc28` | `0x02dabc28` | 精确 |
| `selinux_state` | `0xffffff800bb85000` | `0x03b05000` | 精确（BSS） |
| `selinux_enforcing` | `0xffffff800bb85001`（= `selinux_state+1`） | `0x03b05001` | 无独立符号；由结构布局+反汇编推断 |
| `perf_event_paranoid` | `0xffffff800ae0e234`（符号名 `sysctl_perf_event_paranoid`） | `0x02d8e234` | 符号名不同；初值 3 |
| `kallsyms_lookup_name` | `0xffffff80081a3e28` | `0x00123e28` | 精确 |
| `futex_wait_requeue_pi` | 内联于 `do_futex`，入口块 `0xffffff8008193e58`（`do_futex = 0xffffff80081932e0`） | `0x00113e58`（块）；`do_futex` 偏移 `0x001132e0` | 无独立符号（单调用点被内联） |
| `fixup_pi_state_owner` | `0xffffff8008198c78` | `0x00118c78` | 精确 |
| `fixup_owner` | 内联于 `do_futex`（`0xffffff8008194b48`）与 `futex_lock_pi`（约 `0xffffff8008196b3c`） | `0x00114b48` / `0x00116b3c` | 无独立符号（总是内联） |
| `rt_mutex_adjust_prio_chain` | `0xffffff8008150240` | `0x000d0240` | 精确 |
| `restore_fpsimd_context` | 内联于 `__arm64_sys_rt_sigreturn`（`0xffffff800808d3a8`）；局部 `fpsimd` 在 `sp+0x20` | 函数偏移 `0x0000d3a8`，copy 点 `0x0000e4dc`，调用点 `0x0000e740` | 无独立符号（被内联）；另有 `fpsimd_restore_current_state` `0xffffff8008087708`（偏移 `0x00007708`） |
| `fpsimd_update_current_state` | `0xffffff80080878c8` | `0x000078c8` | 精确 |
| `do_futex` | `0xffffff80081932e0` | `0x001132e0` | 精确 |
| `futex_requeue` | `0xffffff80081953f0` | `0x001153f0` | 精确 |
| `futex_lock_pi` | `0xffffff80081964c8` | `0x001164c8` | 精确 |
| `futex_unlock_pi` | 内联于 `do_futex`，入口块 `0xffffff8008193dfc` | `0x00113dfc` | 无独立符号（单调用点被内联） |
| `sys_call_table` | `0xffffff8009601698` | `0x01581698` | 精确（重定位表校验 `[98]`/`[139]`） |
| `__arm64_sys_sched_setattr` | `0xffffff8008103900` | `0x00083900` | 精确 |

完整逐项信息（含 helper 符号、数据区指针、验证细节）见 `k40_symbols.txt`。

## 1. 材料与完整性

- 输入 Image：`构建机:/root/k40rom/unpack/kernel`（50,579,472 字节；sha256 `42e78d66c0b4bc89e4820f19f9b19719556ae2467c8b3aa41a34438ad739fbbd`）
- kconfig：`构建机:/root/k40rom/unpack/kconfig.txt`（sha256 `b67bb3a58b699c94c808f822766a7fc7272692d64a51ae000fe9f88f86e7e3d2`）
- Image 头：`code0` 处为 arm64 Image，头字段 `text_offset = 0x80000`（offset 0x8 处 `00 00 08 00 ...`），magic `ARMd` 在 0x38。
- banner 字符串：`Linux version 4.19.157-perf-g92c089fc2d37 (builder@pangu-build-component-vendor-727090-8pdx4-w2b4x-lb74b) (clang version 10.0.7 for Android NDK, GNU ld (binutils-2.27-bd24d23f) 2.27.0.20170315) #1 SMP PREEMPT Wed Oct 29 11:41:46 UTC 2025`

## 2. 符号恢复方法与命令

### 2.1 vmlinux-to-elf

```bash
ssh <构建机>
cd 构建机:/root/k40adapt
vmlinux-to-elf 构建机:/root/k40rom/unpack/kernel 构建机:/root/k40adapt/vmlinux.elf
nm -n vmlinux.elf > 构建机:/root/k40adapt/kallsyms_nm.txt
```

要点（工具输出）：
- 找到 `kallsyms_names` @ Image offset `0x02204400`（134,893 symbols），`kallsyms_num_syms` @ `0x02204300`，`kallsyms_token_table` @ `0x023cdf00`，`kallsyms_token_index` @ `0x023ce300`，`kallsyms_markers` @ `0x023cce00`，`kallsyms_offsets` @ `0x02180600`。
- 重定位表 Image offset `0x2871e18 - 0x2b75310`（131,637 条，其中 131,611 条 `R_AARCH64_RELATIVE`/0x403），工具应用了 131,600 条。
- 工具根据重定位目标范围猜出基址 `0xffffff8008080000`，写出 ELF。
- 工具打印了通用启发式警告（"0% of offsets are negative / 100% look like absolute addresses"）。该警告针对其重定位偏移启发式，不代表 kallsyms 解析失败；基址已用下面多重证据独立确认，结果正确。
- 该工具生成的 ELF `.kernel`/`.kernel2` 内容保留 Image 的**重定位前**数据（指针槽位为 0），并保留 `.rela.dyn`（ELF offset `0x3377bc5`，大小 `0x303288`，`r_offset` 仍为链接地址、`r_addend` 为链接期目标值）。代码/符号/反汇编不受影响；若要静态读取数据指针值，需按 `.rela.dyn` 的 `r_addend`（或运行期 boot 重定位 + KASLR slide）还原。例如：
  - `init_task+0x7e0` 的重定位条目 `r_addend = 0xffffff800ae2bc28`（`init_cred`）
  - `init_task+0x7e8` 的重定位条目 `r_addend = 0xffffff800ae2bc28`
  - `sys_call_table+98*8`（`0xffffff80096019a8`）`r_addend = 0xffffff8008196c88`（`__arm64_sys_futex`）
  - `sys_call_table+139*8`（`0xffffff8009601af0`）`r_addend = 0xffffff800808d3a8`（`__arm64_sys_rt_sigreturn`）
  - `sys_call_table+8*0`（`0xffffff8009601698`）`r_addend = 0xffffff80083239d0`（`__arm64_sys_io_setup`，arm64 syscall 0）

### 2.2 独立 kallsyms 解析复核

在 构建机 上另写脚本（不依赖 vmlinux-to-elf 的符号生成）直接解码 raw Image：

- `kallsyms_num_syms` @ 0x2204300 = `0x20eed` = 134,893。
- 每个符号条目首字节为长度（带 0x80 扩展分支），其后为 token 索引；用 `kallsyms_token_table`/`token_index` 展开；名称首字符是 kallsyms 类型（`T/t/D/b/...`）。
- 134,893 条名称从 Image offset 0x2204400 一直解到 0x23ccd07（随后到 0x23cce00 为对齐填充），与 markers 表吻合。
- 偏移表为 `u32`（`CONFIG_KALLSYMS_BASE_RELATIVE=y`），地址 = `0xffffff8008080000 + kallsyms_offsets[i]`（`kallsyms_relative_base` = `_text`，首项 offset 0 即 `_text`）。
- 结果存为 `构建机:/root/k40adapt/kallsyms_parsed.txt`（134,893 行）。`nm` 输出为 134,892 行，差 1 行属工具符号表构造细节（不影响任何目标符号；所有请求符号的查找结果在两份表中一致）。

### 2.3 基址与地址正确性验证

1. `linux_banner` 符号（kallsyms offset `0x1580018`）→ 地址 `0xffffff8009600018`；Image 中 `Linux version 4.19.157...` 字符串正好位于 Image offset `0x1580018`。因 Image offset 0 对应 `_text`，确认 `_text = 0xffffff8008080000` 且偏移表正确。
2. `sys_call_table` @ `0xffffff8009601698` 的重定位条目把 [98] 指向 `__arm64_sys_futex`（arm64 syscall #98 = futex），[139] 指向 `__arm64_sys_rt_sigreturn`（#139 = rt_sigreturn），[0] 指向 `__arm64_sys_io_setup`（#0）。与 arm64 系统调用号完全一致。
3. `init_task` @ `0xffffff800ae1bfc0`：镜像数据在 `init_task+0x7f0` 处为 ASCII `"swapper"`，与 `comm` 字段吻合；`.rela.dyn` 在 `init_task+0x7e0/+0x7e8` 指向 `init_cred`，与 `real_cred/cred` 字段吻合。
4. 反汇编 `commit_creds`、`task_blocks_on_rt_mutex`、`__set_task_comm`、`fpsimd_update_current_state` 得到的结构偏移与上述字段互相吻合（详见 §4）。
5. 内存布局公式：`VA_BITS=39`、4K 页、无 KASAN → `VA_START=0xffffff8000000000`，`MODULES_VADDR=0xffffff8000000000`，`MODULES_END=0xffffff8008000000`，`KIMAGE_VADDR=0xffffff8008000000`；`_text = KIMAGE_VADDR + TEXT_OFFSET(0x80000) = 0xffffff8008080000`，与解析结果一致。

## 3. 缺失符号的原因与替代地址

全部 134,893 个 kallsyms 名称已做子串穷举搜索；下列名称确实不存在于符号表，且有明确的编译期解释（`clang 10` + `-O2` 下 static 单调用点函数被内联；4.19 代码把 SELinux/ perf 变量改名或合并进结构体）：

| 请求名 | 结论 | 替代/等价地址 | 依据 |
|---|---|---|---|
| `selinux_enforcing` | 不存在独立符号 | `selinux_state+0x1 = 0xffffff800bb85001`（offset `0x03b05001`，bool） | Xiaomi alioth 源码 `security/selinux/include/security.h`：`struct selinux_state { bool disabled; bool enforcing; ... }`，`CONFIG_SECURITY_SELINUX_DEVELOP=y`；`sel_write_enforce` 反汇编在 `0x84badec` `ldrb w22,[x21,#0x1]`、`0x84baeb4` `strb w8,[x21,#0x1]`；`sel_read_enforce` 在 `0x84bacfc` `ldrb w3,[x8,#0x1]`。`selinux_enforcing_boot`（`0xffffff800b3066f0`，偏移 `0x032866f0`）只是 `enforcing=` 启动参数的静态存储，**不是**运行期 enforcing 状态。`selinux_state` 位于 BSS，运行期值在 boot 时初始化。 |
| `perf_event_paranoid` | 名称不同 | `sysctl_perf_event_paranoid = 0xffffff800ae0e234`，offset `0x02d8e234`（int，Image 初值 3） | kallsyms 中唯一匹配；即 kernel/events/core.c 的 `perf_event_paranoid` sysctl 存储变量。 |
| `futex_wait_requeue_pi` | 被内联进 `do_futex`（静态、唯一调用点） | 入口块 `0xffffff8008193e58`（offset `0x00113e58`，`do_futex` op=11/FUTEX_WAIT_REQUEUE_PI 跳转表目标）；`rt_mutex_init_waiter(&rt_waiter)` 调用点 `0xffffff8008194400`（offset `0x00114400`） | `do_futex` 跳转表：`0xffffff800960d7fe`（op 6..12 二级表，基址 `0xffffff80081933b8`，u16×4 加法），op=7 → `0x3dfc`，op=11 → `0x3e58`。op=11 块初始化 `struct futex_q q = futex_q_init`（模板 `0x960d810`）并 `rt_mutex_init_waiter(x29-0xc8)`，随后调用 `futex_wait_setup`/`futex_wait_queue_me`/`rt_mutex_wait_proxy_lock`/`rt_mutex_cleanup_proxy_lock`，与源码 `futex_wait_requeue_pi()` 完全对应。 |
| `futex_unlock_pi` | 被内联进 `do_futex`（静态、唯一调用点） | 入口块 `0xffffff8008193dfc`（offset `0x00113dfc`，op=7/FUTEX_UNLOCK_PI 跳转表目标） | 同上跳转表；块内读取 `current`/tid、`get_user(uval, uaddr)`、`get_futex_key`、`cmpxchg_futex_value_locked`、`put_pi_state`，与源码 `futex_unlock_pi()` 对应。 |
| `fixup_owner` | 被内联（`kernel/futex.c` static） | `do_futex` 中 `0xffffff8008194b48`（offset `0x00114b48`，调用 `fixup_pi_state_owner` @ `0xffffff8008194b94`）；`futex_lock_pi` 中约 `0xffffff8008196b3c`（offset `0x00116b3c`，调用 @ `0xffffff8008196b68`） | `do_futex` 在 `0x4b4c` 起比较 `q.pi_state->owner` 与 `SP_EL0`（current），与 `fixup_owner()` 源码一致；`fixup_pi_state_owner` 独立符号见上表。 |
| `restore_fpsimd_context` | 被内联进 `__arm64_sys_rt_sigreturn`（`signal.c` static） | 见 `__arm64_sys_rt_sigreturn = 0xffffff800808d3a8`（offset `0x0000d3a8`）；局部 `user_fpsimd_state` 在 `sp+0x20` | `__arm64_sys_rt_sigreturn` 0x1570 字节，包含整个 `restore_sigframe`/`parse_user_sigframe`/`restore_fpsimd_context` 内联代码；`0xe4d0 cmp x8,#0x210`（`sizeof(struct fpsimd_context)`），`0xe4dc add x0,sp,#0x20` + `0xe4e4 mov w2,#0x200` + `0xe4fc bl __arch_copy_from_user` 复制 vregs，`0xe604/e720` 写 fpsr/fpcr，`0xe728-e734` 清 TIF_SVE，`0xe73c add x0,sp,#0x20; 0xe740 bl fpsimd_update_current_state`。另：`fpsimd_restore_current_state`（`0xffffff8008087708`，offset `0x00007708`）是 4.19 `fpsimd.c` 中导出函数，用于 TIF_FOREIGN_FPSTATE 的恢复路径，与 signal.c 的 static `restore_fpsimd_context` 是两个不同函数。 |

补充：`fpsimd_update_current_state` 反汇编显示它把 0x210 字节 memcpy 到 `current+0xde0`（`task_struct.thread.uw.fpsimd_state`），并在需要时同步 SVE（`current+0xff8` 为 `sve_state`，`+0x1000` 为 `sve_vl`）。

## 4. kconfig 与结构布局

### 4.1 相关 kconfig（来自 `构建机:/root/k40rom/unpack/kconfig.txt`）

| 选项 | 值 | 对布局/利用的影响 |
|---|---|---|
| `CONFIG_KALLSYMS` / `CONFIG_KALLSYMS_ALL` | y / y | 符号表含 static/数据符号（内联消失的除外） |
| `CONFIG_KALLSYMS_BASE_RELATIVE` | y | 偏移表为相对 `_text` 的 u32 |
| `CONFIG_SMP` | y | 结构含 pi/锁字段（正常 SMP 配置） |
| `CONFIG_PREEMPT` | y（`PREEMPT_NONE`/`PREEMPT_VOLUNTARY` 未设，`PREEMPT_COUNT=y`，`PREEMPT_RCU=y`） | 抢占式；影响调度/栈行为 |
| `CONFIG_ARM64_VA_BITS` | 39（`ARM64_VA_BITS_39=y`，48 未设）；`ARM64_4K_PAGES=y`；`ARM64_PA_BITS=48` | `_text = 0xffffff8008080000`；用户/内核栈均 4K 页配置 |
| `CONFIG_MODULES` / `CONFIG_MODVERSIONS` / `CONFIG_MODULE_SIG` | y / y / 未设（`# CONFIG_MODULE_SIG is not set`） | 无模块签名校验；CONFIG_MODVERSIONS 影响以后 KO 的导出符号 CRC（本次仅提取，不编译模块） |
| `CONFIG_DEBUG_RT_MUTEXES` | 未设 | `struct rt_mutex_waiter` 不含 `ip/deadlock_*` 字段，大小 0x50 |
| `CONFIG_DEBUG_SPINLOCK` / `CONFIG_DEBUG_MUTEXES` / `CONFIG_DEBUG_LOCK_ALLOC` / `CONFIG_PROVE_LOCKING` | 均未设（`LOCKDEP_SUPPORT=y` 仅表示架构支持，未启用 lockdep） | `raw_spinlock_t`/`spinlock_t` 为 4 字节（qspinlock），无 magic/owner/dep_map |
| `CONFIG_RT_MUTEXES` / `CONFIG_FUTEX` / `CONFIG_FUTEX_PI` | y / y / y | futex PI 路径存在 |
| `CONFIG_SECURITY_SELINUX` / `CONFIG_SECURITY_SELINUX_DEVELOP` | y / y | `selinux_state.enforcing` 字段存在；`CONFIG_SECURITY_SELINUX_DISABLE` 未设，`BOOTPARAM` 未设 |
| `CONFIG_ARM64_SVE` | y | signal 的 SVE 分支存在；但 `restore_sve_fpsimd_context` 的 `fpsimd_only` 与 `restore_fpsimd_context` 使用同一个 `sp+0x20` 栈槽（见 §5） |
| `CONFIG_RANDOMIZE_BASE` | y | 链接地址需加 KASLR slide；`_text` 相对偏移不变 |
| `CONFIG_ARM64_PAN` / `ARM64_SW_TTBR0_PAN` / `ARM64_SSBD` | y / y / y | uaccess 切换 TTBR0 代码宽；不影响偏移 |
| `CONFIG_STACKPROTECTOR` / `STACKPROTECTOR_STRONG` | y / y | 栈 canary 位于各函数 `x29-0x10`（见 §5） |
| `CONFIG_HARDENED_USERCOPY` | y（`HARDENED_USERCOPY_FALLBACK=y`） | 用户拷贝检查 |
| `CONFIG_KASAN` | 未设 | 无 KASAN 影子区，栈布局紧凑 |
| `CONFIG_THREAD_INFO_IN_TASK` | y | `current` = `SP_EL0` 指向 task_struct |
| `CONFIG_VMAP_STACK` / `CONFIG_UNMAP_KERNEL_AT_EL0` | y / y | 栈为 vmap 线程栈；KPTI trampoline |
| `CONFIG_INIT_STACK_NONE` | y | 栈变量不自动初始化（`INIT_STACK_ALL_*` 未设） |
| `CONFIG_DEBUG_LIST` | y | 链表 `__list_add_valid/__list_del_entry_valid` 校验开启（伪造链表结构时需注意） |
| `CONFIG_POSIX_TIMERS` / `CONFIG_CPU_FREQ_TIMES` / `CONFIG_AUDITSYSCALL` / `CONFIG_SYSVIPC` | y / y / y / 未设 | 影响 task_struct 前部字段布局；已由二进制反汇编核对 |

### 4.2 `task_struct` 偏移（二进制反汇编实测 + 源码对照）

源码参考：Xiaomi `MiCode/Xiaomi_Kernel_OpenSource` 分支 `alioth-r-oss`（该分支 Makefile 为 4.19.113；Image banner 为 4.19.157，两者存在小版本差异，故以二进制反汇编为准）。所取所有偏移均由反汇编直接证实，并用 `init_task` 初始化数据与 `.rela.dyn` 重定位交叉验证：

| 字段 | 偏移 | 证据 |
|---|---|---|
| `real_cred` | `0x7e0` | `commit_creds`（`0xffffff80080ef4f8`）：`ldr x19,[x20,#0x7e0]`（`old = task->real_cred`），`stlr x21,[x20,#0x7e0]`（rcu_assign_pointer(real_cred,new)）；`init_task+0x7e0` 重定位 addend = `init_cred` |
| `cred` | `0x7e8` | 同上：`ldr x8,[x20,#0x7e8]`、`stlr x21,[x8]`（+0x7e8）；`init_task+0x7e8` 重定位 addend = `init_cred` |
| `comm` (`char[16]`) | `0x7f0` | `__set_task_comm`（`0xffffff80082cb400`）：`add x0,x20,#0x7f0; mov w2,#0x10; bl strlcpy`；`__get_task_comm`（`0xffffff80082cb3a8`）：`add x1,x19,#0x7f0`；`init_task+0x7f0` = `"swapper\\0"` |
| `pi_blocked_on` | `0x8d8` | `task_blocks_on_rt_mutex`（`0xffffff8008150ee0`）：`str x21,[x20,#0x8d8]`（`task->pi_blocked_on = waiter`）、`ldr x8,[x23,#0x8d8]`；`rt_mutex_adjust_prio_chain` 同样访问该字段 |

相邻/相关字段（同样由反汇编确认，便于校验结构布局）：
`alloc_lock = 0x8b0`（4B，`__set_task_comm` 锁定）、`pi_lock = 0x8b4`（4B，`task_blocks_on_rt_mutex` 锁 `task+0x8b4`，`raw_spin_access` 也是 `+0x8b4`）、`wake_q = 0x8b8`（8B，`struct wake_q_node`）、`pi_waiters = 0x8c0`（16B `rb_root_cached`；`rb_insert_color_cached` 传 `task+0x8c0`）、`pi_top_task = 0x8d0`、`pi_blocked_on = 0x8d8`。该排布与 `include/linux/sched.h` 中 `real_cred/cred/comm... alloc_lock; raw_spinlock_t pi_lock; struct wake_q_node wake_q; struct rb_root_cached pi_waiters; struct task_struct *pi_top_task; struct rt_mutex_waiter *pi_blocked_on;` 完全一致（`DEBUG_RT_MUTEXES`/`DEBUG_SPINLOCK` 关闭使各字段保持 4/8 字节紧凑对齐）。另外 `task_struct.mm` 在 `+0x588`（`commit_creds` 中 `ldr x0,[x20,#0x588]` 后传 `set_dumpable`；`do_futex` 中 `ldr x23,[x19,#0x588]` 取 `current->mm` 作 `fixup_user_fault` 参数）。

`thread_struct` 相关：`thread.uw.fpsimd_state = 0xde0`（`fpsimd_update_current_state`：`add x0,x20,#0xde0; mov w2,#0x210; bl memcpy`，`x20 = mrs SP_EL0`），`thread.sve_state = 0xff8`，`thread.sve_vl = 0x1000`。

### 4.3 `selinux_state` / `perf_event_paranoid`

- `selinux_state` @ `0xffffff800bb85000`（offset `0x03b05000`，BSS）。`security/selinux/include/security.h`（alioth 分支）：
  ```c
  struct selinux_state {
      bool disabled;          // +0x0
      bool enforcing;         // +0x1 (CONFIG_SECURITY_SELINUX_DEVELOP=y)
      bool checkreqprot;      // +0x2
      bool initialized;       // +0x3
      bool policycap[...];
      bool android_netlink_route;
      struct selinux_avc *avc;
      struct selinux_ss *ss;
  };
  ```
  `sel_write_enforce` 反汇编 `0xffffff80084badec: ldrb w22,[x21,#0x1]`、`0xffffff80084baeb4: strb w8,[x21,#0x1]`（`x21 = fsi->state`，最终指向 `selinux_state`），确认 `enforcing` 在 `selinux_state+1`。`CONFIG_SECURITY_SELINUX_BOOTPARAM` 未设，`selinux_enforcing_boot`（`0xffffff800b3066f0`）仅保存 `enforcing=` 启动参数默认值（`CONFIG_SECURITY_SELINUX_DEVELOP=y` 时），不是当前 enforce 状态。
- `perf_event_paranoid`：kallsyms 名为 `sysctl_perf_event_paranoid` @ `0xffffff800ae0e234`（offset `0x02d8e234`，Image 初值 3，int；`__read_mostly` 变量在 `D` 区）。

## 5. `restore_fpsimd_context` / `futex_wait_requeue_pi` 栈布局反汇编

反汇编命令（在 构建机）：

```bash
llvm-objdump -d --start-address=0xffffff800808d3a8 --stop-address=0xffffff800808e918 vmlinux.elf > rt_sigreturn.asm
llvm-objdump -d --start-address=0xffffff80081932e0 --stop-address=0xffffff8008194c68 vmlinux.elf > do_futex.asm
llvm-objdump -d --start-address=0xffffff8008196c88 --stop-address=0xffffff8008196e48 vmlinux.elf
# 关键片段（见 构建机:/root/k40adapt/rt_sigreturn.asm, 构建机:/root/k40adapt/do_futex.asm）
```

### 5.1 syscall 入口栈基准相同

`el0_svc`（`0xffffff80080844c0`）→ `el0_svc_handler`（`0xffffff800809a900`，帧 `0x10`）→ `el0_svc_common`（`0xffffff800809a980`，帧 `0x40`）→ `ldr x8,[x21,w8,uxtw #3]; blr x8`（`0xffffff800809aa10/0xaa14`）调用 `sys_call_table[nr]`。所有 64 位 syscall 包装函数在同一 SP 深度被调用，记为 **E**（相对于该线程内核栈顶固定）。`syscall_trace_enter/exit` 在调用前/后执行，不改变 `blr` 时的 SP。

### 5.2 `restore_fpsimd_context`（内联于 `__arm64_sys_rt_sigreturn`）

入口 `0xffffff800808d3a8`：
```
d3a8: stp x29, x30, [sp, #-0x60]!   // sp = E - 0x60, x29 = E - 0x60
d3c4: sub sp, sp, #0x240             // sp = E - 0x2a0
```
restore_fpsimd_context 内联主体（`0xe4c0` 起大致对应源码 `restore_fpsimd_context()`）：
```
e4d0: cmp  x8, #0x210                // size == sizeof(struct fpsimd_context) == 0x210
e4dc: add  x0, sp, #0x20             // &local user_fpsimd_state
e4e4: mov  w2, #0x200                // 32 * 16 bytes vregs
e4fc: bl   __arch_copy_from_user     // copy vregs from sigframe
e604: str  w9, [sp, #0x220]          // local.fpsr  (local + 0x200)
e720: str  w8, [sp, #0x224]          // local.fpcr  (local + 0x204)
e728-e734: 原子清线程标志位 0x800000  // clear_thread_flag(TIF_SVE)
e73c: add  x0, sp, #0x20
e740: bl   fpsimd_update_current_state // 参数 = &local user_fpsimd_state
```
SVE 分支（`restore_sve_fpsimd_context` 内联的 `fpsimd_only` 路径）同样使用该栈槽：
```
e144: add x0, sp, #0x20; e14c mov w2,#0x200; e164 bl __arch_copy_from_user
e904: add x0, sp, #0x20; e908 bl fpsimd_update_current_state
```
因此：

```
fpsimd_local = sp + 0x20 = (E - 0x2a0) + 0x20 = E - 0x280
```
局部对象范围 `[E-0x280, E-0x70)`（大小 0x210；其上方 `E-0x70` 为栈 canary `x29-0x10`）。
布局：`vregs[32]` 在 `local+0x000..0x1ff`（每 16 字节一个 vreg，低 64 位在前），`fpsr @ +0x200`，`fpcr @ +0x204`，尾部 8 字节填充。
另：`fpsimd_update_current_state(state)` 会把 0x210 字节从 `state` memcpy 到 `current+0xde0`（`task_struct.thread.uw.fpsimd_state`），然后 `task_fpsimd_load`/`fpsimd_bind_task_to_cpu`。

### 5.3 `futex_wait_requeue_pi`（内联于 `do_futex`）

调用链：`__arm64_sys_futex`（`0xffffff8008196c88`）：
```
6c88: sub sp, sp, #0x70               // sp = E - 0x70
6dcc: bl  do_futex                    // do_futex 入口 sp = E - 0x70
```
`do_futex`（`0xffffff80081932e0`）：
```
32e0: stp x29, x30, [sp, #-0x60]!     // sp = E - 0xd0, x29 = E - 0xd0
32fc: sub sp, sp, #0x1c0              // 最终 sp = E - 0x290
```
`do_futex` 内联 `futex_wait_requeue_pi` 块（op=11 跳转目标 `0xffffff8008193e58`）：
```
43f8: sub x0, x29, #0xc8              // &rt_waiter
43fc: sub x21, x29, #0xc8
4400: bl  rt_mutex_init_waiter        // rt_mutex_init_waiter(&rt_waiter)
4564: sub x2, x29, #0xc8              // &rt_waiter 传给 rt_mutex_wait_proxy_lock
4570: bl  rt_mutex_wait_proxy_lock
```
所以：

```
rt_waiter = x29 - 0xc8 = (E - 0xd0) - 0xc8 = E - 0x198
```
`struct rt_mutex_waiter`（`CONFIG_DEBUG_RT_MUTEXES` 关闭）大小为 0x50：
- `tree_entry` (rb_node: `__rb_parent_color`@+0x00, `rb_right`@+0x08, `rb_left`@+0x10)
- `pi_tree_entry` (`__rb_parent_color`@+0x18, `rb_right`@+0x20, `rb_left`@+0x28)
- `task`@+0x30, `lock`@+0x38, `prio`@+0x40 (int + 4B pad), `deadline`@+0x48
（与 `task_blocks_on_rt_mutex` 中 `stp x20,x19,[x21,#0x30]`、`str w8,[x21,#0x40]`、`str x11,[x21,#0x48]` 完全一致。）

### 5.4 相对偏移计算

```
fpsimd_local = E - 0x280
rt_waiter    = E - 0x198
rt_waiter - fpsimd_local = 0x280 - 0x198 = 0xE8
```

**结论（64 位 AArch64 syscall 路径）：`old rt_mutex_waiter = user_fpsimd_state_local + 0xE8`；等价地 `user_fpsimd_state_local = rt_waiter - 0xE8`。**
与 Find X3 的 `fpsimd+0xe8` 数值相同（且两函数帧布局/偏移均由本机二进制独立推得，不是照搬）。

由于 `user_fpsimd_state` 局部被 `__arch_copy_from_user` 从用户 sigframe 的 `fpsimd_context.vregs` 拷贝并按 `fpsimd_context` magic/size 校验后由 `fpsimd_update_current_state` 处理，偏移映射到 vreg 的字节区间如下（小端，低 64 位在前）：

| `rt_mutex_waiter` 字段 | 相对 fpsimd 偏移 | 落入 `user_fpsimd_state` 区域 |
|---|---|---|
| `tree_entry.__rb_parent_color` | `+0xE8` | `vregs[14]` 高 64 位 |
| `tree_entry.rb_right` | `+0xF0` | `vregs[15]` 低 64 位 |
| `tree_entry.rb_left` | `+0xF8` | `vregs[15]` 高 64 位 |
| `pi_tree_entry.__rb_parent_color` | `+0x100` | `vregs[16]` 低 64 位 |
| `pi_tree_entry.rb_right` | `+0x108` | `vregs[16]` 高 64 位 |
| `pi_tree_entry.rb_left` | `+0x110` | `vregs[17]` 低 64 位 |
| `task` | `+0x118` | `vregs[17]` 高 64 位 |
| `lock` | `+0x120` | `vregs[18]` 低 64 位 |
| `prio` (+pad) | `+0x128` | `vregs[18]` 高 32 位（及 vregs[19] 低 32 位前 4B padding） |
| `deadline` | `+0x130` | `vregs[19]` 低 64 位 |
| （waiter 末尾 +0x50） | `+0x138` | `vregs[19]` 高 64 位（不属 waiter） |

补充（32 位 AArch32 compat 路径，若 exploit 使用 32 位进程/兼容 syscall，数值不同）：
- `__arm64_compat_sys_futex`（`0xffffff8008197680`）帧同样 `0x70`，调用同一 `do_futex` → `rt_waiter = E - 0x198`。
- `__arm64_compat_sys_rt_sigreturn`（`0xffffff800809c738`）帧 `0x30`，调用 `compat_restore_sigframe`（`0xffffff800809adc8`，帧 `0x60+0x230=0x290`，局部 `fpsimd` 在 `sp+0x10`，`fpsr/fpcr` 在 `sp+0x210/0x214`，`0xffffff800809c724 bl fpsimd_update_current_state`）→ `fpsimd_local = E - 0x30 - 0x290 + 0x10 = E - 0x2B0`，故 compat 路径 `rt_waiter = fpsimd_local + 0x118`。compat sigframe 的 vreg 内容格式与 AArch64 `fpsimd_context` 不同，若走 compat 路径需另核对 sigframe 构造。

## 6. 不确定性与风险

1. **源码与 Image 小版本不一致**：Xiaomi 开放源码分支 `alioth-r-oss` 头文件/代码为 4.19.113，而 Image banner 是 4.19.157。本报告所有符号/结构偏移结论以 Image 反汇编与 kallsyms/重定位校验为准，源码只作对照；反汇编证据链完整，字段偏移风险低。
2. **KASLR**：`CONFIG_RANDOMIZE_BASE=y`。上面地址均为链接期地址；运行期需要对 `_text` 运行时基址加偏移。若 exploit 使用固定绝对地址，会因 KASLR 失效；应使用相对 `_text` 偏移或先泄漏 `_text`。`_text`（`0xffffff8008080000`）与 `_stext`（`+0x800`）差 0x800，按基址加偏移时不要混用。
3. **符号缺失是编译内联所致**：`futex_wait_requeue_pi`、`futex_unlock_pi`、`fixup_owner`、`restore_fpsimd_context` 没有独立符号。若适配脚本仅做名字查找，会把它们判为缺失；需按 §3 的内联块地址或 `do_futex`/`__arm64_sys_rt_sigreturn` 符号加偏移定位。特别注意 `restore_fpsimd_context` 与 `fpsimd_restore_current_state` 是两个不同函数，不要混用。
4. **`vmlinux.elf` 数据未做链接期重定位**：ELF 代码/符号/反汇编可用，但 `.kernel`/`.kernel2` 中指针数据在原始 Image 中是重定位前值（0），`.rela.dyn` 保留了 `R_AARCH64_RELATIVE`。静态读指针（例如读 `sys_call_table` 或 `init_task.cred` 的具体值）需查 `.rela.dyn` 的 `r_addend` 或按运行期重定位恢复；不要直接把 ELF 里读到的 0 当作真实指针。
5. **栈布局对信号/调度路径的依赖**：`fpsimd_local` 与 `rt_waiter` 的相对偏移依赖两者都从同一线程/同一 EL0 syscall 入口（相同 E）进入，且 `restore_fpsimd_context` 由 `rt_sigreturn` syscall 触发。若通过其他入口（如 `sigaltstack`、compat、内核线程/异常返回路径）或不同编译路径，可能不同。本报告已确认 64 位路径与 compat 路径数值不同（0xE8 vs 0x118）。
6. **SVE 路径**：`CONFIG_ARM64_SVE=y`。正常 FPSIMD-only signal 走 `restore_fpsimd_context`；带 SVE 上下文的 signal 走 `restore_sve_fpsimd_context`，本机反汇编显示两条分支的 `struct user_fpsimd_state` 局部都放在 `sp+0x20`，因此偏移 0xE8 对两者相同；但 SVE sigframe 的上下文校验/大小要求更复杂，利用时应优先使用常规 FPSIMD context（magic/size=0x210）。
7. **栈 canary / 尾部 padding**：`user_fpsimd_state` 拷贝只写 0x200+8 字节有效字段，结构大小 0x210（尾部 8 字节由后续 `memcpy 0x210` 一起带到 task_struct，但在栈上 `fpsimd_context` 校验只保证 0x210 大小；局部 `sp+0x228..0x22f` 未被用户拷贝写入，仍是旧栈内容/未初始化）。若利用依赖 `vregs[19]` 之后的 `+0x138` 之外字节，需注意。
8. **未在真机验证**：按任务要求未在手机加载 exploit、未运行、未重启。上述偏移是静态离线分析结果；真机部署前建议用 `/proc/kallsyms`（若可读）或现有内核泄漏核对 `_text` 与关键符号相对偏移，再验证一次栈关系。
9. **`CONFIG_DEBUG_LIST=y`**：内联 `fixup_owner`/`rt_requeue` 路径若触发 list/rb 校验，伪造对象字段可能触发 BUG（`__list_add_valid`/`__list_del_entry_valid` 存在），相关 exploit 需考虑校验点。
10. **符号表 1 行差异**：raw kallsyms 134,893 条 vs nm 134,892 行（工具构造 symtab 时少 1 个条目），不影响任何目标符号；独立解析表已验证 134,893 条全部解码。另有 26 条 relocation 的 `r_info=0`（无关数据项），工具提示 131,600/131,637 应用数。

## 7. 产物与复现路径

本地（手机）：
- `研究目录/k40_symbols.txt`
- `研究目录/k40_offsets_report.md`

构建机：
- `构建机:/root/k40adapt/vmlinux.elf` — 恢复出的带符号 ELF（aarch64，3 segments: `.kernel`, `.kernel2`, `.bss`；含 `.symtab/.strtab/.rela.dyn`）
- `构建机:/root/k40adapt/kallsyms_nm.txt` — `nm -n vmlinux.elf` 全量 134,892 符号
- `构建机:/root/k40adapt/kallsyms_parsed.txt` — 独立 kallsyms 解析产物（地址 + 类型前缀名）
- `构建机:/root/k40adapt/do_futex.asm`、`rt_sigreturn.asm`、`futex_lock_pi.asm`、`compat_restore.asm` — 关键函数反汇编
- `构建机:/root/k40adapt/xsrc/` — 从 Xiaomi `alioth-r-oss` 拉取的相关源码文件（sched.h/cred.h/fpsimd.c/signal.c/futex.c/rtmutex.c/selinux 等）
- `构建机:/root/k40adapt/src/` — stable v4.19.157 参考源码文件

复现命令：
```bash
ssh <构建机>
cd 构建机:/root/k40adapt
vmlinux-to-elf 构建机:/root/k40rom/unpack/kernel 构建机:/root/k40adapt/vmlinux.elf
nm -n vmlinux.elf > kallsyms_nm.txt
# 独立解析与反汇编片段见报告 §2.2 / §5
grep -E ' (_text|init_task|init_cred|selinux_state|selinux_enforcing|perf_event_paranoid|kallsyms_lookup_name|futex_wait_requeue_pi|fixup_pi_state_owner|fixup_owner|rt_mutex_adjust_prio_chain|restore_fpsimd_context|fpsimd_update_current_state|do_futex|futex_requeue|futex_lock_pi|futex_unlock_pi|sys_call_table|__arm64_sys_sched_setattr)$' kallsyms_nm.txt
```
