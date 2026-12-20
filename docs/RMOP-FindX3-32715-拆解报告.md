# RMOP-FindX3-32715-v1.10.apk 完整拆解报告

拆解对象：`上传目录/20261219125944-RMOP-FindX3-32715-v1.10.apk`
拆解环境：构建机 服务器（apktool 3.0.3、jadx 1.5.7、androguard、Ghidra 12.2 + JDK 25、capstone）。
拆解日期：2026-12-19。全部结论均来自静态逆向，**没有在任何设备上运行过该载荷**。

---

## 0. 结论摘要

1. 这个 APK 是 **OPPO Find X3（PEDM00，ColorOS 14.0.0.3101 / 构建 32715）专用的“一键 root”工具**，不是通用 root 工具。
2. App 本身只做三件事：用 Shizuku 拿到 shell 权限 → 用 `libguard.so` 解密内嵌载荷 `assets/f.bin` → 把解密出的 shell 脚本写到 `/data/local/tmp/ksu` 并执行。真正干活的全部内容都在加密载荷里。
3. 解密后的载荷是一段 127 行的启动脚本 + 一个 tar.gz，里面是 8 个文件：`credpunch`、`rootshell`、`rootshelld`、`libksud.so`、`ksu32715.ko`、`rootspawn.ko`、`run-pedm00.sh`、`ksu-install-32715.sh`。
4. 攻击链分两段：
   - 第 1 段：`credpunch` 用 perf 采样泄漏内核 KASLR 基址和当前 task_struct，再用 futex PI（`FUTEX_CMP_REQUEUE_PI` + `sched_setattr`）的写法把当前进程的 cred 改成 `init_cred`（root），同时把 SELinux 打成 Permissive，然后 `finit_module` 加载 `rootspawn.ko`，并 fork 一个 root shell 执行 `GL_EXEC`。
   - 第 2 段：`credpunch` 拉起的 `rootspawn.ko` 在 `module_init` 里通过 `call_usermodehelper` 启动 `rootshelld`（root 守护进程，监听 `/data/local/tmp/rksh.sock`）；阶段脚本用 `rootshell -c` 连上去，执行 `ksu-install-32715.sh`，脚本自己跑 `insmod ksu32715.ko ksu_boot=0x<kallsyms_lookup_name>,2 enforce_after=1 allow_shell=1`，加载修改版 KernelSU 32715。
5. **不能用在红米 K40（alioth / HyperOS 1.0.10.0.TKHCNXM）上**，原因见第 9 节：两个 `.ko` 的 vermagic 是 `4.19.157-perf+`，K40 是 `4.19.157-perf-g92c089fc2d37`，精确不匹配；modversions CRC 也不同；`credpunch` 的所有内核偏移都硬编码为 Find X3 这个构建；`ksu32715.ko` 还带了 OPPO 专用的 `oplus_*` 反 root 检测补丁。强行加载只会 insmod 失败或把内核写坏。

---

## 1. APK 基本信息

| 项目 | 值 |
|---|---|
| 文件 | `RMOP-FindX3-32715-v1.10.apk` |
| 大小 | 7,825,320 字节 |
| SHA-256 | `af12870c00063e4200fc004c8cbbbc0f86ac3ebfddc3658c3379d85b2bbff53d` |
| 包名 | `com.penm00.oneclick` |
| 应用名 | RMOP |
| versionName / Code | 1.10 / 11（compileSdk 37） |
| minSdk / targetSdk | 29 / 33 |
| 权限 | `moe.shizuku.manager.permission.API_V23` |
| ABI | arm64-v8a（仅 `lib/arm64-v8a/libguard.so`，11,000 字节） |
| 签名证书 DER | 744 字节，SHA-256 `1614211d7979dd4aafb750fd955ed37f6e0e9d7f0fccd88375d9fa99cd4eda54` |
| Assets | `f.bin` 6,607,708、`mo` 7（内容 `Find X3`）、`glow.png` 9,183、`grain.png` 38,522、`sky.png` 53,087、`spark.png` 3,090、`star.png` 1,856 |
| 代码 | classes.dex / classes2.dex / classes3.dex，jadx 解出 784 个 Java 文件；业务类在 `com.penm00.oneclick`，其余为混淆壳 `p000.*` 及 Shizuku/Kotlin 依赖 |

界面信息：作者署名“酷安 @Lefteris”；按钮“开始”；成功后显示“个人主页”（`https://www.coolapk.com/u/2037391`）和“捐赠支持”（`https://lefty-reward.app.workbuddy.host/?sharecode=LT3M4MEQ5M`）。

---

## 2. Java 层逻辑（MainActivity / Guard / AbstractC0000a）

核心常量与文件：

| 名称 | 值 |
|---|---|
| 加密资产 | `assets/f.bin` |
| 落地路径 | `/data/local/tmp/ksu` |
| 重启闸 | `/data/local/tmp/.rmop.attempt`（对比 `/proc/sys/kernel/random/boot_id`） |
| 机型提示 | `/data/local/tmp/.rmop.model`（载荷写入，App 读来改 UI 文字） |
| 阶段日志 | `/data/local/tmp/.rmop.stage`（App 取最后一行做状态栏） |
| 超时 | 180,000 ms |

流程（`MainActivity.execChain()`）：

1. 点“开始”→ 检查 Shizuku 是否运行（`moe.shizuku.Shizuku.pingBinder()`）、是否已授权（`checkSelfPermission`），未授权则 `requestPermission(1306)`。
2. 如果上次尝试改过内核状态且 boot_id 未变（`/data/local/tmp/.rmop.attempt` 与当前 boot_id 相同），提示“上次尝试已改动内核状态，请重启手机后再试”。
3. 读取 `assets/f.bin`，取设备标识：`android_id`（`Settings.Secure.ANDROID_ID`）和经 Shizuku 读到的序列号（依次尝试 `ro.serialno`、`ro.boot.serialno`、`ro.serial`、`persist.sys.serialno`、`ro.boot.serial`）。
4. 调 `Guard.dec(this, f.bin, deviceId, serial)`（native，见第 3 节）解密，得到以 `#!/system/bin/sh` 开头的脚本（6,607,623 字节）。
5. 通过 Shizuku 以 shell 身份执行 `sh -c "cat > /data/local/tmp/ksu; chmod 755 /data/local/tmp/ksu"`，把解密结果写入 stdin。
6. 执行 `sh /data/local/tmp/ksu`，等待退出码，读取 `/data/local/tmp/.rmop.model` 更新机型提示。
7. 清场：`rm -f /data/local/tmp/ksu /data/local/tmp/.rmop.model`，内存中的明文数组清零。

退出码 → 界面文案映射（`failLabel()`）：

| 退出码 | 文案 |
|---|---|
| 0 | 成功（拿到 ROOT） |
| 4 | 需要重启手机 |
| 5 | 打穿失败 |
| 6 | 通道未通 |
| 7 | 模块未加载 |
| 其他 | 未取得 ROOT |

“已 root”状态存在 SharedPreferences `state`：`rooted_elapsed`（elapsedRealtime）和 `boot_count`；重启后 `boot_count` 变化即失效。

`AbstractC0000a` 是 Shizuku 反射封装：`pingBinder`、`checkSelfPermission`、`requestPermission`、`newProcess(String[])` 执行 shell 命令并读输出；指纹功能用 SHA-256(序列号或 android_id) 生成设备指纹并复制到剪贴板。

---

## 3. libguard.so 与 KSU2 容器（已完全还原并实测通过）

`libguard.so`（arm64，11,000 字节）导出唯一 JNI 方法：

