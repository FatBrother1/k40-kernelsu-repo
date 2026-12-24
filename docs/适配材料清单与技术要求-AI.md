# 通用适配材料清单与全流程技术要求（AI 执行规范 v1.0）

> **读者**：AI 代理（执行者）。本文档是规范，不是教程；按阶段执行、按门禁（Gate）验收、按失败表处置。
> **性质**：通用型（device-agnostic）。所有目标设备相关量用 `<PLACEHOLDER>` 表示；第 9 章给出参考实例（Reference Instance, 下文简称 **RI**：Redmi K40 / alioth / 4.19.157）的实测数值，仅供对照，不得当作通用常量。
> **适用范围**：arm64 Android 设备上，基于「第三方临时 root exploit（RMOP/credpunch 类：CVE-2026-43499 GhostLock）+ KernelSU LKM（xxKSU 系）」的适配、验证、自动化与发布。

---

## 0. 阅读约定与优先级

### 0.1 记号

| 记号 | 含义 |
|---|---|
| `<REL>` | 目标内核 release 字符串（`uname -r` 的输出） |
| `<VERMAGIC>` | 模块 vermagic 整行（`<REL> SMP preempt mod_unload modversions aarch64` 形式，随内核配置变化） |
| `<TEXT>` | 内核 `_text` 链接地址（KASLR 前） |
| `<OFF_X>` | 相对 `<TEXT>` 的符号偏移（如 `<OFF_SELINUX>`、`<OFF_INITCRED>`） |
| `<SZ_X>` / `<ALIGN_X>` | 结构体大小 / 对齐（如 `sizeof(task_struct)`） |
| `⟨...⟩` | 必须由目标设备实测填充的字段 |
| `RI:` | 参考实例（K40）的实测值，仅作对照 |
| **MUST / SHOULD / MAY** | 必须 / 应当 / 可选 |
| **Gate Gn** | 阶段 n 的硬性验收门；未过门禁不得进入下一阶段 |

### 0.2 规则优先级（冲突时）

```
安全与合规约束（§7）
  > 目标设备实测真值（vmlinux 反汇编 + offsetof 测试模块 + 设备 /proc/config.gz）
    > 本规范正文
      > 目标设备厂商内核源码树
        > 第三方报告 / 其他设备的 BTF / 同版本号的其他源码树（仅参考，不得作真值）
```

### 0.3 通用执行原则（MUST）

1. **真值原则**：所有内核偏移、结构体布局、符号地址，只以「目标设备 boot.img 内的 vmlinux ELF 反汇编 + 用设备 config 编译的 `offsetof()` 测试模块」为真值；其他设备的 `vmlinux.btf`、同版本号的 CAF/通用源码树一律不得作为真值。
2. **外证原则**：每个阶段通过与否，只看外部可观测判据（文件、/proc、/sys、dmesg、进程状态、网络连通性），不采信程序自报的 "success" 文案。
3. **增量原则**：一次只改一个变量；每改一处必须能回退到上一稳定状态（重启即恢复，因为本方案全部是临时性内核态修改）。
4. **日志原则**：每个阶段必须落盘机器可读记录（命令、输出、时间、设备 boot_id/uptime、判据结果）。
5. **最小化原则**：不引入与目标无关的修改；不启用未验证的内核 hook 分支；不持久化。
6. **停机原则**：任何可能引起内核 panic / 重启的操作，必须先向用户报告命令、风险与恢复方式；**绝不自动重启设备**。

---

## 1. 目标与边界

### 1.1 目标产物（DoD 摘要）

在目标设备上，用一次 boot 内的操作链达到：

| # | 目标 | 外部判据（摘要，详见 §5） |
|---|---|---|
| 1 | 临时 root 通道 | `/sys/fs/selinux/enforce` == `0`；`rootshell -c 'id -u'` == `0`；`/proc/self/status` `Uid: 0 0 0 0`；`CapEff` 全量 |
| 2 | 心跳存活见证 | `/proc/modules` 含 `<BEAT_MOD>` `Live`；心跳日志序列递增 |
| 3 | KernelSU LKM 加载 | `/proc/modules` 含 `kernelsu` `Live`；`ksu-init.log` 完整 init 链；`init_module -> 0` |
| 4 | Manager 握手 | Manager 进程 `Seccomp: 0`；fd → `anon_inode:[ksu_driver]`；UI「工作中 / 越狱模式」；UAPI 匹配 |
| 5 | SELinux 强制模式稳定 | 修复 `selinux_state` 脏字段后 `echo 1 > /sys/fs/selinux/enforce` → `getenforce` = Enforcing；framework/netd/zygote 正常；无 oops / RCU stall |
| 6 | 自动化可重复 | 控制端（app 或脚本）可一键重跑整条链；重启后复测通过 |

**不包含**：刷机、解锁 bootloader、改分区、持久化 root、隐藏 root 对抗、非自有设备。

### 1.2 适用边界

- 内核：arm64，4.19 系（RI 为 4.19.157）；4.14 / 5.4 / 5.10 等可参照，但**所有偏移、栈几何、hook 位置必须按 §3–§4 重算**。
- 漏洞：`remove_waiter()` 的 `current` 误用（CVE-2026-43499）必须存在于目标内核；若已含修复（如 `pi_state_update_owner` 补丁或上游修复 `3bfdc63936dd`），**终止**，该载荷不可用。
- 模块：目标内核 `CONFIG_MODVERSIONS=y` 时走 `absloader`（SHN_ABS 重写）路径；若内核支持正常符号导出则可简化，但**不得**假设。
- Manager：KernelSU 派生 Manager 的 UAPI 与模块 `KSU_VERSION/UAPI` 必须匹配；签名必须在模块 `is_manager_apk()` 白名单内。

---

## 2. 术语表（AI 对齐用）

| 术语 | 定义 |
|---|---|
| Target / 目标设备 | 待适配的 Android 手机（arm64） |
| Boot image / `boot.img` | 含内核与 ramdisk 的分区镜像；内核 ELF 可从其中提取（`<DEVICE_KERNEL_ELF>`） |
| `vmlinux.elf` | 从 boot.img 提取的未压缩内核 ELF（含符号/节头，RI 中 57,126,645 B） |
| Payload / 载荷 | 第三方 APK 解密后的 stage-1 tar（含 exploit、root 通道、参考 KernelSU 模块） |
| Exploit | `credpunch`：利用 PI-futex `remove_waiter` 悬空 waiter 的内核写原语程序 |
| root 通道 | exploit 提权后 fork 出来的 `rootshelld`（监听 `<TMP>/rksh.sock`）+ 客户端 `rootshell -c '<cmd>'` |
| Loader | `absloader`：freestanding aarch64 程序，读 `/proc/kallsyms`，把 `.ko` 的未定义符号改写为 `SHN_ABS` 后调 `init_module(105)` |
| LKM | 目标内核的 KernelSU 可加载模块（`<KSU_KO>`） |
| Gate 门控 | 模块参数位掩码（RI 为 `k40_skip`），置位 = 跳过该 init 步骤；RI 生产值 `k40_skip=2` |
| `k40fix` 类模块 | 修复被 exploit 的非对齐写弄脏的 `selinux_state` 字段（重算 `policycap[]` / `android_netlink_*` / `checkreqprot` / `initialized`）的修复模块 |
| Heartbeat | 心跳见证模块：周期性写 `<TMP>/<beat>.log`，用于判断内核是否仍存活 |
| `offsetof` 测试模块 | 用设备内核树 + 设备 config 编译、在设备上加载后导出结构体偏移的模块 |
| UAPI | KernelSU 内核模块与 Manager/ksud 之间的接口版本号 |
| `is_manager_apk()` 白名单 | 模块内硬编码的 Manager APK 签名证书 SHA-256 列表 |
| 命名空间/挂载命名空间 | Android 每个 app 的 mount namespace（`/data/user/0` 只绑定自身目录；allowlisted app 的 ns 里可能由 sucompat 挂出 `/system/bin/su`） |
| 外部可观测 | 不依赖被测程序自报的状态：`/proc`、`/sys`、`dmesg`、文件系统、进程、网络 |

---

# Part A — 适配工作所需材料清单

> 规则：清单中每项材料必须登记 **ID / 名称 / 来源 / 获取命令 / 大小 / 校验（md5 或 sha256）/ 用途 / 验收判据 / 是否可公开**。
> 第三方专有二进制（RMOP 载荷：`credpunch`/`rootshell`/`rootshelld` 等）**不得**进入公开仓库；只能放本地交付目录或 Release 附件，并在 NOTICE 说明。

## A.1 目标设备与固件材料（D）