```
Java_com_penm00_oneclick_Guard_dec(env, ctx, jbyteArray payload, jbyteArray android_id, jbyteArray serial) -> jbyteArray
```

### 3.1 反调试与校验

1. 读 `/proc/self/status`，找 `TracerPid:`，要求为 `0`，否则返回 NULL。
2. 读 `/proc/self/maps`（最多 0x1fff 字节），若映射名含 `frida`、`gadget`、`sandhook`、`libhookzz`、`gum-js-loop`、`gumv8` 则拒绝。
3. 通过 `PackageManager.getPackageInfo(..., GET_SIGNING_CERTIFICATES=0x08000000)` 取 `signingInfo.getApkContentsSigners()[0]`，`toByteArray()` 得签名证书 DER（744 字节），在内部做 SHA-256。

### 3.2 容器格式（头部 85 字节 + ChaCha20 密文体）

| 偏移 | 长度 | 含义 |
|---|---|---|
| 0x00 | 4 | 魔数 `KSU2` |
| 0x04 | 1 | flags：bit0 = 是否设备绑定；bit1 = 绑定对象选择（0=android_id，1=序列号） |
| 0x05 | 32 | bind（设备绑定值；本包 flags=0，全 0） |
| 0x25 | 12 | ChaCha20 nonce `93 5a 7e 55 c5 08 3c d2 da 6d bf 5d` |
| 0x31 | 4 | 体长度（LE u32）= 6,607,623 |
| 0x35 | 32 | 认证 tag |
| 0x55 | N | ChaCha20 密文体（N = 体长度） |

绑定判断：flags bit0=0 时要求 bind 全 0（本包即如此，所以 `deviceId`/`serial` 实际不参与，是通用包）；bit0=1 时从 `android_id` 或 `serial` 派生绑定值与 bind 比较。

### 3.3 密钥与认证（已复现）

`libguard.so` `.rodata` 0x630/0x640 两个 16 字节常量：

```
A = feede7959f218a04ab3c932ee1f5a147
B = 154f13ded317ddef21237cd61447c971
```

算法（全部标记为 SHA-256 的标准 IV，位于 0x650=H4..H7、0x660=H0..H3）：

```
sig  = SHA256(APK 签名证书 DER)                       # 本包 1614211d7979dd4a…da54
h1   = SHA256(A || sig || B || "blob-v2" || bind)     # 103 字节消息
h2   = SHA256(h1 || "mac")                            # 35 字节消息
tag  = HMAC-SHA256(key = h2, data = header[0:53] || 密文体)
body = ChaCha20(key = h1, nonce = header[37:49], counter 从 1 开始) XOR 密文体
```

本包实测值：

```
h1  = e363897ed632b07b4b87f96dbe38fa350b62e8170d37a924b66735da39570f2e
h2  = cc209bf3e97a99882cef994371a092d57d331a8572b42d8346e5925628dd424d
tag = 59352a453f665753f961ac04d7ad138f7b1857fef5bcacfa161bcc4cf5bbe2d1   （与头部一致，MATCH）
```

（早期只算 `SHA256(h1||"mac")` 对不上头部 tag，原因是漏掉了外层 HMAC；反汇编 `libguard.so` 0x1d0c 是 HMAC-SHA256（0x36/0x5c ipad/opad），输入为 `header[0:53] || 密文体`，现已验证 `TAG MATCH`，解密结果与先前得到的 `ksu_payload.bin` 逐字节一致，SHA-256 `12b77b8ef542ff119473be46946992a831b960c3c6e8d9081c30fae578fe20ac`。）

错误码（返回值）：-3 容器头/长度异常，-4/-8 绑定不符，-5 内存分配失败，-6 tag 不符，-7 输出分配失败。

复现脚本见交付物 `ksu2_unpack.py`。

---

## 4. 解密后的载荷结构（stage-1）

`ksu_payload.bin`（6,607,623 字节）= 127 行 `#!/system/bin/sh` 脚本 + 一行 `__PAYLOAD_BELOW__` + tar.gz（从 `__PAYLOAD_BELOW__` 下一行由 `tail -n +行号 | tar xz -C /data/local/tmp` 解出）。

### 4.1 tar 内容（8 个文件）

| 文件 | 大小 | MD5 | 作用 |
|---|---|---|---|
| `credpunch` | 2,273,144 | 82801b35d5e147e69217bca2a0ee86a9 | 第 1 段利用程序（arm64 静态、带调试信息） |
| `rootshell` | 2,220,792 | 66b609f751646770cb50bc67a4b7a237 | root 客户端（`-c` / 交互） |
| `rootshelld` | 2,247,368 | d900b744cafac51d4093733b41d287b6 | root 守护进程，监听 `/data/local/tmp/rksh.sock` |
| `libksud.so` | 4,990,848 | b7b87ee9dc0e57a393a28d88055e06fa | KernelSU 用户态 `ksud`（32715，Rust） |
| `ksu32715.ko` | 264,384 | a4d7962344276d44042487cd31af2f83 | 修改版 KernelSU 内核模块（4.19.157-perf+） |
| `rootspawn.ko` | 15,520 | 439ddc0d6f476c1fb1ea957907a4dc38 | 内核态 root 守护启动器（4.19.157-perf+） |
| `run-pedm00.sh` | 915 | f53312d4e513b60f40b71241964cd1f4 | 第 1 段环境变量脚本 |
| `ksu-install-32715.sh` | 2,354 | e9af3903aa5a703fd70c326f5952446e | 第 2 段安装脚本 |

### 4.2 启动脚本（stage-1）流程

1. `D=/data/local/tmp`；定位 `__PAYLOAD_BELOW__` 解 tar，`chmod 755 credpunch rootshell`，`chmod 644 *.ko *.so`。
2. 退出清理 `trap cleanup EXIT INT TERM HUP`：**若 kernelsu 已加载**，删除 `credpunch/rootshell/rootshelld/rootspawn.ko/ksu32715.ko/两个脚本/日志/sock/stage` 并删除自身 `$0`；无论如何都删自身。
3. 幂等：`/proc/modules` 含 `kernelsu` 或 `/sys/module/kernelsu` 存在 → 直接 exit 0。
4. 重启闸：`/data/local/tmp/.rmop.attempt` 记录 boot_id；同一次开机重复运行 → exit 4。
5. 第 1 段：`setsid nohup sh run-pedm00.sh > st1.out 2>&1 &`，最多等 40 秒直到 `/sys/fs/selinux/enforce == 0` 或出现 `/data/local/tmp/credpunch-ready-pedm00.txt`；否则把现场写入 `/sdcard/RMOP-log-MMDD-HHMMSS.txt` 并 exit 5。
6. root 通道：循环 20 次执行 `rootshell -c 'id' | grep -q 'uid=0'`；失败 dump 日志后 exit 6。
7. 第 2 段：`rootshell -c "sh /data/local/tmp/ksu-install-32715.sh"`（输出丢弃，脚本自己写日志 `/data/local/tmp/ksu-install-32715.log`），sleep 3 后检查 `/proc/modules` 有 `kernelsu` → exit 0，否则 exit 7。

---

## 5. credpunch：第 1 段核心利用程序

二进制：arm64 静态 ELF，2,273,144 字节，未 strip，带 DWARF 调试信息（clang 18.0.0 r510928 编译 bionic 静态 libc）。SHA-256 `f3f05d9b3e01ce9d…`。

### 5.1 函数表（Ghidra 符号）

| 地址 | 大小 | 函数 | 作用 |
|---|---|---|---|
| 0x21c14c | 5656 | `main` | 读环境变量、设备门禁、建线程、CMP_REQUEUE_PI、sched_setattr 触发、等待载荷完成 |
| 0x21d764 | 392 | `load_sigfile` | 读 `GL_SIGFILE` 的地址范围表（最多 0x60 组，每组 ≤0x40000），用于 perf 采样命中判定 |
| 0x21d8ec | 1824 | `perf_text_base` | `perf_event_open` 采样内核 IP → 结合签名范围与候选基址（-0x380000、-0x180000、\|0x80000、+0x280000）投票选 KASLR 基址 |
| 0x21e00c | 180 | `plog` | 写日志到 `GL_PLOG`（默认 `/data/local/tmp/plog.txt`） |
| 0x21e0c0 | 3776 | `perf_find_task` | 线程改名 `wkwait`，perf 采样 `GL_STC_OFF` 函数内的 `GL_STC_REG` 寄存器值，找 task_struct；用 `task_slot_ok` 校验 |
| 0x21ef80 | 7300 | `waiter_fn` | waiter 线程：LOCK_PI / WAIT_REQUEUE_PI、按 plan 构造 fake waiter 描述符并“punch”、执行 payload 尾部 |
| 0x220c04 | 232 | `owner_fn` | owner 线程：LOCK_PI target_futex 与 chain_futex |
| 0x220cec | 1280 | `sample_once` | 单次采样回退 |
| 0x2211ec | 212 | `task_slot_ok` | 校验候选地址 `(addr & 0x7fff) % GL_SLOTSTEP(0x1240) == 0` |
| 0x2212c0 | 272 | `punch_buf` | 安装 SIGUSR1 handler、屏蔽信号、忙等 3 亿次，设置 g_src 描述符 |
| 0x2213d0 | 404 | `rk9_verify` | 对 GL_KO 做 FNV 校验（见 5.7） |
| 0x221564 | 200 | `handler` | SIGUSR1 处理：在 ucontext 里找 magic `0x46508001`（FPSIMD）上下文，清零后把描述符拷进去 |

### 5.2 设备门禁

除非设 `GL_FORCE=1`，`main` 执行 `getprop ro.build.display.id; uname -r`，要求输出同时包含 `PEDM00` 和 `4.19.157`（精确 token 列表 `PEDM00,4.19.157`），否则打印 `[fp] ★ 档案不符：本机缺 "…"` 并拒绝执行。这从代码层面把程序锁死在 Find X3 上。

工作模式由 `GL_ATTR` 选择：`cred`（正式打穿）、`wr`、`vwr`、`tchk`、`probe`、`task`、`self`、`wait`、`wake`、`punch`、`trigger`、`all`、`offsets`。`GL_PRIV` 设了以后私有 futex 操作标志由 0x06/0x0b/0x0c 换成 0x86/0x8b/0x8c。`GL_AUTO=1` 时自动做 perf 泄漏。

### 5.3 信息泄漏

- `perf_event_open`（syscall 0xf1）打开 software event（type=1，size=0x88，sample_period=2000 等），mmap ring buffer，ioctl ENABLE/DISABLE（0x2400/0x2401），先反复 mmap 0x8000000 匿名内存并每页写一个字节制造采样，再解析 PERF_RECORD_SAMPLE（type=9）里的 IP（attr.sample_type 含 IP/REG 等）。
- 采到的内核 IP 与签名范围表比对投票，选出出现最多的候选基址；`GL_LEAK=1` 只打印泄漏结果；`GL_MINHIT` 可改最低命中数。
- `perf_find_task`：先 `prctl(PR_SET_NAME, "wkwait")`；开另一个 perf 事件（采样 IP + regs），过滤落在 `base + GL_STC_OFF`（默认 0x2767f0）函数内、寄存器 `GL_STC_REG`（默认 23）的值；统计候选（去重计数），再用 `task_slot_ok` 过滤（`GL_SLOTSTEP=0x1240`、`GL_TASKRANGE`、`GL_NOSLOT` 可调）。失败则用 `sample_once` 取 top3 候选逐一校验。

### 5.4 futex PI + sched_setattr 触发与“punch”写原语

- 两个辅助线程：
  - `waiter_fn`：`FUTEX_LOCK_PI(chain_futex)`；等 owner 起来后调用 `FUTEX_WAIT_REQUEUE_PI(wait_futex, timeout=5s, target_futex)`；随后（cred 模式）等 `g_punch_ok`，然后进入 payload 尾部。
  - `owner_fn`：`FUTEX_LOCK_PI(target_futex)`，再 `FUTEX_LOCK_PI(chain_futex)`。
- 主线程：等两边就绪并确认 `target_futex == owner_tid`；`syscall(0x62, &wait_futex, CMP_REQUEUE_PI(0x8c/0x0c), 1, 1, &target_futex, 0)` 把 waiter 重新排队到 target futex。
- 关键写入原语：`punch_buf(desc)` 设置 SIGUSR1 handler、阻塞 SIGUSR1、空转 300M 次后把全局描述符指针 `g_src` 指向 desc，并清 `g_want_punch`；主线程发现 `g_want_punch` 就 `tgkill(pid, waiter_tid, 10)` 触发信号；`handler` 从 ucontext 的 FPSIMD 区（magic 0x46508001）清零并把 0x200 字节描述符拷入该 FPSIMD 上下文。之后主线程对 waiter_tid 调 `sched_setattr`（syscall 0x112，sched_attr size=0x30、policy=3，nice 依次取 5、6、7…），内核在 PI 链修复/所有权更新路径里按这个伪造的 waiter 结构向目标地址写入。每个 phase 一次 punch + 一次 sched_setattr；`phase%d sched_setattr` 的 nice 值为 phase+5，`GL_RETRY` 会增加对 cred 槽的重复写入次数。

（上述为按反汇编还原的代码行为。）

### 5.4.1 漏洞判定：PI futex / rt_mutex `remove_waiter()` 悬空 waiter（CVE-2026-43499 “GhostLock”）

> 更正（2026-12-20）：本节最初按“线程栈 UAF + WAIT_REQUEUE_PI/CMP_REQUEUE_PI”特征判断为 CVE-2021-3347 一族；后续对 4.19 `remove_waiter()` 和修复历史的核查推翻了该归属——CVE-2021-3347 的修复（`pi_state_update_owner()`，上游 2021-01）在 4.19 分支和 2025-10 编译的 K40 内核里**已经存在**，而本载荷触发的缺陷在 4.19 上**至今没有回合**，对应 **CVE-2026-43499**（上游修复 `3bfdc63936dd`，2026-04-08；4.19 已 EOL 无 backport）。K40 的 Image 反汇编已实证 `remove_waiter()` 仍把 `current` 而不是 `waiter->task` 传给 `rt_mutex_adjust_prio_chain` 并写 `current->pi_blocked_on`，即该漏洞存在。

- 缺陷机制（`kernel/locking/rtmutex.c`，4.19 `remove_waiter()`）：`FUTEX_WAIT_REQUEUE_PI` 的等待者在**自己内核栈**上声明 `struct rt_mutex_waiter rt_waiter`；`FUTEX_CMP_REQUEUE_PI` 回滚/清理路径调用 `remove_waiter(lock, waiter)` 时本应操作 `waiter->task`，却使用了 `current`（执行 requeue 的主/owner 线程）。结果：
  1. `waiter->task->pi_blocked_on` 没有被清空，留下指向等待者已返回/被复用的内核栈上 `rt_waiter` 的悬空指针；
  2. `rt_mutex_adjust_prio_chain()` 收到错误的 `task` 参数，后续对该等待者任务做优先级变更（`sched_setattr` 等）时，会把攻击者放在同一栈槽里的假 `rt_mutex_waiter` 当作真实 waiter 走 `rt_mutex_dequeue`/rb-tree 删除路径，得到受限的内核写。