| ID | 材料 | 获取方式 / 命令 | 用途 | 验收判据 |
|---|---|---|---|---|
| D1 | 设备身份信息 | `getprop ro.product.model ro.product.device ro.build.fingerprint ro.build.display.id ro.build.version.release ro.build.version.sdk`；`uname -r`；`cat /proc/version` | 确认目标设备与内核 | `<REL>` 与适配目标一致；记录 model/device/fingerprint/sdk |
| D2 | 内核 ELF（`vmlinux.elf`） | 从全量 ROM（`payload.bin` → `boot.img`）提取：`magiskboot unpack boot.img` → `kernel`；或用设备 `boot.img` 的 `kernel` 段 | 偏移真值来源、符号表、KASLR 签名 | ELF 可被 `llvm-objdump -d` 反汇编；`linux_banner` 的编译时间/版本与 `uname -v` 一致 |
| D3 | 设备内核配置 | `adb shell 'cat /proc/config.gz' > config.gz; gzip -dc config.gz > device.config` | 编译模块的 `.config`；检查关键 CONFIG | 关键项见 §4 Phase 1 表；`CONFIG_LOCALVERSION` 与 `<REL>` 一致 |
| D4 | 符号表 / kallsyms | 设备 `/proc/kallsyms`（需 `kptr_restrict=0` 或从 ELF 用 `nm`/`readelf`）；`nm vmlinux.elf > kallsyms_nm.txt` | 符号偏移、KASLR 签名表、absloader 解析 | 符号数 > 10 万；关键符号（`_text`、`init_task`、`init_cred`、`selinux_state` 等）存在 |
| D5 | 设备运行时快照 | `cat /proc/sys/kernel/perf_event_paranoid`、`cat /sys/fs/selinux/enforce`、`cat /sys/fs/selinux/checkreqprot`、`cat /proc/sys/kernel/kptr_restrict`、`cat /proc/modules`、`cat /proc/cpuinfo`、`mount`、`cat /sys/fs/selinux/policy_capabilities/*` | 判定可用路径与基线 | 记录基线；`perf_event_paranoid` 必须为 `-1` 或 `-2`（RI 为 `-1`）；否则 perf 泄漏不可用 |
| D6 | 固件只读文件 | 从 ROM 的 `system.img`/`vendor.img`/`system_ext.img` 挂载或解包：`init.rc`、`plat_sepolicy.cil`、`build.prop` | 验证 perf_event LSM / init 属性 / shell 域策略 | 找到 `sys.init.perf_lsm_hooks` 规则链与 shell `perf_event` allow（或目标设备等效机制） |
| D7 | 设备调试通道 | 无线调试配对（`adb pair <IP>:<PAIR_PORT> <PAIR_CODE>` → `adb connect <IP>:<PORT>`）；或 Shizuku 13.x（`shizuku_server` 以 uid 2000 运行） | 执行 uid 2000 shell 命令 | `adb shell id` → `uid=2000(shell)`；Shizuku 已授权本应用 |
| D8 | 恢复条件 | 用户手动重启设备；数据备份；测试窗口约定 | 内核 panic / 失联时恢复 | 用户明确同意在设备上测试、能手动重启 |

## A.2 内核源码、工具链与构建环境（K）

| ID | 材料 | 获取方式 / 要求 | 用途 | 验收判据 |
|---|---|---|---|---|
| K1 | **厂商内核源码树**（与目标内核匹配） | 设备厂商开源仓库中与 `<REL>` 同版本、同平台的分支（RI：Xiaomi `MiCode/Xiaomi_Kernel_OpenSource` 的 `munch-s-oss` 分支 4.19.157；注意 `alioth-r-oss` 是 4.19.113，不匹配；`caf-14700` 的 `task_struct` 少 8 字节，**禁止**） | 编译 LKM；生成 offsetof 真值 | 用设备 `.config` 跑 `olddefconfig` 后，厂商配置项保留（如 `CONFIG_PERF_CRITICAL_RT_TASK=y`、`CONFIG_SF_BINDER=y`）；`offsetof` 测试模块的值与 vmlinux 反汇编一致 |
| K2 | 设备 `.config` | 见 D3；固定 `CONFIG_LOCALVERSION="<LOCALVERSION>"` 并关闭 `CONFIG_LOCALVERSION_AUTO` | 模块编译配置 | `olddefconfig` 后关键项不变；无 `-dirty` |
| K3 | 源码树补丁 | 例：`munch-selinux-getneigh.patch`（把设备内核有而树里缺的字段补回，见 §4 Phase 6） | 修正结构体布局 | 补丁后 `sizeof(struct policydb)`、`selinux_ss.policy_rwlock` 等与设备反汇编一致 |
| K4 | 工具链 | `clang-10`（Android clang `r377782d`，10.0.6）或厂商对应版本；`aarch64-linux-gnu-ld` 等 binutils；宿主 `gcc`；`make`、`python3`、`patch`、`gzip`、`strings`、`md5sum`、`git`、`curl` | 编译模块/加载器/生成头文件 | `clang-10 --version` 可用；**不要**用更新 clang 编译 4.19 模块（老编译选项可能报错，且改变布局风险） |
| K5 | 构建主机 | x86_64 Linux，≥ 5 GB 磁盘（源码树 ~1 GB + 输出），≥ 8 GB 内存，`-j$(nproc)` | 执行构建 | 能完整跑通 `build-k40-module.sh`（或等效脚本） |
| K6 | 符号/ELF 工具 | `llvm-objdump`/`aarch64-linux-gnu-objdump`、`readelf`、`nm`、`strings`、`check_symbol`（未定义符号检查脚本） | 反汇编取证、符号检查 | 每个偏移都有反汇编行号证据 |

## A.3 第三方载荷与拆解材料（P）

| ID | 材料 | 获取方式 / 说明 | 用途 | 验收判据 |
|---|---|---|---|---|
| P1 | RMOP 类 APK 及解包材料 | 第三方 APK（RI：`RMOP-FindX3-32715-v1.10.apk`）；`libguard.so`；容器文件 `f.bin`；APK 签名证书 DER 的 SHA-256 | 容器解密 | 记录 APK 版本、证书 SHA-256、`f.bin` 大小 |
| P2 | KSU2 容器解包脚本与记录 | `payload/ksu2_unpack.py`；容器格式见 §4 Phase 3 | 还原 stage-1 tar | 输出 `TAG MATCH`；解密产物 SHA-256 与记录一致 |
| P3 | stage-1 tar 清单 | 解包后的 8 个文件（`credpunch`/`rootshell`/`rootshelld`/`libksud.so`/`ksu32715.ko`/`rootspawn.ko`/`run-<device>.sh`/`ksu-install-*.sh`）及各自 md5/大小 | 分析 exploit、参考模块 | 每个文件有 md5；`credpunch` 等带调试信息（Ghidra 可读） |
| P4 | credpunch 静态分析表 | 函数表、`GL_*` 环境变量全表（RI 共 70 个）、写计划 kind 0–5、硬编码偏移表、反调试/校验逻辑 | 移植依据 | 每个环境变量/硬编码偏移有代码或反汇编证据 |
| P5 | 补丁脚本与补丁后二进制 | `payload/patch-credpunch.py`（按目标设备 `pi_blocked_on` 等偏移搜索替换） | 生成目标设备版 `credpunch` | 补丁后 md5 与记录一致；反汇编验证两条 MOVZ 指令编码 |
| P6 | KASLR 签名表生成器与产物 | `docs/research/gen_sigfile.py`（从目标 kallsyms 生成函数区间表 `<sigfile>`，RI：`k40.sig` 46 行/777 B） | `perf_text_base()` 的 KASLR base 投票 | 签名区间数 ≥ 20；在设备上命中率可复现 |
| P7 | 设备运行配置脚本 | `run-<device>.sh`：全部 `GL_*` 环境变量（见 §4 Phase 4） | 驱动 exploit | `sh -n` 通过；每项 env 与 credpunch 读取逻辑一致 |
| P8 | 阶段脚本 | `k40-stage.sh` 类：拷贝文件到 `/data/local/tmp`、启动 `run-<device>.sh`、等待判据（enforce=0 / ready 文件 / rootshell uid 0）、失败时 dump 日志 | 一键提权入口 | 见 §5 判定标准 |

## A.4 KernelSU 组件材料（S）

| ID | 材料 | 获取方式 / 说明 | 用途 | 验收判据 |
|---|---|---|---|---|
| S1 | KernelSU 派生源码 | 选定 fork 的 `kernel/` 源码（RI：Najip/xxKSU `42423a3`，GPL-2.0） | LKM 基础 | 许可证文件在；版本号/UAPI 明确 |
| S2 | 改造后的 LKM 源码树 | `ksu_k40_safe/` 类：门控位掩码、checkpoint 日志、LSM hooks、syscall hooks、seccomp 处理、`k40fix` 等 | 编译目标模块 | 源码改动清单可列出；`KSU_VERSION`/`UAPI` 与 Manager 匹配 |
| S3 | 辅助模块源码 | 心跳模块（`k40beat/`）、修复模块（`k40fix/`）、`offsetof` 测试模块（`offtest/`）、最小验证模块（`hello/`） | 见证、修复、取证 | 每个模块能独立编译；vermagic 一致 |
| S4 | 加载器 | `loader/loader.c` + `absloader`（freestanding aarch64） | 加载未导出符号的 `.ko` | 输出 `undef=N exported=E patched=P missing=0`；`init_module -> 0` |
| S5 | Manager APK | 与模块 UAPI/版本/签名白名单匹配的 Manager（RI：xxKSU `v3.3.1-xx-20261207-42423a37`，32762，UAPI 6，证书 SHA-256 `4359c171…`） | 用户态管理端 | 安装后 `Crowning manager: uid=…`；进程 `Seccomp: 0`；`ksu_driver` fd；UI「工作中」 |
| S6 | 构建脚本与校验清单 | `build/build-k40-module.sh`、`build/munch-selinux-getneigh.patch`、`build/checksums-payload.txt` | 一键复现构建 | 脚本执行后产物 md5 与清单一致 |

## A.5 自动化与控制端材料（A）

| ID | 材料 | 说明 | 验收判据 |
|---|---|---|---|
| A1 | 设备端 helper 脚本 | 如 `k40ctl.sh`：`status / escalate / heartbeat / ksu / fix / enforce / manager / probe`；幂等；判定用 `id -u`（见 §6 失败表 F7） | 每个子命令返回码与输出可被上层解析 |
| A2 | 控制端 app（可选） | Android app（RI：`com.fatbrother1.k40root` v1.0.0，COUI 2.3.0）：本机模式（本机 Shizuku uid 2000 直接跑 helper）/ 主机模式（Shizuku 启动内置 adb server → `adb connect`） | 本机模式无需 IP/端口；8 阶段状态机；日志；确认对话框 |
| A3 | 内置 adb bundle（主机模式） | Termux adb aarch64 + 依赖库 + 占位 adbkey（**不得**用作者真实 adbkey） | 部署到 `/data/local/tmp/<dir>`，uid 2000 可执行 |
| A4 | Shizuku APK | 13.x；安装后在目标设备启动服务（uid 2000 或 root）并授权本应用 | `shizuku_server` 以 shell uid 2000 运行 |
| A5 | 发布与脱敏材料 | `SHA256SUMS.txt`、NOTICE/SECURITY、脱敏清单（IP、端口、配对码、adbkey、主机名、构建机路径） | 公开仓库无敏感信息；第三方二进制不入 git |

## A.6 材料齐套验收（Gate G0.5）

进入 Phase 1 前，检查表必须全部为 ✅：

```
[ ] D1-D8 已登记并记录设备身份与内核 <REL>
[ ] K1 源码树已选定，版本与 <REL> 一致（有证据：Makefile 版本 + olddefconfig 后配置）
[ ] K4 工具链已就位，clang 版本已记录
[ ] P1-P3 载荷已解包（TAG MATCH），stage-1 tar 8 个文件 md5 已登记
[ ] P4 硬编码偏移表已填满（每个 GL_* 偏移有值或明确"未用"）
[ ] S1-S5 版本/许可证/UAPI/签名已登记
[ ] §7 安全约束已向用户确认；设备可手动重启；数据已备份
```

---

# Part B — 适配过程技术要求（全流程）

> 每个 Phase 输出一份机器可读记录：`{phase, inputs, commands[], outputs, gate_result, evidence_paths[], timestamp, boot_id, uptime}`。
> **未过 Gate 不得进入下一 Phase。**

## Phase 0 — 立项、安全边界与基线

**目的**：确定范围与合规边界，建立基线快照。
**MUST**：
- P0.1 确认用户为设备所有者/获授权；确认测试窗口；确认设备可手动重启。
- P0.2 记录设备身份（D1）与基线（D5）：`<REL>`、`/proc/version`、enforce、perf_event_paranoid、kptr_restrict、/proc/modules、mount、CPU features。
- P0.3 明确**禁止项**（§7）：不刷机、不解锁 BL、不持久化、不自动重启、不对外分发第三方二进制。
- P0.4 设定回退：任何阶段失败 → 用户手动重启设备（临时状态全部消失）。

**Gate G0**：D1/D5 已落盘；用户授权与重启能力已确认。

---

## Phase 1 — 设备取证（Device Truth Collection）

**目的**：拿到「目标设备是什么」的硬事实，决定哪些路径可用。
**输入**：D1、D3、D5、D6。
**MUST 步骤**：

1. 记录身份：`model / device / fingerprint / Android release+sdk / uname -r / /proc/version / build time / compiler`。
2. 提取 `config.gz` 为明文并检查关键 CONFIG（下表）。
3. 检查 perf 泄漏路径是否可用：
   - `cat /proc/sys/kernel/perf_event_paranoid` → MUST 为 `-1` 或 `-2`（RI: `-1`）。
   - 若不满足：检查 `init` 的 `TestPerfEventSelinux` 逻辑 → `sys.init.perf_lsm_hooks=1` → `init.rc` 写 `perf_event_paranoid -1` 的链路；检查 `plat_sepolicy.cil` 中 `(allow shell self (perf_event (open kernel read write)))`；检查 `security.perf_harden` 条件是否覆盖。若目标设备机制不同，记录实际值并评估 `perf_text_base()` 是否仍可用。
4. 记录 `enforce`、`checkreqprot`、`kptr_restrict`、`/proc/modules`（基线模块）、`/sys/fs/selinux/policy_capabilities/*`。
5. 记录 SELinux 域：`id`（uid 2000, `u:r:shell:s0`）与可用通道（adb shell / Shizuku）。

**关键 CONFIG 检查表（RI 值，目标设备需逐项记录）**：

| CONFIG | 期望 | 影响 |
|---|---|---|
| `CONFIG_ARM64` + `ARM64_VA_BITS=39` | y | 地址空间/偏移推导 |
| `CONFIG_PREEMPT` / `CONFIG_SMP` | y | vermagic、栈几何 |
| `CONFIG_RANDOMIZE_BASE` | y | 需要 KASLR 泄漏 |
| `CONFIG_THREAD_INFO_IN_TASK` | y | `thread_info.flags` 在 task_struct 偏移 0 |
| `CONFIG_FUTEX_PI` / `CONFIG_RT_MUTEXES` | y | exploit 前提 |
| `CONFIG_KALLSYMS_ALL` | y | absloader 可解析未导出符号 |
| `CONFIG_MODVERSIONS` | y | 需 absloader SHN_ABS 重写（空 `__versions` 可行） |
| `CONFIG_MODULE_SIG` / `CONFIG_MODULE_SIG_FORCE` | 未设/非强制 | 否则未签名模块被拒 |
| `CONFIG_KPROBES` | 未设（RI） | 无法用 kprobe 取 `kallsyms_lookup_name` |
| `CONFIG_SECURITY_SELINUX` / `CONFIG_SECURITY_SELINUX_DEVELOP` | y | permissive 可写 |
| `CONFIG_SECURITY_PERF_EVENTS_RESTRICT` | y（RI） | 依赖 init 的 perf_lsm 逻辑放开 |
| `CONFIG_DEBUG_RT_MUTEXES` | 未设 | qspinlock 大小 / 无 lockdep |
| 厂商字段项（如 `CONFIG_PERF_CRITICAL_RT_TASK`、`CONFIG_SF_BINDER`） | 与设备一致 | 决定 `task_struct` 布局 |

**Gate G1**：设备身份 + 基线快照 + CONFIG 检查表 + perf 路径结论已落盘；若 `perf_event_paranoid >= 0` 且无替代泄漏路径 → 记录阻塞原因并停止（不得盲目继续）。

---

## Phase 2 — 内核镜像、符号与偏移真值

**目的**：建立「偏移真值表」，它是后续所有代码的基石。
**输入**：D2（vmlinux.elf）、D3（config）、K1（源码树）。
**MUST 步骤**：

1. 从 ROM 的 `boot.img` 提取内核 ELF；验证 `linux_banner` 与 `uname -v` 一致（同一次构建）。
2. 生成符号表：`nm vmlinux.elf > kallsyms_nm.txt`；提取关键符号相对 `<TEXT>` 的偏移。
3. **反汇编取证**（每个偏移至少一条指令级证据）：
   - `task_struct.cred` / `real_cred`：`commit_creds`、`__arm64_sys_getuid`（`ldr x8,[sp_el0,#OFF]`）。
   - `task_struct.comm`：`__set_task_comm` 的 `strlcpy(x20+0x7f0,...)`。
   - `task_struct.pi_blocked_on`：`remove_waiter` / `task_blocks_on_rt_mutex`（`str xzr,[x20,#...]`）。
   - `task_struct.sighand` / `seccomp` / `parent`：`__lock_task_sighand`、`__secure_computing`、`__arm64_sys_getppid`。
   - `sizeof(task_struct)` / align：`fork_init` 的 `kmem_cache_create_usercopy(size=..., align=...)`。
   - `cred` 布局：`uid`、`cap_permitted`、`cap_effective`、`security`、`user_ns`。
   - `policydb` / `selinux_ss` / `selinux_state`：`security_load_policy`（`add x0,x8,#<policy_rwlock>`、`ldr w9,[x8,#<latest_granting>]`）、`policydb_read`（`memset` 大小、`symtab_init` 起点）、`security_load_policycaps`（`policycap[i]` 写 `state+4+i`、`android_netlink_route/getneigh` 在 `state+0xa/+0xb`、`policydb.policycaps` ebitmap 在 `ss+0x1c0`）。
   - 文本基址与全局符号：`_text`、`init_task`、`init_cred`、`selinux_state`、`selinux_enforcing_boot`、`sysctl_perf_event_paranoid`。
   - KASLR 签名候选：`do_page_fault`/`handle_mm_fault`/`do_mem_abort`/`mmap`/`munmap`/`clear_page`/`__set_task_comm` 等函数区间。
   - 栈几何：`futex_wait_requeue_pi` 的 `rt_waiter` 偏移（`x29-0xc8` 等）与 `__arm64_sys_rt_sigreturn` 的 `restore_fpsimd_context` 局部 `user_fpsimd_state` 偏移，计算 `waiter - fpsimd`（RI: `0xe8`）。