- 最直接的证据是伪造结构正好是 4.19 的 `struct rt_mutex_waiter` 布局：handler 把 512 字节写进 `rt_sigreturn` → `restore_fpsimd_context()` 的栈上局部 `struct user_fpsimd_state fpsimd`；以 fpsimd+0xe8 为 waiter 起点时，
  - `+0x118 = waiter+0x30 = waiter->task = init_task`
  - `+0x120 = waiter+0x38 = waiter->lock = base+SCRATCH`
  - `+0x128 = waiter+0x40 = waiter->prio = 0x82`
  与 4.19 `struct rb_node tree_entry(0x00) / pi_tree_entry(0x18) / task(0x30) / lock(0x38) / prio(0x40)` 逐字段吻合。内核在 `sched_setattr` 触发的 `rt_mutex_adjust_prio_chain` 中对这个假 waiter 调 `rb_erase`，由 `__rb_change_child()`/`tmp->__rb_parent_color = pc` 产生 `*(X)=V` 与附带的 `*(V)=X-8` 写入。
- 版本/构建窗口：4.19 主线在 2021 年后已修复 CVE-2021-3347，但 `remove_waiter()` 误用 `current` 的逻辑一直保留到 4.19 EOL；K40（4.19.157-perf-g92c089fc2d37，2025-10-29 编译）和 Find X3（同为 4.19 vendor 基线，Android 14 构建）都在 2026-04-08 上游修复之前，且 4.19 没有该修复的 backport ⇒ 满足利用前提。
- 辅助条件（不是提权漏洞）：`perf_event_open` 内核 IP 采样用于泄漏 KASLR 基址和 task_struct。Android 13 的 init 在检测到内核 perf_event LSM hooks 时会把 `sys.init.perf_lsm_hooks=1`，init.rc 随之把 `/proc/sys/kernel/perf_event_paranoid` 设为 -1，并改由 SELinux `perf_event` 类控制；K40 固件的 `plat_sepolicy.cil` 允许 `shell self:perf_event { open kernel read write }`，因此 uid 2000 的 Shizuku/adb shell 可以采样（详见 `/sdcard/cccodroid/rmop/报告-K40适配.md`）。`finit_module` 加载未签名模块依赖 `CONFIG_MODULE_SIG=n`（K40 和 Find X3 内核均如此），模块版本校验还受 `CONFIG_MODVERSIONS=y` 限制。
- 结论：**主漏洞是 CVE-2026-43499（rtmutex `remove_waiter()` 悬空 waiter / 内核栈 UAF）**；Find X3 与 K40 的具体偏移/栈槽相对偏移各自按镜像推导（K40 恰好同为 `fpsimd+0xe8`）。

### 5.5 写入计划（waiter_fn 的 plan）

描述符是 0x200 字节结构体，关键字段偏移：`+0xe8`（232）、`+0xf0`（240）、`+0xf8`（248）、`+0x118`（280，固定 `base + INITTASK_OFF`）、`+0x120`（288，随 phase 递增的 scratch 指针 `lVar14 + phase*0x100`）、`+0x128`（296，固定 0x82）。
计划项类型（kind）：

| kind | 来源 | 描述符设置 |
|---|---|---|
| 0 | `GL_IDENT`（off=0x7f0）、`GL_ZEROOFF` 列表、收尾的 `0x8e8`（pi_blocked_on） | `+0xe8 = base-8+off`，`+0xf8 = 0`（对 base+off 写清零） |
| 1 | 默认 cred 槽、`GL_RCRED` | `+0xe8 = base+SCRATCH_OFF`，`+0xf8 = base+TASK_CRED/REALCRED`（安装 cred 指针） |
| 2 | `GL_ZEROSIG`(SIGENFORCE_OFF)、`GL_MECH`(PARANOID_OFF)、`GL_PRESELINUX`(SELINUX_OFF)、`GL_FIXUID` | `+0xe8 = base+off-8`，`+0xf8 = 0` |
| 3 | `GL_PERM` | `+0xe8 = base+SELINUX_OFF`，`+0xf8 = +1` |
| 4 | `GL_BUMP` | `+0xe8 = base+INITCRED_OFF-8`，`+0xf8 = lVar14` |
| 5 | `GL_WRITE` 列表 `"addr:value,addr:value"` | `+0xe8 = value`，`+0xf8 = base+addr`（任意写） |

`GL_PLANONLY` 只构造计划不执行。收尾默认还会加一个 `kind 0, off=0x8e8`（清 `pi_blocked_on`）。

### 5.6 Find X3 硬编码内核偏移（`run-pedm00.sh` 导出 / 代码默认值）

| 环境变量 | 值 | 含义（按代码与脚本注释） |
|---|---|---|
| `GL_SELINUX` | 0x3a64000 | selinux_state 区域偏移 |
| `GL_SCRATCH` | 0x3a64800 | 临时区（selinux+0x800） |
| `GL_INITTASK` | 0x299cc40 | init_task |
| `GL_INITCRED` | 0x29acf08 | init_cred |
| `GL_SIGENFORCE` | 0x29bc370 | selinux enforcing 变量 |
| `GL_PARANOID` | 0x298e254 | perf_event_paranoid |
| `GL_CROFF` | 0x7e0 | task_struct→cred |
| `GL_REALCRED` | 0x7d8 | task_struct→real_cred |
| `GL_ADDRLIM` | 0x40（默认） | 地址范围限制 |
| `GL_STC_OFF` | 0x2767f0 | 含 prctl 的函数（perf_find_task 用） |
| `GL_STC_REG` | 23 | 该函数采样寄存器 |
| `GL_SLOTSTEP` | 0x1240 | task_struct 槽步长校验 |
| `GL_COMM` | 0x7f0 | task->comm |
| `GL_PIBO` | 0x8e8 | task->pi_blocked_on |
| `GL_KO` | /data/local/tmp/rootspawn.ko | 要加载的模块路径 |
| `GL_PLOG` | /data/local/tmp/credpunch-log-pedm00.txt | 日志 |
| `GL_ATTR` | cred | 模式 |
| `GL_AUTO` | 1 | 自动 perf 泄漏 |
| `GL_PERM` | 1 | kind 3（SELinux 放开） |
| `GL_ZEROSIG` | 1 | kind 2，清 SIGENFORCE |
| `GL_RCRED` | 1 | kind 1，写 real_cred |
| `GL_RETRY` | 2 | cred 槽重复写 2 次 |
| `GL_EXEC` | `echo READY > /data/local/tmp/credpunch-ready-pedm00.txt; echo ksuhelper > /sys/power/wake_lock 2>/dev/null; sync; sleep 600` | root 后 fork 执行的命令 |

`main` 打印的 `plan_n` 由上述开关汇总：`GL_PERM=1, GL_ZEROSIG=1, GL_RCRED=1, GL_RETRY=2` 且无 `GL_NOPICLEAR` → **plan_n = 7**（1 基础 + perm + zerosig + rcred + retry×2 + pi_blocked_on 清理 + 基础 cred 槽）。

### 5.7 credpunch 尾部 payload（waiter 变 root 之后）

按顺序执行（`g_dbg_stage` 1→4）：

1. 记录 `getuid/geteuid/kill(1,0)` 结果，用于确认确实拿到 uid 0。
2. `GL_CP="src|dst"`：复制文件，`chown 0:0`、`chmod 0755`；若 dst 以 `/data/adb/` 开头先 `mkdir /data/adb 0700`。
3. `GL_INSTALL`：`mkdir /data/local/tmp/rm`，`mount("tmpfs", "/data/local/tmp/rm", "tmpfs", 0, "mode=0777")`，把 `GL_SRC`（默认 `/system/bin/sh`）拷成 `/data/local/tmp/rm/sh`，属主 0:0、权限 0755（tmpfs 挂载后文件 SELinux 标签/属性干净）。
4. `GL_KO` 加载：
   - 先 `rk9_verify(path)`：
     - `GL_NOCHK` 存在 → 打印 `[ko] GL_NOCHK=1，跳过 ko 校验`，返回通过。
     - 计算 FNV-1a 风格哈希：`h = 0x14650fb0739d0383; h = (h ^ byte) * 0x100000001b3 mod 2^64`，并统计字节数。
     - 期望值硬编码：长度 **0x3bc8 = 15,304** 字节，哈希 **0xa333732bad2fb262**（“rk9”档案指纹）。
     - 命中 → `[ko] 校验通过 %ld 字节 fnv=…`，返回 1。
     - 不命中 → 打印 `[ko] 注意：与档案指纹不同`、期望/实际值，再判断：
       - 设了 `GL_CHK=1` → 打印 `[ko] GL_CHK=1 严格模式 → 拒绝加载`，返回 0；
       - 未设且实际长度 **< 0x25801（153,601）** → 打印 `[ko] 继续加载（调试模式；GL_CHK=1 可严格校验）`，返回 1；
       - 未设且 ≥ 0x25801 → 打印 `[ko] 量级不符（rk9 是 15KB 级、kernelsu 是 250KB 级）→ 拒绝，避免塌机`，返回 0。
     - **实际情况**：随包 `rootspawn.ko` 是 15,520 字节（0x3ca0），哈希 `0xe5ffe34768f26d2e`（按同一 FNV 算法）——与档案指纹 15,304/0xa333732bad2fb262 不一致（相差 216 字节，可能是作者换了 rootspawn 构建而没更新常量/或档案指纹属于另一个 rk9 版本）。但它 < 153,601，走“调试模式”放行。若日后有人把大模块（如 `ksu32715.ko`）传给 `GL_KO`，会被量级检查硬拒。
   - 通过后 `open(path)`，若无 `GL_KOPARAM`：写 `0` 到 `/proc/sys/kernel/kptr_restrict`，读 `/proc/kallsyms` 找 `kallsyms_lookup_name` 地址，生成本地参数 `ksu_boot=0x%lx,2`；若找不到且路径不含 `kernelsu` 就直接跳过加载。
   - `syscall(0x111, fd, params, 0)` = `finit_module`。`run-pedm00.sh` 里 `GL_KO=/data/local/tmp/rootspawn.ko`，所以这里加载的是 **rootspawn**（注释明确警告：不要在这里加载 kernelsu，打穿后的任务里 finit_module kernelsu 会导致整机冻死；且 ksu32715.ko 是 250KB 级，留给第 2 段用 insmod 加载）。
   - 支持 `GL_KOPARAM` 直接指定参数、`GL_DMESG=1` 或文件路径 dump 内核日志。
5. `GL_EXEC` 门禁：读 `/proc/thread-self/status` 的 `Uid:`，仅当 real=0 且 effective=0 时 fork `/system/bin/sh -c "$GL_EXEC"`（父进程保持 waiter 存活并 `sleep(1)` 死循环）。
6. `GL_EXECBIN` 可 `execve` 指定程序；`GL_EXEC` 条件不满足则不执行。

`main` 末尾还会读 `perf_event_paranoid`、`/sys/fs/selinux/enforce`、`/proc/modules` 打印状态，`cred` 模式永不退出（`sleep 0xe10` 循环保活）。

### 5.8 全部 `GL_*` 环境变量（二进制中共 70 个）

`GL_ADDRLIM` `GL_ATTR` `GL_AUTO` `GL_BUMP` `GL_CHK` `GL_CP` `GL_CROFF` `GL_DIR2` `GL_DMESG` `GL_EXEC` `GL_EXECBIN` `GL_FIXUID` `GL_FORCE` `GL_IDENT` `GL_INITCRED` `GL_INITTASK` `GL_INSTALL` `GL_IPF` `GL_KO` `GL_KOPARAM` `GL_LEAK` `GL_LEAKDBG` `GL_MECH` `GL_MINHIT` `GL_MINVOTE` `GL_NARROW` `GL_NOCHK` `GL_NOPICLEAR` `GL_NOPUNCH` `GL_NOSLOT` `GL_NTRIG` `GL_OFF` `GL_PARANOID` `GL_PERIOD` `GL_PERM` `GL_PLANONLY` `GL_PLOG` `GL_PRESELINUX` `GL_PRIV` `GL_PTOFF` `GL_RCRED` `GL_REALCRED` `GL_REGSCAN` `GL_RETRY` `GL_SCRATCH` `GL_SELINUX` `GL_SIGENFORCE` `GL_SIGFILE` `GL_SLOTSTEP` `GL_SRC` `GL_STC_OFF` `GL_STC_REG` `GL_TASKINIT` `GL_TASKRANGE` `GL_TASK_ADJ` `GL_TCHK_OFF` `GL_TMODE` `GL_VADD` `GL_VOFF` `GL_VTGT` `GL_VTGT_OFF` `GL_VVAL` `GL_WINLEN` `GL_WRITE` `GL_WR_OFF` `GL_WR_SCRATCH` `GL_WR_TARGET` `GL_WR_VALUE` `GL_ZEROOFF` `GL_ZEROSIG`

补充：`run-pedm00.sh` 还 export 了 `GL_COMM=0x7f0` 和 `GL_PIBO=0x8e8`，但当前这版 credpunch 二进制里没有直接以字符串形式读取这两个变量（GL_IDENT 用的 0x7f0 和收尾清理 pi_blocked_on 的 0x8e8 都是代码里硬编码的），属于脚本遗留/说明性参数。

---

## 6. rootspawn.ko（rk9 / root 守护启动器）

| 项目 | 值 |
|---|---|
| 大小 | 15,520 字节 |
| 类型 | ELF64 REL（arm64 ko），未 strip |
| vermagic | `4.19.157-perf+ SMP preempt mod_unload modversions aarch64` |
| 模块名 / 描述 | `rootspawn` / `rootspawn: bootstrap a root shell daemon from module_init` |
| license | GPL |
| 编译 | Android clang 11.0.2 |
| MD5 | 439ddc0d6f476c1fb1ea957907a4dc38 |

函数：`rk_init`（module_init）、`rk_exit`（module_exit）、`rk_run`、`rk_dump_struct`、`rk_find_path`、`rk_write_file`、`rk_write`（procfs write）、`rk_read_file`。

### 6.1 init_module 行为

1. `kmalloc(0x400)`，拼一条很长的 shell 命令：
   `echo '--- rootspawn init ---' > /data/local/tmp/rootspawn_init.txt; id >> …; getenforce >> …; rm -f /data/local/tmp/rksh.sock; if [ -x /data/local/tmp/rootshelld ]; then /data/local/tmp/rootshelld >> … 2>&1; echo 'daemon started' >> …; else echo 'rootshelld missing' >> …; fi; echo '--- end ---' >> …`
2. `rk_run(cmd, dump=1, off=0xffffffffffffffff, wait=1)`：
   - `call_usermodehelper_setup("/system/bin/sh", argv={"/system/bin/sh","-c",cmd}, envp={HOME=/, PATH=/system/bin:/system/xbin:/sbin}, GFP_KERNEL)`；
   - dump=1 时 `rk_dump_struct` 遍历 `subprocess_info` 的前 0x100 字节，把指针槽及其指向的可打印字符串写 `/data/local/tmp/rootspawn_dump.txt`（调试用）；
   - off==-1 时 `rk_find_path` 在结构体里找指向 `argv` 指针的槽，再取前一个槽（path 指针），用 `probe_kernel_read` 验证它指向以 `\0` 开头的可读内核/用户地址，把该槽改写成常量 `"/system/bin/sh"`（强制 UMH 的执行路径，绕过原路径解析问题）；
   - `call_usermodehelper_exec(info, UMH_WAIT_PROC=2)` 同步等待；打印 `rootspawn: umh ret=%ld off=0x%lx`。