4. **offsetof 测试模块**：用 K1 + 设备 config 编译 `ksu/offtest/off.c`，加载后读取 `.data` 值与反汇编逐项比对；两者不一致时以反汇编为准并修正源码树（说明树/配置不匹配）。
5. 产出《偏移真值表》（机器可读，含字段/值/证据/双源确认）。

**禁止**：
- 使用其他设备的 `vmlinux.btf`（RI 中曾发现一份 6.x 的 BTF 混入，字段 `uclamp`/`user_cpus_ptr` 完全不匹配）。
- 仅凭源码树编译结果下结论而不与 vmlinux 反汇编交叉验证。

**Gate G2**：每个 `<OFF_*>`、`<SZ_*>` 有 ≥ 2 个独立证据源（反汇编行 + offsetof 模块/符号表）；冲突项已解决并记录。

---

## Phase 3 — 载荷容器还原与静态分析

**目的**：把第三方 APK 的加密载荷还原为可分析的 stage-1 tar，并建立 exploit 的行为模型。
**输入**：P1。
**MUST 步骤**：

1. **KSU2 容器格式**（通用字段，见 RI 实现）：
   - 头部 85 字节：`0x00` 魔数 `KSU2`；`0x04` flags（bit0 设备绑定、bit1 绑定对象 0=android_id/1=serial）；`0x05` bind[32]；`0x25` nonce[12]；`0x31` 体长度 LE u32；`0x35` tag[32]；`0x55` 密文体（ChaCha20）。
   - 密钥派生（`libguard.so` 中常量 A、B；全部标记为 SHA-256 标准 IV）：
     ```
     sig  = SHA256(APK 签名证书 DER)
     h1   = SHA256(A || sig || B || "blob-v2" || bind)
     h2   = SHA256(h1 || "mac")
     tag  = HMAC-SHA256(key = h2, data = header[0:53] || 密文体)
     body = ChaCha20(key = h1, nonce = header[37:49], counter 从 1 开始) XOR 密文体
     ```
   - 校验：`tag` 必须 MATCH；否则停止并检查 APK 证书/版本。
   - 反调试检查（如 `TracerPid`、`/proc/self/maps` 含 frida/gadget/sandhook 等）记录在案；解密脚本是静态复现，不受影响。
2. 解包出 stage-1 tar（脚本 + tar.gz）；列出 8 个文件（exploit、root 通道、参考 KernelSU 组件、脚本）及 md5/大小。
3. **credpunch 静态分析**（用 Ghidra/objdump，带调试信息）：
   - 函数表（main/waiter/main_loop/perf 泄漏/`perf_text_base`/`perf_find_task`/`waiter_fn`/`punch`/payload 阶段）。
   - 全部 `GL_*` 环境变量表（名称、默认值、用途、是否被二进制读取）。
   - 写计划 kind 0–5 的语义（见 §4 Phase 4 表）。
   - 硬编码偏移/常量清单（`pi_blocked_on` 收尾清理值、`GL_IDENT` 的 comm 偏移、栈 Δ、`GL_SLOTSTEP` 等）。
   - 设备门禁逻辑（如 `GL_FORCE`）与信息泄漏逻辑（perf）。
4. 写出补丁脚本：按指令编码/模式搜索目标偏移（不要硬编码文件偏移，除非已验证唯一），生成目标设备版二进制并记录 md5。
5. 生成 KASLR 签名表 `<sigfile>`（从目标 kallsyms 的函数区间；RI: 46 行）。

**Gate G3**：`TAG MATCH`；8 文件 md5 登记；`GL_*` 表完整；补丁后二进制 md5 可复现；`<sigfile>` 生成成功。

---

## Phase 4 — 漏洞原语移植（credpunch 适配）

**目的**：把第三方 exploit 的「设备相关常量」替换为目标设备值，并理解每一笔内核写的落点。
**输入**：G2 偏移表、G3 分析表。

### 4.1 漏洞成立性验证（先做，失败即终止）

- 反汇编目标内核 `remove_waiter()`：确认仍为旧实现（`mrs x20, sp_el0` 取 `current`，随后清 `current->pi_blocked_on`），**没有**使用 `waiter->task`。
- 确认 `pi_state_update_owner`（CVE-2021-3347 修复）是否存在——存在不影响本漏洞；但若 `remove_waiter` 已改为 `waiter->task`（或含上游修复 `3bfdc63936dd`），**终止**。
- 确认 `CONFIG_FUTEX_PI=y`、`CONFIG_RT_MUTEXES=y`、`CONFIG_PREEMPT=y`。

### 4.2 触发链（通用描述）

1. `FUTEX_WAIT_REQUEUE_PI` 在 waiter 线程内核栈构造 `rt_waiter`；`FUTEX_CMP_REQUEUE_PI` 触发 `remove_waiter()` 的 `current` 误用 → `task->pi_blocked_on` 悬空指向已返回/复用的内核栈 waiter。
2. waiter 线程收 SIGUSR1，handler 把 0x200 字节假 waiter 描述符写入 sigframe 的 FPSIMD vregs；`rt_sigreturn` 的 `restore_fpsimd_context()` 把 vregs 拷回内核栈局部 `user_fpsimd_state`，覆盖悬空 waiter。
3. 主/owner 线程对 waiter 线程 `sched_setattr(policy=3, nice=phase+5)` 触发 `rt_mutex_adjust_prio_chain` → `rb_erase` 写原语。
4. 写原语 kind 表（`rb_parent_color` / `rb_left` / 落点）：

| kind | 描述符设置 | 实际写落点（通用） | 用途 |
|---|---|---|---|
| 0 | `+0xe8 = base-8+off`, `+0xf8 = 0` | `*(base+off) = 0`（8 字节清零） | 清 `pi_blocked_on`、`GL_ZEROOFF` |
| 1 | `+0xe8 = base+<OFF_SCRATCH>`, `+0xf8 = base+<OFF_CRED/REALCRED>` | `task->cred = &init_cred`（附带写 `init_cred+8` = `task+cred_off`，破坏 `init_cred.gid/suid` 两个 u32，不影响 uid/euid/fsuid/cap） | 换 cred |
| 2 | `+0xe8 = base+off-8`, `+0xf8 = 0` | 同 kind 0 | 清变量（如 `selinux_enforcing_boot` 类） |
| 3 | `+0xe8 = base+<OFF_SELINUX>`, `+0xf8 = +1` | 把 `base+<OFF_SELINUX>` 指针**非对齐写**到 `selinux_state+1` → `enforcing=0`；附带写 `selinux_state+8` | permissive（**会弄脏相邻字节**，见 Phase 7） |
| 4 | `+0xe8 = base+<OFF_INITCRED>-8`, `+0xf8 = lVar14` | bump | 未用 |
| 5 | `+0xe8 = value`, `+0xf8 = base+addr` | 任意 8 字节写 `*(base+addr)=value`，附带到 `value+8` | `GL_WRITE`，本次未用 |

**MUST**：每个 kind 的落点必须用目标设备的 `struct` 偏移验证（尤其 kind 1 附带写与 kind 3 的相邻字节）；写入前确认 `selinux_state` 所在页非只读（`.bss` 可写）。

### 4.3 设备相关常量替换清单（逐项，MUST 全部给出目标值）

| 符号 | 占位符 | 来源 | RI 值（K40） |
|---|---|---|---|
| `task_struct.cred` | `<OFF_CRED>` | G2 | 0x7e8 |
| `task_struct.real_cred` | `<OFF_REALCRED>` | G2 | 0x7e0 |
| `task_struct.comm` | `<OFF_COMM>` | G2 | 0x7f0 |
| `task_struct.pi_blocked_on` | `<OFF_PIBO>` | G2 | 0x8d8 |
| `sizeof(task_struct)` | `<SZ_TASK>` | G2 | 0x1140（align 0x40） |
| `init_task` | `<OFF_INITTASK>` | G2 | 0x2d9bfc0 |
| `init_cred` | `<OFF_INITCRED>` | G2 | 0x2dabc28 |
| `selinux_state` | `<OFF_SELINUX>` | G2 | 0x3b05000 |
| scratch 区 | `<OFF_SCRATCH>` | G2（`.bss` 空闲区） | 0x3b05800（selinux+0x800） |
| 采样函数窗口 | `<OFF_STC>`, `<STC_REG>`, `<WINLEN>` | G2（`__set_task_comm` 附近） | 0x24b400, 20, 0x100 |
| 栈几何 | `<WAITER_DELTA>` | G2 | 0xe8 |
| 文本基址 | `<TEXT>` | G2 | 0xffffff8008080000 |

### 4.4 补丁与脚本