3. `proc_create("rootspawn", 0666, NULL, &rk_fops)`；成功打印 `6rootspawn: ready`，失败返回 -12。

### 6.2 /proc/rootspawn 控制面（rk_write）

任何进程**向 `/proc/rootspawn` 写入任意数据**（只在 `/proc` 权限检查后触发 write 回调，不看写入内容）都会：

1. 从 `/data/local/tmp/rootspawn_cmd` 读命令（≤1024 字节，去掉末尾 `\n`/`\r`），空文件返回 -EINVAL。
2. 从 `/data/local/tmp/rootspawn_opt` 读选项（≤256 字节，空格/换行/制表符分隔）：
   - `off=<addr>`：指定 path 补丁偏移（默认 -1 自动找）；
   - `base=<addr>`：设置调试打印用的 `g_base`；
   - `dump=0`：关闭结构 dump。
3. 拼 `"<cmd> > /data/local/tmp/rootspawn_out.txt 2>&1"`，调 `rk_run(cmd, dumpflag, off, wait=0)` 异步以 root 执行；成功返回写入字节数。

效果：模块一旦加载，**任何 uid 只要能在 `/data/local/tmp` 写两个文件（该目录 shell 可写）并写 `/proc/rootspawn`（0666，可能需要 SELinux 允许），就能让内核以 root 跑任意 shell 命令**，结果输出在 `/data/local/tmp/rootspawn_out.txt`。这是一个设计上的持久 root 后门，直到重启模块卸载/消失。`rk_dump_struct` 可能把内核指针泄漏到 `/data/local/tmp/rootspawn_dump.txt`。

`rk_write_file` 用 `filp_open(path, O_WRONLY|O_CREAT|O_TRUNC, 0644)`（从反汇编看 `kernel_write` 参数略怪，但意图是写文件）、`filp_close`。`rk_read_file` 用 `filp_open` + `kernel_read`。

---

## 7. ksu32715.ko（修改版 KernelSU 32715）

| 项目 | 值 |
|---|---|
| 大小 | 264,384 字节 |
| 类型 | ELF64 REL arm64 ko，未 strip，BuildID[xxHash] 9a9863332efb3e0c |
| MD5 / SHA-256 前缀 | a4d7962344276d44042487cd31af2f83 / 4ffdedb2daa45741… |
| vermagic | `4.19.157-perf+ SMP preempt mod_unload modversions aarch64` |
| 模块名 / author / 描述 | `kernelsu` / weishu / Android KernelSU |
| 编译 | Android clang 11.0.2 |
| 版本串 | `welcome to KernelSU version 32715, package name me.weishu.kernelsu` |
| 源码路径线索 | `/home/dev/gl419/src/ksu/kernel/infra/file_wrapper.c`、`ksu54` 系列日志 |

### 7.1 模块参数（`.modinfo`）

| 参数 | 类型 / 默认 | 说明 |
|---|---|---|
| `kln` | ulong | `/proc/kallsyms` 中 `kallsyms_lookup_name` 地址 |
| `ksu_boot` | `<kln_addr>,<level>` | 延迟入口（KernelSU deferred entry） |
| `level` | int | 5.4 bring-up 级别：0=inert，1=hooks，2=full |
| `enforce_after` | int，默认 1 | 注入 SELinux policy 后恢复 Enforcing |
| `allow_shell` | bool | 允许 shell 域在 init 阶段获得 root（`shell is allowed at init!`） |
| `dbg` | bool | 把 bring-up 状态写到 `/data/local/tmp`（`/data/local/tmp/ksu54_status.txt`） |
| `nohooks` | int | 跳过 sys_call_table hook（4.19 调试） |
| `probe` | int | init 时跑 sys_call_table 探测（4.19 调试） |
| `norc` | bool | 不处理自定义 rc |
| `bundled` | bool | 使用内置 LKM |
| `seed_uid` | int | 调试：给某个 uid 预置 allow_su profile |
| `unhook` | 只写 | 注销 reboot kprobe |

### 7.2 加载时行为（`ksu_boot=0x<kln>,2 enforce_after=1 allow_shell=1`）

- 因为 `kln` 是运行时从 `/proc/kallsyms` 取来的（步骤见 8.2），模块用 `kallsyms_lookup_name` 解析内核符号，绕开 4.19 不导出符号的问题。
- 日志标记 `KSU54-EXIT-ENTER / KP-DONE / END`；做 SELinux policy 注入：`security_read_policy` → `policydb_read` → 往 policydb 加 type/typeattribute/filename_trans → `policydb_write` → `security_load_policy`，成功后 `avc_ss_reset` 清 AVC 缓存；恢复 Enforcing（或 `enforce_after=0` 保持）；失败会尝试 selinuxfs 路径。
- 安装 `sys_call_table` 直接 hook（`verify failed for nr=%d` 校验原函数地址，保存快照，失败则恢复表）。
- 注册 kprobe/reboot 钩子、input kprobe（`unregister input kprobe`）。
- **OPPO 专用补丁**（`oplus_*`，只在 ColorOS 内核里有这些符号，找不到就 `skip patch` 不应崩）：
  - `oplus_invoke_syscall`：找 kill site，把 `0x%08x %08x` 两字打 NOP（`nop oplus kill site rc=%d`）；
  - `oplus_root_check_succ`：补丁；
  - `oplus_root_reboot`：补丁（若内核是 inline kill 则只有此符号缺失的提示）；
  - 打印 `oplus_root_check_succ @…` / `oplus_root_reboot @…` 的原始指令。
- Feature 注册日志：`adb_root`、`kernel_umount`、`sulog`、`selinux_hide`、`shell_su_adb_only`、`su_compat`；对应 `libksud.so` 里的 Feature 描述（ADB Root、Kernel Umount、SU Log、SELinux Hide、Shell SU ADB Only、SU Compatibility Mode）。
- 域与文件：创建/使用 `u:r:ksu:s0`（回退 `u:r:shell:s0`、`u:r:su:s0`）；`/data/adb/ksu/.allowlist`、`/data/adb/ksu/lib/libadbroot.so`、`/data/adb/ksud`；执行 `u:r:ksu:s0 root -- /data/adb/ksud post-fs-data|services|boot-completed`。
- 管理包名 `me.weishu.kernelsu`；`ksu54 perm: uid=%d manager=%d granted=%d allow=%d` 权限判定；manager 的 ksud bootstrap 关闭 seccomp。

---

## 8. libksud.so 与安装脚本

### 8.1 libksud.so

- 4,990,848 字节，arm64 PIE 可执行（尽管扩展名 .so），stripped；Rust 编写（Ghidra 可分析但函数数量太大，完整反编译中途停止，已导出全部 33,911 行字符串到 `libksud.strings.txt`，关键逻辑以字符串/符号为准（路径含 `/home/runner/.cargo/registry/...`，依赖 `chacha20`、`goblin`、`zip`、`bzip2`、`unwind` 等），即 KernelSU 用户态 `ksud` 32715 构建。
- 关键路径：`/data/adb/ksu/`、`/data/adb/ksu/bin/{ksud,busybox,resetprop,bootctl}`、`/data/adb/ksu/lib/libadbroot.so`、`/data/adb/ksu/log/`、`/data/adb/ksu/module_configs/`、`/data/adb/ksu/profile/selinux/`、`/data/adb/ksu/.allowlist`、`/data/adb/ksu/.ksurc`、`/data/adb/ksu/.feature_config`、`/data/adb/ksu/sulogd.lock`、`/data/adb/ksud`、`/data/adb/ksud.ko`、`/data/adb/modules/`、`/data/adb/modules_update/`、`/data/adb/metamodule/`。
- 内嵌 LKM 列表：`android12-5.10_kernelsu.ko`、`android13-5.10`、`android13-5.15`、`android14-5.15`、`android14-6.1`、`android15-6.6`、`android16-6.12`、`android17-6.18`；带 GKI `load_info` BTF/bootstrap 修补（`ksu_bootstrap`、`__text.ksu_bootstrap` 等）。
- 子命令（字符串可辨）：`su`、`sulog`、`resetprop`、`boot`（`patch/restore/flash/backup/out/kmi/partition/cmdline/enable-adbd/no-install/ramdisk`）、`kmi`（`current-kmi/supported-kmis/is-ab-device/default-partition/available-partitions/slot-suffix`）、`late-load`、`services`、`post-fs-data`、`boot-completed`、`install`、`uninstall`、`module/modules`、`feature`、`profile`、`manage`、`set-manager`、`apk`、`global_mnt`、`extract-binary`、`refresh`、`debug`、`-V`、`debug version` 等。
- Feature 名：`su_compat`、`kernel_umount`、`sulog`、`selinux_hide`、`shell_su_adb_only`、`adb_root`。
- 安装脚本用 `libksud.so -V` 和 `libksud.so debug version` 验版本。

### 8.2 ksu-install-32715.sh（第 2 段）

脚本头注释原文要点：Find X3 (PEDM00 / 3101) 第 2 段：加载 32715 版 kernelsu.ko；`enforce_after=1` 会在 policy 注入后立刻收回 Enforcing，收回后 `/data/local/tmp/rksh.sock` 就连不上——本脚本必须一次跑完所有事，之后只能靠 `/data/local/tmp/libksud.so`（shell_data_file，shell 可执行）走 execve 钩子。

步骤：

1. 日志写 `/data/local/tmp/ksu-install-32715.log`（`exec >> log 2>&1`），打印时间、`id -u`、`getenforce`、`/proc/modules` 中 rootspawn/kernelsu。
2. 若 `kernelsu` 已在 `/proc/modules` → `[abort] …__exit 不执行，热替换不可靠 → 重启后重来`，exit 2。
3. 检查 `/data/local/tmp/ksu32715.ko` 存在；**md5 必须等于 `a4d7962344276d44042487cd31af2f83`**（实测吻合），防“又装上 30004 的旧链路”，不符 exit 3。
4. `KLN=$(grep -w kallsyms_lookup_name /proc/kallsyms | head -1 | cut -c1-16)`；空则 exit 1。
5. `chcon -R u:object_r:ksu_file:s0 /data/adb/ksu`、`chcon u:object_r:ksu_file:s0 /data/adb/ksud`。
6. `insmod /data/local/tmp/ksu32715.ko ksu_boot=0x$KLN,2 enforce_after=1 allow_shell=1`；sleep 3；打印 `/proc/modules` 中 kernelsu、`getenforce`、dmesg 里 KernelSU/ksu54 行。
7. `chmod 755 /data/local/tmp/libksud.so`，执行 `libksud.so -V`、`libksud.so debug version`；最后再打印 `getenforce`。

---

## 9. 与红米 K40（HyperOS 1.0.10.0.TKHCNXM，alioth）的兼容性判定

### 9.1 对比

| 项目 | Find X3（目标） | 红米 K40（alioth） |
|---|---|---|
| 机型/系统 | PEDM00，ColorOS 14.0.0.3101（构建 32715） | M2012K11AC，HyperOS 1.0.10.0.TKHCNXM（Android 13） |
| 内核版本 | 4.19.157-perf+ | `4.19.157-perf-g92c089fc2d37`，\#1 SMP PREEMPT Wed Oct 29 11:41:46 UTC 2025，clang 10.0.7 |
| vermagic | `4.19.157-perf+ SMP preempt mod_unload modversions aarch64` | `4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64` |
| 模块签名 | 无（MODULE_SIG 未开，K40 `CONFIG_MODULE_SIG is not set`） | 同左 |
| MODVERSIONS | 模块带 `__versions` CRC 表（针对 Find X3 内核符号 CRC 生成） | K40 `CONFIG_MODVERSIONS=y`，CRC 由自身符号生成，必然不同 |
| 内核配置 | 未知（ColorOS） | PREEMPT=y、MODULES=y、MODULE_UNLOAD=y、KALLSYMS_ALL=y、SELINUX=y、SELINUX_DEVELOP=y、IKCONFIG=y、DEBUG_INFO=y、KASAN 未开、4K 页/39-bit VA |
| credpunch 偏移 | 针对 Find X3 构建硬编码（0x29acf08 init_cred、0x3a64000 selinux 等） | 同一构建才有效；K40 镜像 md5 `f284895421afabdc73005ba51b6f30b7`、50,579,472 字节，符号布局/配置不同 |
| OPPO 补丁 | ksu32715.ko 内置 `oplus_invoke_syscall`/`oplus_root_check_succ`/`oplus_root_reboot` 补丁 | K40 内核没有这些 OPPO 符号，会走 skip 分支；但其余 hook/policy 注入逻辑也依赖具体内核结构 |

### 9.2 为什么不能直接用

1. **vermagic 精确不匹配**：两个 `.ko` 的 vermagic 都是 `4.19.157-perf+`，K40 是 `4.19.157-perf-g92c089fc2d37`；内核模块加载第一步比对 vermagic 就会返回 `EXEC_FORMAT ERROR / version magic … should be …`，模块根本进不了 init。
2. **modversions CRC 不匹配**：即使改掉 vermagic，`__versions` 里 `module_layout` 等符号的 CRC32 是按 Find X3 的 vmlinux 算的，K40 上会报 `disagrees about version of symbol module_layout` 等而拒绝加载。
3. **credpunch 的所有内核偏移和 OPPO 专属行为都是按 Find X3 内核构建硬编码的**：`GL_INITCRED=0x29acf08` 等是相对 KASLR 基址的符号偏移；K40 内核构建不同，偏移必然不同。把 Find X3 的偏移套到 K40 上，futex 原语会把数据写到随机/错误的 kernel 地址，大概率直接 panic 或砖。此外 `main` 还硬性检查 `ro.build.display.id` 和 `uname -r` 必须含 `PEDM00`/`4.19.157`（除非 `GL_FORCE=1`）。
4. **KSU 模块里的 OPPO 专属补丁和 `ksu54` 逻辑**：`oplus_*` 补丁对 MIUI/HyperOS 没有意义；SELinux policy 注入、sys_call_table hook、kprobe 都依赖 4.19.157 Find X3 的具体结构布局；`ksu32715.ko` 是 250KB 级，`rk9_verify` 的量级检查也会拒绝把它当 rk9 传。
5. 另外，第 1 段利用要求 `perf_event_open` 能采样到内核 IP（`perf_event_paranoid` 限制）并且 PI futex 路径存在对应行为；Find X3 的旧内核（2024 年构建）与 K40 的 2025-10-29 构建安全补丁状态不同，是否仍可触发本身也是未知数，不应在真机上盲目试。

### 9.3 理论上要怎样才能在 K40 上实现类似效果