1. 打补丁：把 `credpunch` 收尾清理的 `pi_blocked_on` 硬编码（RI: `mov w9,#0x8e8` / `mov w1,#0x8e8` → `#0x8d8`，编码 `0x52811d09/0x52811d01` → `0x52811b09/0x52811b01`，文件偏移 `0x1ec8c/0x1ec90`）替换为 `<OFF_PIBO>`；记录补丁后 md5。
2. 写 `run-<device>.sh`（RI 等价配置，占位符替换为目标值）：
   ```
   GL_ATTR=cred GL_AUTO=1 GL_PERM=1 GL_RCRED=1 GL_RETRY=2
   GL_FORCE=1
   GL_CROFF=<OFF_CRED> GL_REALCRED=<OFF_REALCRED>
   GL_INITCRED=<OFF_INITCRED> GL_INITTASK=<OFF_INITTASK>
   GL_SELINUX=<OFF_SELINUX> GL_SCRATCH=<OFF_SCRATCH>
   GL_STC_OFF=<OFF_STC> GL_STC_REG=<STC_REG> GL_WINLEN=<WINLEN> GL_SLOTSTEP=<SZ_TASK>
   GL_COMM=<OFF_COMM> GL_PIBO=<OFF_PIBO>
   GL_SIGFILE=<TMP>/<sigfile>
   GL_PLOG=<TMP>/<plog>
   GL_EXEC='echo READY > <TMP>/root-ready-<tag>.txt; /system/bin/rm -f <TMP>/rksh.sock; <TMP>/rootshelld > <TMP>/rootshelld.log 2>&1 &'
   ```
   - 不要设 `GL_ZEROSIG`（仅 boot 参数变量，非 live）、`GL_MECH`（改 `perf_event_paranoid` 无必要）、`GL_KO`（跨设备 `.ko` 不兼容；RI 用 `GL_EXEC` 拉起 rootshelld）。
   - 是否设 `GL_NOPICLEAR`：取决于补丁后的收尾是否会清 `<OFF_PIBO>`；RI 打了补丁 → 不设。
3. 写阶段脚本（`k40-stage.sh` 类）：把同目录文件拷到 `/data/local/tmp`（`chmod 755` 可执行、`644` sig）、`setsid nohup sh run-<device>.sh > st1.out 2>&1 &`、轮询最多 `<WAIT_S>` 秒（RI: 150s）直到 `enforce=0` 且（ready 文件 或 rksh.sock）；再轮询 `rootshell -c 'id -u'` == 0 最多 `<POLL_S>` 秒（RI: 30s）。
   - **成功判定 MUST 用数字 uid**：`rootshell -c 'id -u'` 输出 `0`，回退读 `rootshell -c 'grep "^Uid:" /proc/self/status'` 第 2 字段 == 0。**禁止**匹配 `id` 文本（credpunch 残留无效 gid 会让 toybox `id` 直接报错，连 `uid=` 行都没有；RI 见过 gid 210988896）。
4. 执行前检查：`perf_event_paranoid` 为 -1/-2；`<TMP>` 下文件齐全且可执行；`kptr_restrict` 在加载模块前设为 0。

**Gate G4**（真机，外部判据）：
- `/sys/fs/selinux/enforce` == `0`（`getenforce` = Permissive）
- `<TMP>/root-ready-<tag>.txt` 存在
- `<TMP>/rksh.sock` 为 socket（root:shell 0660）
- `rootshell -c 'id -u'` == `0`；`rootshell -c 'cat /proc/self/status | grep ^Uid:'` → `Uid: 0 0 0 0`
- `CapEff` 全量（如 `0000003fffffffff`，随内核 capability 位数）
- 系统 uptime 持续增长、无 panic/oops

**失败处置**：脚本 dump `st1.out`、`<plog>`、`rootshelld.log`；按 §6 失败表处理。不得在未定位前重复盲试。

---

## Phase 5 — 提权通道与持久 shell 验收

**目的**：确认 root 通道可用于后续模块加载（持久、可反复 `-c`）。
**MUST**：
- 验证 `rootshell -c '<cmd>'` 可多次调用（非一次性）；socket 属主/权限（root:shell 0660）；`rootshelld` 进程存在（root）。
- 确认 `rootshell` 通道在 SELinux **permissive** 下工作；**在 enforcing 下会失效**（shell 域无 connectto 权限）——这是预期，不是故障（见 Phase 7）。
- `escalate` 必须**幂等**：若 `rksh.sock` 存在且 `rootshell -c 'id -u'` == 0 → 直接返回 OK，不重复跑 exploit。
- 记录 `rootshell -c 'getenforce'` 与 `cat /sys/fs/selinux/checkreqprot`（预期脏值，如 RI: 80）。

**Gate G5**：多次 `rootshell -c` 成功；幂等重跑通过。

---

## Phase 6 — KernelSU LKM 适配（核心）

**目的**：让 KernelSU LKM 在目标内核上加载、初始化、与 Manager 握手，且不弄死设备。

### 6.1 源码树选择与配置

- 源码树 MUST 与设备内核同版本、同厂商分支（RI: `munch-s-oss` 4.19.157）；用设备 `.config` 跑 `olddefconfig`。
- 检查厂商配置项是否保留（`CONFIG_PERF_CRITICAL_RT_TASK=y`、`CONFIG_SF_BINDER=y` 等）。
- 固定 `CONFIG_LOCALVERSION` 使 vermagic 精确匹配：`<REL> SMP preempt mod_unload modversions aarch64`；关闭 `CONFIG_LOCALVERSION_AUTO`（避免 `-dirty`）。
- 手动补齐 `modules_prepare` 不生成的头：`include/generated/compile.h`（内容模板，`UTS_VERSION` 用设备 `uname -v` 原文）、`security/selinux/{flask.h,av_permissions.h}`（用宿主 gcc 编译 `scripts/selinux/genheaders/genheaders.c`，include 顺序：`-I scripts/selinux/genheaders -I include/uapi -I include -I security/selinux/include`，防止宿主头文件污染）。

### 6.2 结构体补丁（与设备布局对齐）

- 对每个与设备 `vmlinux` 反汇编不一致的 struct（RI: `policydb` 缺 `int android_netlink_getneigh`，导致 `sizeof(policydb)` 0x1e8 vs 0x1f0、`policy_rwlock` 0x1f0 vs 0x1f8），在源码树补字段（同步补 `security.h` 的 `struct selinux_state` 字段），重编后用 `offsetof` 模块验证。
- 判据：`policydb@ss+0x8`、`policy_rwlock=ss+0x1f8`、`latest_granting=ss+0x200`、`sizeof(policydb)=0x1f0`（RI 值；目标设备按 G2 表）。

### 6.3 模块改造要求（相对于上游 KernelSU 源码）

1. **门控位掩码**（`<GATE_PARAM>`，RI: `k40_skip`，`module_param(int)`）：每个 init 步骤用 `if (!(gate & BIT))` 包裹；**bit 1（值 2）= 跳过 init 末尾的 `setenforce(true)`**——这是最关键的一步（见 §6.7 失败 F2）。
2. **检查点日志**：init 各阶段前后写 `<TMP>/ksu-init.log`（`filp_open`+`kernel_write`，O_APPEND 0644）。**注意**：用调用者 cred，非 root 进程（Manager）写入会被 DAC 拒 → 日志缺 mark 不能证明 hook 未执行。
3. **LSM hooks**（`CONFIG_KSU_LSM_SECURITY_HOOKS=1`）：安装 `task_fix_setuid`、`inode_rename`、`setprocattr`、`inode_setxattr` 槽位；写入前用 `sprint_symbol_no_offset()` 校验槽位符号名（匹配 `cap_task_fix_setuid` / `selinux_*`），失败则暴力扫描 `security_hook_heads` 按符号名匹配。
4. **Manager fd 安装**：`task_fix_setuid` 中 old uid 0 → new uid == Manager uid 时：`ksu_install_fd()` 安装 `anon_inode:[ksu_driver]` fd，随后 `disable_seccomp()`。
5. **`disable_seccomp()`**：取 `current->sighand->siglock`，置 `current->seccomp.mode=0`，`smp_mb()`，清 `TIF_SECCOMP`（bit 11，arm64 在 task_struct 偏移 0）。
6. **syscall table hooks**（`CONFIG_KSU_TAMPER_SYSCALL_TABLE=1`）：native 表：`execve(221)`、`execveat(281)`、`faccessat(48)`、`newfstatat(79)`、`prctl(167)`、`seccomp(277)`、`reboot(142)`、`newfstat(80)`、`read(63)`；compat 表对应（execve 11、execveat 387、faccessat 334、fstatat64 327、reboot 88、fstat64 197、read 3）。
   - `prctl(PR_SET_SECCOMP=22)` 与 `seccomp(SECCOMP_SET_MODE_FILTER=1)`：当 `is_uid_manager(current_uid)` 时直接返回 0（防 zygote 重装 seccomp filter）；由门控 bit 28 控制。
7. **`reboot()` magic fd handoff**：`syscall(142, 0xDEADBEEF, 0xCAFEBABE, 0, &fd)` → `ksu_handle_sys_reboot` 识别 magic → `ksu_install_fd()` 把 fd 号写回用户态（ksud 子进程用）。
8. **Manager 白名单**：`is_manager_apk()` 中校验 Manager 包名 + 签名证书 SHA-256；`KSU_VERSION` 与 `UAPI` 与所选 Manager 一致；`throne_tracker` 启动时扫描并 `Crowning manager: uid=<N>`；**重装 Manager 会改变 uid，必须重启/重新 init**。
9. **不可卸载**：`module_exit` 用 `__builtin_trap()`（或等效）；`kobject_del` 移除 sysfs 入口；模块加入黑名单（防 rmmod）。改模块必须重启。

### 6.4 编译与校验