- 重新为 alioth 的 4.19.157-perf-g92c089fc2d37 编译 KernelSU（或其它 LKM 方案）：用小米公开的 K40 内核源码、匹配的编译器/配置，处理 MODVERSIONS（与目标内核符号 CRC 对齐或关闭 modversions）、保持 vermagic 与 K40 一致。
- `credpunch` 这一整套必须针对 K40 镜像重新逆向：重新找 `init_task`/`init_cred`/`selinux_state`/`selinux_enforcing`/`perf_event_paranoid` 等符号的偏移、task_struct 内 cred/real_cred/pi_blocked_on/comm 偏移、以及 `perf_find_task` 的 `GL_STC_OFF`/`GL_STC_REG`/`GL_SLOTSTEP` 等参数；还要确认该 2025 年构建的 futex/perf 行为是否仍可触发。这不是改几个数字就能保证成功的，任何写入错误都有可能变砖。
- 更稳妥的常规路线是解锁 BootLoader 后刷 Magisk/KernelSU 修补的 boot 镜像（无需内核内漏洞），但解锁本身有数据清除/保修等代价。

### 9.4 2026-12-20 K40 适配结果（离线部分已完成，真机待验证）

- 已针对 K40 镜像完成 `credpunch` 适配包：`/sdcard/cccodroid/rmop/k40/`（patched `credpunch` 收尾清理 0x8e8→0x8d8、`k40.sig`、`run-alioth.sh`、`k40-stage.sh` + `rootshell`/`rootshelld`），完整推导/证据/使用方式见同目录 **`/sdcard/cccodroid/rmop/报告-K40适配.md`**。
- 主要新结论：
  1. 漏洞归属更正为 **CVE-2026-43499**（K40 已含 CVE-2021-3347 的 `pi_state_update_owner` 修复，但仍保留 `remove_waiter()` 误用 `current` 的旧逻辑；4.19 EOL 无 2026-04-08 上游修复 backport）。
  2. 原报告认为的 `perf_event_paranoid=3` 阻塞在 K40 实际固件上被 init 机制解除：K40 内核有 perf_event LSM hooks ⇒ init 的 `TestPerfEventSelinux` 设 `sys.init.perf_lsm_hooks=1` ⇒ `init.rc:1280` 把 `/proc/sys/kernel/perf_event_paranoid` 设为 `-1`；`plat_sepolicy.cil:25350` 允许 `shell self:perf_event { open kernel read write }`，Shizuku/adb shell 可做 `credpunch` 所需的线程级内核 IP/寄存器采样。
  3. K40 的符号/结构偏移与栈相对偏移均已按镜像反汇编推导（`waiter = fpsimd+0xe8` 与 Find X3 相同；`task_struct` 0x1140/0x40；`selinux_state` 0x3b05000，enforcing 在 +1）。
  4. 不使用原 `rootspawn.ko`/`ksu32715.ko`（vermagic/MODVERSIONS CRC 不匹配且 KPROBES=n）；改为 `GL_EXEC` 在 uid/eff==0 后直接拉起同载荷的 `rootshelld` 获得持久 root 命令通道。
  5. KernelSU 仍为未完成项：有一个用 CAF 4.19.157 + 精确配置 + xxKSU 编译、vermagic 匹配且空 `__versions` 的候选 `kernelsu.ko`（放在 `k40/ksu/`），但缺少用户态符号绑定加载器且未真机加载验证；boot 镜像 built-in 路线需要解锁 BL 且公开源（4.19.113）无法复现 4.19.157 vendor 内核。
- 尚未在 K40 真机执行；真机验证项和失败排查见 `报告-K40适配.md` §5、§7。

**本报告只做静态分析，没有在 K40 或任何设备上运行过 credpunch / 模块。**

---

## 10. 交付物清单

全部放在 `/sdcard/cccodroid/rmop/`（另有红米 K40 原厂 boot：`/sdcard/cccodroid/boot_ALIOTH_OS1.0.10.0.TKHCNXM.img`）：

```
/sdcard/cccodroid/rmop/
├── 报告.md                     ← 本文件
├── 报告-K40适配.md             ← 红米 K40 适配报告
├── k40/                        ← K40 适配包（credpunch/k40.sig/run-alioth.sh/k40-stage.sh/rootshell/rootshelld；ksu/ 候选模块）
├── ksu2_unpack.py              ← 容器校验+解密复现脚本（已跑通 TAG MATCH）
├── payload/
│   ├── f.bin                   ← APK assets 原加密容器（6,607,708 字节）
│   ├── ksu_payload.bin         ← 解密后的 stage-1 脚本+tar（6,607,623 字节）
│   ├── payload.tar.gz          ← 抽出的 tar.gz
│   ├── run-pedm00.sh / ksu-install-32715.sh
│   ├── credpunch / rootshell / rootshelld / libksud.so
│   └── rootspawn.ko / ksu32715.ko
├── decompiled/
│   ├── credpunch.c             ← Ghidra 全量反编译（2.94MB）
│   ├── fn_main.c、fn_waiter_fn.c 等 12 个按函数拆分的 C
│   ├── dec_rootspawn.ko.c      ← rootspawn.ko 反编译
│   ├── dec_rootshell.c / dec_rootshelld.c
│   ├── dec_libksud.partial.c   ← libksud.so 部分函数反编译（Rust 函数极多，中途停止）
│   ├── libksud.strings.txt / ksu32715ko.strings.txt / rootspawnko.strings.txt
│   ├── dis_all.txt             ← libguard.so 反汇编（capstone）
│   ├── libguard.so
│   └── java/                   ← MainActivity / Guard / AbstractC0000a 等 jadx 源码
└── checksums.txt
```

`ksu2_unpack.py` 复现命令（在本机或服务器均可，纯标准库）：

```
python3 -I ksu2_unpack.py libguard.so f.bin 1614211d7979dd4aafb750fd955ed37f6e0e9d7f0fccd88375d9fa99cd4eda54 out.bin
# 输出：TAG MATCH，out.bin 与 payload/ksu_payload.bin 一致
```

---

## 11. 关键校验值（快速索引）

| 对象 | MD5 | SHA-256 / 备注 |
|---|---|---|
| APK | — | `af12870c00063e4200fc004c8cbbbc0f86ac3ebfddc3658c3379d85b2bbff53d` |
| 签名证书 DER | — | SHA-256 `1614211d7979dd4aafb750fd955ed37f6e0e9d7f0fccd88375d9fa99cd4eda54`（744 B） |
| f.bin | 8c2ff05b90aea7734e279aaa23abc30f | 6,607,708 B |
| ksu_payload.bin | a68574e134df70d0159e740ebca6f4ba | `12b77b8e…fe20ac`，6,607,623 B，以 `#!/system/bin/sh` 开头 |
| credpunch | 82801b35d5e147e69217bca2a0ee86a9 | `f3f05d9b…`，2,273,144 B |
| rootshell | 66b609f751646770cb50bc67a4b7a237 | 2,220,792 B |
| rootshelld | d900b744cafac51d4093733b41d287b6 | 2,247,368 B |
| libksud.so | b7b87ee9dc0e57a393a28d88055e06fa | 4,990,848 B |
| ksu32715.ko | a4d7962344276d44042487cd31af2f83 | 264,384 B，vermagic `4.19.157-perf+ … modversions` |
| rootspawn.ko | 439ddc0d6f476c1fb1ea957907a4dc38 | 15,520 B，vermagic `4.19.157-perf+ … modversions` |
| K40 boot.img | 96acf75a634953f2977e257e95889b75 | SHA-256 `745ef81b4f68fe7f…`（见早期记录） |
| K40 kernel Image | f284895421afabdc73005ba51b6f30b7 | 50,579,472 B，4.19.157-perf-g92c089fc2d37 |