```sh
# 例（RI 流程；目标设备替换相应路径/工具链名）
export PATH=<clang-10>/bin:$PATH
make -C <kernel_src> O=<out> ARCH=arm64 CC=clang-10 CLANG_TRIPLE=aarch64-linux-gnu- \
     CROSS_COMPILE=aarch64-linux-gnu- LD=aarch64-linux-gnu-ld olddefconfig
make -C <kernel_src> O=<out> ARCH=arm64 CC=clang-10 CLANG_TRIPLE=aarch64-linux-gnu- \
     CROSS_COMPILE=aarch64-linux-gnu- LD=aarch64-linux-gnu-ld -j$(nproc) modules_prepare
make -C <kernel_src> O=<out> M=<module_src> ARCH=arm64 CC=clang-10 CLANG_TRIPLE=aarch64-linux-gnu- \
     CROSS_COMPILE=aarch64-linux-gnu- LD=aarch64-linux-gnu-ld CONFIG_KSU=m modules
strings <ko> | grep '^vermagic='   # MUST 逐字等于 <VERMAGIC>
```
- `CONFIG_KSU=m` 必须传给 make（Makefile 用 `obj-$(CONFIG_KSU)`）。
- 检查 `__versions` 段：若为空（size 0），`check_version` 只告警；未定义符号靠 `absloader` 重写。
- 用 `objdump -d` 确认关键偏移立即数（如 `#2024`/`#2088`/`#2192`/`#0x1f8`）出现在模块代码中。

### 6.5 absloader 要求

- freestanding aarch64，无 libc（`clang --target=aarch64-linux-gnu -O2 -fno-builtin -nostdlib -static -Wl,-e,_start`；**必须** `-fno-builtin`，否则循环被优化成 `strlen` 调用而链接失败）。
- 算法：读 `/proc/kallsyms`（要求 `kptr_restrict=0`）→ 解析 ELF64 符号表 → 对每个 `SHN_UNDEF` 符号：若 `__ksymtab_<name>`/`__ksymtab_gpl_<name>` 存在则保留（内核自解析）；否则查 kallsyms 重写 symbol value 与 `st_shndx=SHN_ABS(0xfff1)` → 若有缺失立即退出（exit 4）→ `init_module(105)`，剩余参数作模块参数串（如 `<GATE_PARAM>=2`）→ 向 `<TMP>/ksu-init.log` 追加 `loader: calling init_module` / `loader: init_module returned 0|failed`。
- 输出必须显示 `missing=0`；`--dry` 仅打印不加载。

### 6.6 加载顺序（同一 boot，SELinux permissive 下）

```
1. <stage>.sh（credpunch → enforce=0 → rootshell 通道）
2. rootshell -c 'echo 0 > /proc/sys/kernel/kptr_restrict'
3. rootshell -c '<TMP>/absloader <TMP>/<beat>.ko'           # 心跳（先验证内核存活通路）
4. rootshell -c '<TMP>/absloader <TMP>/<ksu>.ko <GATE_PARAM>=2'
5. 验证 /proc/modules kernelsu Live + ksu-init.log 完整链 + Manager Seccomp 0
6. （可选）<TMP>/absloader <TMP>/<fix>.ko → echo 1 > /sys/fs/selinux/enforce  （Phase 7）
```

**Gate G6**：
- `absloader` 输出 `missing=0`、`init_module -> 0`
- `/proc/modules`：`kernelsu 176128 1 - Live`（大小/引用数随构建）
- `ksu-init.log` 末尾完整：`KSU-INIT: ksu_lsm_hook_init` → … → `KSU-LKM: ksu_feature_apply_forced` → `loader: init_module returned 0`
- Manager 进程 `Seccomp: 0`，fd → `anon_inode:[ksu_driver]`；`ksud debug info`：`version`、`uapi_version`、`lkm: true`、`late_load: true`
- dmesg 有 `Crowning manager: uid=<N>`；无 oops/RCU stall；uptime 持续增长

---

## Phase 7 — SELinux 状态修复与强制模式（Enforcing）

**目的**：修复 exploit 弄脏的 `selinux_state`，再走正常 sysfs 路径切 Enforcing。

### 7.1 现象与根因模型

- credpunch 的 kind 3 写：把 `base+<OFF_SELINUX>` 指针（8 字节）非对齐写到 `selinux_state+1` → `enforcing(+1)=0`（permissive），但相邻字节被写脏：
  - `+2 checkreqprot`（RI: 0x50=80）
  - `+3 initialized`（RI: 0x80=248）
  - `+4..+9 policycap[0..5]`（RI: 139,152,255,255,1,80；正确 mask 0x27 = `[1,1,1,0,0,1]`）
  - `+0xa android_netlink_route`、`+0xb android_netlink_getneigh`（RI: 248, 139）
- **危险项**：`policycap[3]` = `ALWAYSNETWORK` 被置 1 → enforcing 一开所有网络包走 SECMARK/peer 检查被丢弃 → Wi-Fi/adb 失联（看起来像内核卡死）。
- 所以：**禁止**在未修复脏状态时把 `enforce` 写成 1。

### 7.2 修复模块（`<fix>.ko`）要求

- 复刻内核 `security_load_policycaps()`：
  1. `policycap[i] = ebitmap_get_bit(&ss->policydb.policycaps, i)`，i=0..5
  2. `android_netlink_route` / `android_netlink_getneigh` 从 `policydb` 对应 int 同步
  3. `checkreqprot = 0`、`initialized = 1`
  4. **不碰 `enforcing`**
- 偏移由设备 `security_load_policycaps` 反汇编确认（RI: `policycap[i]` 写 `state+4+i`、`netlink` 在 `state+0xa/+0xb`、`policydb.policycaps` ebitmap 在 `ss+0x1c0`）。
- 用同一源码树 + 设备 config 编译；未定义符号尽量少（RI: 仅 `ebitmap_get_bit`/`printk`/`selinux_state`）；通过 `absloader` 加载。
- 加载顺序：`kernelsu.ko` 之后（至少 credpunch 弄脏之后）、`echo 1` 之前。
- 用 dmesg `before:` / `after:` 行记录修复前后字段（必须包含 `checkreqprot/initialized/policycap_mask`）。

### 7.3 切换与验证

```
<fix>.ko 加载 → echo 1 > /sys/fs/selinux/enforce → 期望 write_rc=0
```
- `getenforce` == `Enforcing`；`/sys/fs/selinux/enforce` == 1
- Manager UI「SELinux 状态：强制执行」；Manager 仍 `Seccomp: 0`
- `zygote`/`surfaceflinger`/`netd`/`adbd`/`shizuku_server` 仍运行；ping 0% 丢包；uptime 持续增长；无 oops / RCU stall
- AVC 拒绝应只有预期项（如心跳模块写日志）；不得出现系统级拒绝风暴
- **预期副作用**：enforcing 下 credpunch 的 rootshell 通道失效（`rksh: connect ...: Permission denied`），root 改走 KernelSU（sucompat）

**Gate G7**：Enforcing 稳定 ≥ 300 s（心跳 seq 递增、无系统级 AVC、网络通）；重启后重新执行全链仍通过。

---

## Phase 8 — 自动化与控制端（App / helper）

**目的**：把上面 Phase 4–7 固化为可重复的一键链路。

### 8.1 设备端 helper（`<ctl>.sh`）接口规范

| 子命令 | 行为 | 判据/输出 |
|---|---|---|
| `status` | 打印 `uid/kernel/uptime/enforce/checkreqprot`、modules、manager pid/Seccomp、rk 状态、beat 尾行 | 单行 kv，便于解析 |
| `escalate` | 跑 `<stage>.sh`；**幂等**：若 `rootshell -c 'id -u'`==0 且 socket 存在 → 直接 OK；Shizuku 以 root 启动（`id -u`==0）→ 直接 `enforce=0` 并 OK | 输出含 `rootshell uid=0 OK` |
| `heartbeat` | `rootshell -c '<absloader> <beat>.ko'`（或 `rsh` 直跑） | `init_module -> 0` |
| `ksu` | `rsh "echo 0 > /proc/sys/kernel/kptr_restrict; <absloader> <ksu>.ko <GATE_PARAM>=2"` | `init_module -> 0` |
| `fix` | `rsh "<absloader> <fix>.ko"` + dmesg grep | `k40fix: after:` 或 `init_module -> 0` |
| `enforce` | `rsh 'echo 1 > /sys/fs/selinux/enforce; echo write_rc=$?; cat ...'` | `write_rc=0` |
| `manager` | `am start -n <manager_pkg>/.ui.MainActivity` 后 3s 打印 `manager pid=<N>` + `Seccomp:` 行 | `Seccomp: 0` |
| `probe` | enforce/checkreqprot/kptr/modules/dmesg 摘要 | 诊断 |

- `rsh()` 定义：若当前 shell 已 `id -u`==0（Shizuku 以 root 启动）则直接 `sh -c "$1"`；否则 `"$D/rootshell" -c "$1"`。
- 所有判定不得依赖 `id` 文本；使用 `id -u` 或 `/proc/self/status`。
- 脚本 MUST `sh -n` 语法检查通过；每个子命令返回明确退出码。

### 8.2 控制端 App 规范（可选，但为完整产品形态）

- 包名/版本：`<app_pkg>`，`versionName`/`versionCode` 发布后不得随意变动；`minSdk` ≤ 目标设备 SDK（RI 设备为 SDK 33）。
- 运行模式（自动检测）：
  - **本机模式**：app 运行在目标设备上（`System.getProperty("os.version")` == `<REL>`）→ 直接通过本机 Shizuku（uid 2000）执行 `<TMP>/<ctl>.sh <cmd>`；**不需要 IP / 端口 / 无线调试 / 内置 adb**。
  - **主机模式**：app 运行在控制端手机 → Shizuku(uid 2000) 启动内置 adb server（`-L tcp:<port> server nodaemon`，HOME/LD_LIBRARY_PATH 指向部署目录）→ `adb connect <IP>:<port>` → `adb -s <ep> shell sh <TMP>/<ctl>.sh <cmd>`。
- 部署：`assets` 里放 `payload.tar`（**未压缩 `.tar`**；AAPT2 会把 `.gz` 自动解压改名，代码必须按 `.tar` 读取并用 `toybox tar xf`）；`runtime.tar`（主机模式：adb + libs + 占位 adbkey + payload）。部署到 `/data/local/tmp/<dir>`（app 私有目录不可执行，W^X）；幂等检查按实际文件大小（如 adb 大小、ko 大小）。
- 阶段状态机：CONNECT → DEPLOY → ESCALATE → HEARTBEAT → KSU → FIX → ENFORCE → MANAGER；每步 `IDLE/RUNNING/PASS/FAIL/SKIP/WARN`；已加载（ksuLive/fixLive/Enforcing）时自动 SKIP；一键全链路前弹确认框（写清风险与要求）。
- UI：COUI 2.3.0（`io.github.suqi8.coui.kmp:coui-*-android:2.3.0`），Compose；顶部栏、悬浮底栏、卡片；日志页实时显示命令输出。
- 坑位（已踩）：
  1. `assets/*.gz` 被 AAPT2 解压 → 改名 `*.tar` 并按未压缩 tar 读取。
  2. `minSdk` 高于设备 SDK → `INSTALL_FAILED_OLDER_SDK`。
  3. 授权按钮 enabled 条件不得依赖端口非空（本机模式无端口）。
  4. 默认 IP 留空；不得内嵌真实 adbkey / 内网 IP / 主机名。
  5. `id` 文本匹配陷阱（见 F7）。

### 8.3 判定汇总

**Gate G8**：app 在目标设备本机模式一键全链路 8/8 PASS；状态读数（SELinux、checkreqprot、Shizuku uid、modules、Manager pid/Seccomp）与命令行一致；日志页可读。

---

## Phase 9 — 验证、重启复测与发布

### 9.1 测试矩阵（MUST 全部执行并记录）

| 场景 | 步骤 | 通过判据 |
|---|---|---|
| T1 冷启动全链路 | 重启设备 → 用户确认 → 跑一键全链路 | Gate G4/G5/G6/G7 全过 |
| T2 已加载态幂等 | 已加载后再点全链路 | 自动 SKIP 前序步骤；不重复 exploit；Manager 正常 |
| T3 稳定性 | 加载后观察 ≥ 300 s | 心跳递增；无 oops/RCU stall；网络通；关键进程在 |
| T4 强制模式 | Enforcing 后观察 ≥ 300 s | 无系统级 AVC；Manager 正常；可重启恢复 |
| T5 重启复测 | 用户手动重启后再跑 | 与 T1 相同 |
| T6 单步 | 分阶段逐个运行 | 每步独立 PASS；失败可定位 |

### 9.2 发布与脱敏（MUST）

- 公开仓库只放：源码、脚本、文档、我们自建的 `.ko`（GPL 源在仓库）、`SHA256SUMS`。
- **不得**入 git：第三方 RMOP 二进制（`credpunch`/`rootshell`/`rootshelld`）、真实 adbkey、内网 IP、端口、配对码、主机名、构建机绝对路径、真实设备序列号。
- Release 附件（如发布 APK）：APK 内嵌的 adbkey 必须是**新生成的占位密钥**；不得用作者真实密钥；NOTICE 说明内嵌第三方载荷的来源与用途。
- 更新 `NOTICE`/`SECURITY`/`README` 状态表；记录 commit hash、release tag、SHA256SUMS。
- 维护记录：`docs/设备验证记录.md`、`修改记录`、交接条。

**Gate G9**：脱敏扫描通过（`grep` 无敏感串）；checksums 校验 100% OK；README/状态表更新；Release 资源可下载且校验一致。

---

## 5. 判定标准汇总（DoD：命令 → 期望）

| # | 检查项 | 命令（设备端，uid 2000/root 视情况） | 期望 |
|---|---|---|---|
| 1 | 内核版本 | `uname -r` | `<REL>` |
| 2 | perf 可用 | `cat /proc/sys/kernel/perf_event_paranoid` | `-1` 或 `-2` |
| 3 | 提权 | `cat /sys/fs/selinux/enforce` | `0` |
| 4 | root uid | `<TMP>/rootshell -c 'id -u'` | `0` |
| 5 | root caps | `<TMP>/rootshell -c 'grep CapEff /proc/self/status'` | 全量（如 `0000003fffffffff`） |
| 6 | 心跳模块 | `grep '^<beat> ' /proc/modules` | `Live` |
| 7 | 心跳推进 | `tail -n 2 <TMP>/<beat>.log` | seq 递增 |
| 8 | KernelSU 模块 | `grep '^kernelsu ' /proc/modules` | `Live` |
| 9 | init 链 | `tail <TMP>/ksu-init.log` | 末尾 `loader: init_module returned 0`，含 `KSU-LKM: ksu_feature_apply_forced` |
| 10 | Manager 进程 | `P=$(pidof <manager_pkg>); grep -E '^(State|Seccomp):' /proc/$P/status` | `Seccomp: 0` |
| 11 | Manager fd | `ls -l /proc/$P/fd \| grep ksu_driver` | 存在 `anon_inode:[ksu_driver]` |
| 12 | 修复模块 | `dmesg \| grep <fix> \| tail` | `after: checkreqprot=0 initialized=1 policycap_mask=0x27` |
| 13 | 强制模式 | `getenforce` | `Enforcing` |
| 14 | 系统稳定 | `cat /proc/uptime`；`dmesg \| grep -c 'avc: denied'` | uptime 增长；无系统级拒绝 |
| 15 | 应用全链路 | app UI | 8/8 PASS |

---

## 6. 失败模式与诊断表（症状 → 根因 → 处置）

| ID | 症状（外部可观测） | 根因 | 处置 |
|---|---|---|---|
| F1 | 加载后数秒整机硬锁 / 心跳停 / PMIC 复位 | 模块 init 末尾执行了 `setenforce(true)`，而 `selinux_state` 被 credpunch 写脏（`policycap[3]=ALWAYSNETWORK` 等） | 门控 `<GATE_PARAM>` 必须跳过 `setenforce(true)`（RI: `k40_skip=2`）；之后走 Phase 7 修复模块再切换 |
| F2 | Manager 永远 `Seccomp: 2`；ksud 报 `blocked by seccomp`；`disable_seccomp` 无效 | 源码树 `task_struct` 偏移错（CAF 树比设备少 8 字节：cred 2016 vs 2024、sighand 2080 vs 2088、seccomp 2184 vs 2192） | 换用与设备同源的厂商树 + 设备 config；用 `offsetof` 模块验证；检查 `CONFIG_PERF_CRITICAL_RT_TASK`/`CONFIG_SF_BINDER` |
| F3 | `init_module` 不返回；`/proc/modules` 显示 `kernelsu ... Loading`；dmesg RCU stall 在 `apply_kernelsu_rules → _raw_write_lock → queued_write_lock_slowpath` | `struct policydb` 少字段（RI: `android_netlink_getneigh`）→ `sizeof(policydb)` 少 8 字节 → `policy_rwlock` 算错（0x1f0 vs 0x1f8） | 给源码树补字段（`policydb.h`/`security.h`）；重编；核对 `ss+0x1f8`/`latest_granting=0x200` |
| F4 | enforcing 一开网络全丢、adb/Wi-Fi 失联、像卡死 | 未修复脏 `selinux_state`（`policycap[3]` ALWAYSNETWORK=1、`checkreqprot` 等） | 先加载 `<fix>.ko`（重算 policycap 等）再 `echo 1 > enforce`；**禁止**脏状态直接切 |
| F5 | 模块加载后 `patched=59 missin…` 截断 / 设备失联 | 某个 hook（branch patch / LSM 槽 / syscall 表）写错位置 | 逐步门控（单 bit 开启）定位；先用心跳模块做见证；确认失败分支已跳过 |
| F6 | `init_module -> -1` / `-ENOEXEC`；`missing>0` | `kptr_restrict != 0` → kallsyms 地址为 0；或符号缺失 | 先 `echo 0 > /proc/sys/kernel/kptr_restrict`；`absloader --dry` 看 missing；确认符号名存在 |
| F7 | `rootshell -c 'id'` 报 `id: gid <N>: No such file or directory`，判定失败 | credpunch 残留无效 gid（toybox `id` 解析 gid 名失败直接报错） | 判定改用 `rootshell -c 'id -u'`==0，回退 `/proc/self/status` `Uid:` 第 2 字段；`escalate` 幂等 |
| F8 | `rootshell` 在 enforcing 下 `connect ... Permission denied` | shell 域无 connectto；enforcing 是预期状态 | 属正常：enforcing 后 root 走 KernelSU sucompat；不要把 rootshell 失效当故障 |
| F9 | `su: inaccessible or not found`（adb shell uid 2000） | shell 未在 KernelSU allowlist（`allow_shell` 默认 false）；`/system/bin/su` 不在 init/Shizuku 命名空间 | 在 Manager「超级用户」页授权对应 uid，或加载参数开启 `allow_shell`；allowlisted app 的 ns 内由 sucompat/挂载命名空间提供 `/system/bin/su` |
| F10 | 日志里没有 `HOOK:` mark，以为 hook 没跑 | `k40_mark()` 用调用者 cred 写 root:root 0644 日志，Manager 进程写不进 | 不能以缺 mark 判失败；用偏移反汇编/Manager 状态验证 |
| F11 | 模块 vermagic 带 `-dirty`/hash，加载被拒 | `CONFIG_LOCALVERSION_AUTO=y` + git 树 | 固定 `CONFIG_LOCALVERSION`、关 LOCALVERSION_AUTO；`strings ko \| grep vermagic` 精确比对 |
| F12 | Manager 提示「需要更新管理器 / 需要更新内核」 | UAPI 不匹配（官方 3.3.1=UAPI5、3.3.2=UAPI7；内核 UAPI 6） | 换匹配的 Manager（RI: xxKSU 32762 UAPI6，签名在白名单） |
| F13 | 重装 Manager 后不被识别 | `Crowning manager` 记录的 uid 已变 | 重启（或重新 init 模块）重新 crowning |
| F14 | app 启动即崩 `FileNotFoundException: runtime.tar.gz` | AAPT2 把 `.gz` 资源解压成 `assets/runtime.tar` | 资源用未压缩 `.tar`，代码按 `.tar` 读 + `toybox tar xf` |
| F15 | K40 安装 `INSTALL_FAILED_OLDER_SDK` | APK `minSdk` > 设备 SDK | `minSdk` ≤ 设备 SDK（RI: 33） |
| F16 | app 装好后仍要填端口 / 连接失败 | 主机模式要求 IP/端口；本机运行未做本机模式检测 | 检测 `os.version == <REL>` 走本机 Shizuku 模式；不依赖端口 |
| F17 | `/system/bin/su` 存在与否在不同环境结论矛盾 | 不同 mount namespace：init/Shizuku ns 无 su 文件；allowlisted app ns 内有 sucompat 挂出的 su | 以目标进程所在 ns 为准；见 F9 |

---

## 7. 安全与合规约束（硬规则，MUST NOT 违反）

1. **仅限自有或获明确书面授权的设备**；不针对他人设备、不批量、不做持久化。
2. **绝不自动重启**设备（含软重启）；需要重启时把命令与原因告知用户，由用户手动执行。
3. **不刷机、不解锁 bootloader、不改分区**；方案只做运行期内核态临时修改。
4. 进行 exploit / 内核写之前，必须告知风险并得到用户同意；测试前备份、确认测试窗口。
5. 不发布、不分发第三方专有二进制（RMOP 载荷）；发布前脱敏（IP/端口/配对码/adbkey/主机名/构建机路径/序列号）。
6. GPL 合规：KernelSU 派生源码保留 GPL-2.0 许可证与版权声明；仓库内 `.ko` 必须对应可得的源码。
7. 不把个人 adb 私钥打进发布 APK；用新生成的占位密钥。
8. 记录每次改动（验证记录/修改记录/交接条），不夸大验证范围：未真机验证的必须明确标注。

---

## 8. 交付物清单与目录规范（通用）

```
<repo>/
  README.md                     状态表 + quick start + 布局
  docs/
    报告-<device>适配.md          适配总报告（含真机记录）
    拆解报告.md                   第三方载荷拆解
    lkm-adaptation.md             英文技术深挖（偏移表、hook、构建）
    设备验证记录.md               每次真机验证的原始输出
    research/                     子代理调研报告 + 脚本（gen_sigfile.py 等）
  payload/
    <device>/  run-<device>.sh, <stage>.sh, <sigfile>, <ctl>.sh
    ksu/       absloader, loader.c, <ksu>.ko, <fix>.ko, <beat>.ko, ...
    ksu2_unpack.py, patch-credpunch.py
  ksu/         ksu_<safe>/（改造源码）, <fix>/, <beat>/, offtest/, hello/
  build/       build-<device>-module.sh, *.patch, checksums-payload.txt
  configs/<device>/ device.config, config.gz
  app-android/ （可选）控制端 app 源码
  NOTICE / SECURITY.md / LICENSE
  Release 附件：APK（脱敏）、Manager APK、.ko、SHA256SUMS.txt
```

---

## 9. 参考实例（RI：Redmi K40 / alioth，4.19.157）—— 仅作对照

> 以下数值只对 RI 成立；换设备必须按 Phase 1–2 重算。

**设备/内核**：M2012K11AC，HyperOS OS1.0.10.0.TKHCNXM，Android 13，`4.19.157-perf-g92c089fc2d37`（`#1 SMP PREEMPT Wed Oct 29 11:41:46 UTC 2025`，clang 10.0.7）。
**载荷**：RMOP-FindX3-32715-v1.10.apk → KSU2 容器（`TAG MATCH`）→ stage-1 tar；`credpunch` 补丁后 md5 `1c34a3e8dd7e4dc647a83585824ef502`（`pi_blocked_on` 0x8e8→0x8d8）。
**关键偏移（RI）**：`task_struct.cred=0x7e8`、`real_cred=0x7e0`、`comm=0x7f0`、`pi_blocked_on=0x8d8`、`sizeof=0x1140`（align 0x40）；`cred`: uid 4 / cap_permitted 48 / cap_effective 56 / security 120 / user_ns 136；`seccomp.mode=0`；`_text=0xffffff8008080000`、`init_task=+0x2d9bfc0`、`init_cred=+0x2dabc28`、`selinux_state=+0x3b05000`、scratch `+0x3b05800`、`__set_task_comm=+0x24b400`（reg 20，win 0x100）；`policydb.symtab=0x10`、`sizeof(policydb)=0x1f0`、`policy_rwlock=ss+0x1f8`、`latest_granting=ss+0x200`；`waiter−fpsimd=0xe8`。
**运行配置（run-alioth.sh）**：`GL_ATTR=cred GL_AUTO=1 GL_PERM=1 GL_RCRED=1 GL_RETRY=2 GL_FORCE=1 GL_CROFF=0x7e8 GL_REALCRED=0x7e0 GL_INITCRED=0x2dabc28 GL_INITTASK=0x2d9bfc0 GL_SELINUX=0x3b05000 GL_SCRATCH=0x3b05800 GL_STC_OFF=0x24b400 GL_STC_REG=20 GL_WINLEN=0x100 GL_SLOTSTEP=0x1140 GL_COMM=0x7f0 GL_PIBO=0x8d8 GL_SIGFILE=/data/local/tmp/k40.sig`。
**门控（k40_skip）**：bit1=2 跳过 `setenforce(true)`（生产值 `k40_skip=2`）；bit4=16 syscall table hook；bit9=512 LSM hooks；bit28=268435456 prctl/seccomp 拦截；完整 29 位表见 `docs/k40-lkm-adaptation.md` §4.2。
**产物 md5（RI）**：`kernelsu-k40-munch.ko` `1b3e4a92144bec5dafcb08815c80e482`（369,008 B）；`k40fix.ko` `3f1d543d2b0972339b7f07563be89a08`（40,224 B）；`k40beat2.ko` `15d0d93be005707df58215cd17546860`（283,200 B）；`absloader` `f9a5024dbc804d0d7c94b017e6ec9a71`（6,832 B）；`k40.sig` `3e2a21e158c53f46506ab83de6f8e968`（777 B）。
**Manager**：Najip/xxKSU `v3.3.1-xx-20261207-42423a37`（32762，UAPI 6，证书 SHA-256 `4359c171f32543394cbc23ef908c4bb94cad7c8087002ba164c8230948c21549`）；内核 `KSU_VERSION=32733`。
**真机记录**：2026-12-20 首次提权 7 s；同日 LKM 加载成功（`kernelsu 176128 1 - Live`）；22:26 k40fix → Enforcing；2026-12-21 重启后经 app 本机模式 8/8 PASS（Manager pid 14391 Seccomp 0）。详见 `docs/设备验证记录.md`、`docs/报告-K40适配.md`。

---

## 10. AI 执行检查清单（逐项打勾）

```
[ ] G0  授权/重启能力/基线快照
[ ] G1  设备身份 + CONFIG 检查 + perf 路径结论
[ ] G2  偏移真值表（双源证据）
[ ] G3  载荷解包 TAG MATCH + GL_* 表 + 补丁 md5 + sigfile
[ ] G4  enforce=0 + root-ready + rksh.sock + id -u==0 + CapEff 全量
[ ] G5  多次 rootshell -c 成功；escalate 幂等
[ ] G6  absloader missing=0 + init_module 0 + kernelsu Live + init 链 + Manager Seccomp 0 + ksu_driver fd
[ ] G7  k40fix before/after + Enforcing + 稳定 300s + 网络通
[ ] G8  app/helper 一键全链路 8/8 + 状态读数一致
[ ] G9  重启复测通过 + 脱敏扫描 + checksums + README/Release 更新
[ ] §7  安全合规约束全程遵守（无自动重启、无刷机、无敏感泄露）
```
