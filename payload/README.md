# payload 说明（Redmi K40 / alioth，KernelSU LKM + credpunch 提权载荷）

本目录收录本适配在 K40 上实测跑通的设备端载荷与脚本。**仅用于自有设备的安全研究**；使用前请确认所在地区法律，作者不对滥用负责。

> 第三方专有二进制（RMOP-FindX3 载荷里的 `credpunch`、`rootshell`、`rootshelld`）**不随本仓库分发**，需自行从 `RMOP-FindX3-32715-v1.10.apk` 解包获取（见下文「缺失文件与获取方式」）。本仓库提供解包脚本、K40 适配补丁脚本及适配后的脚本/配置。

## 文件清单

| 文件 | 大小（字节） | md5 | 来源 | 用途 |
|---|---:|---|---|---|
| `ksu/kernelsu-k40-munch.ko` | 369,008 | `1b3e4a92144bec5dafcb08815c80e482` | 本仓库构建（源码 `ksu/ksu_k40_safe`，GPL-2.0） | 最终版 KernelSU LKM（xxKSU 32733 / UAPI 6 基础 + K40 改造）。`k40_skip=2` 加载后 Manager（xxKSU 32762）可正常获取 Root |
| `ksu/k40beat2.ko` | 283,200 | `15d0d93be005707df58215cd17546860` | 本仓库构建（源码 `ksu/k40beat/beat.c`） | 心跳见证模块（fsync 版）：每 2 秒写 `/data/local/tmp/k40beat.log`（seq/jiffies/rx/tx/carrier/flags），用于判断加载后内核是否还活着。实测加载的就是此版 |
| `ksu/k40fix.ko` | 40,224 | `3f1d543d2b0972339b7f07563be89a08` | 本仓库构建（源码 `ksu/k40fix/k40fix.c`） | `selinux_state` 修复模块：按 `policydb.policycaps` 重算 credpunch 写脏的 `policycap[0..5]`/`android_netlink_*`/`checkreqprot`/`initialized`，之后 `echo 1 > /sys/fs/selinux/enforce` 可安全切到强制模式（2026-12-20 实测 Enforcing 稳定） |
| `ksu/absloader` | 6,832 | `f9a5024dbc804d0d7c94b017e6ec9a71` | 本仓库（源码 `loader/loader.c`） | freestanding aarch64 加载器：把 `.ko` 的未定义符号按 `/proc/kallsyms` 改写为运行期绝对地址（SHN_ABS）后调 `init_module`，并透传模块参数（如 `k40_skip=2`），向 `/data/local/tmp/ksu-init.log` 写 loader 标记。**加载前需 `echo 0 > /proc/sys/kernel/kptr_restrict`** |
| `ksu/loader.c` | 8,917 | `d059b466a8dd68ae5fa331af304d1d6f` | 本仓库 | `absloader` 源码（无 libc；freestanding，`clang --target=aarch64-linux-gnu -O2 -fno-builtin -nostdlib -static -Wl,-e,_start` 编译，`-fno-builtin` 用于防止 clang 把循环优化成对 `strlen` 的调用）。与设备 `/data/local/tmp/absloader`（md5 f9a5024d…）对应 |
| `ksu/k40-ksu.sh` | 1,666 | `6bd1ae019e042e3e8534547d2ed2ad32` | 本仓库 | 设备端脚本（root 下）：`pstore` 读上次崩溃日志 / `load` 用 absloader 加载 kernelsu.ko（先设 kptr_restrict=0）/ `status` 看模块状态 |
| `k40/k40-stage.sh` | 3,490 | `4ea3b7d26688d571ad8142ecdaabe1f6` | 本仓库（K40 适配） | 在 Shell/Shizuku（uid 2000）下跑 credpunch 提权：把同目录文件拷到 `/data/local/tmp`，启动 `run-alioth.sh`，等待 `enforce=0` + `root-ready-alioth.txt` + `rootshell -c 'id -u'` 为 0（credpunch 残留无效 gid 时 `id` 会报错，故改用 `id -u` / `/proc/self/status` 的 `Uid:`） |
| `k40/k40ctl.sh` | 5,478 | `ec032f4b66d31a8dd004a13b6b84e1d2` | 本仓库 | 设备端全链路 helper（app 本机模式调用）：`status`/`escalate`/`heartbeat`/`ksu`/`fix`/`enforce`/`manager`/`probe`；`escalate` 幂等（已有 rootshell 通道则跳过 credpunch），Shizuku 以 root 启动时直接执行 |
| `k40/run-alioth.sh` | 2,992 | `fea2f4ac0869a27f302ba817177611d7` | 本仓库（K40 适配） | credpunch 的 K40 profile：含全部 `GL_*` 环境变量及逐条注释（K40 偏移 `GL_CROFF=0x7e8`、`GL_REALCRED=0x7e0`、`GL_SELINUX=0x3b05000`、`GL_SCRATCH=0x3b05800`、`GL_INITCRED=0x2dabc28`、`GL_INITTASK=0x2d9bfc0`、`GL_STC_OFF=0x24b400`、`GL_STC_REG=20`、`GL_SLOTSTEP=0x1140`、`GL_SIGFILE=/data/local/tmp/k40.sig`、`GL_FORCE=1` 等），提权后通过 `GL_EXEC` 拉起 `rootshelld` |
| `k40/k40.sig` | 777 | `3e2a21e158c53f46506ab83de6f8e968` | 本仓库（由 K40 vmlinux 符号生成，46 个函数区间） | credpunch `perf_text_base()` 的 KASLR 签名表（`GL_SIGFILE`）：函数区间列表，16 进制 `起始 结束` 每行一条 |
| `ksu2_unpack.py` | 3,031 | `b1ca9fbb7e34f7898d252fedd9b50bf4` | 本仓库 | RMOP 的 KSU2 容器校验+解密脚本（纯标准库，ChaCha20 + HMAC-SHA256），用于从 RMOP APK 的 `libguard.so` / `f.bin` 解出 stage-1 tar 载荷 |
| `patch-credpunch.py` | 4,173 | `e13583661880e620330d95e7d2d8ca72` | 本仓库 | 把 Find X3 原版 `credpunch` 打成 K40 版的脚本（只改两条指令，见下） |
| `k40/credpunch` | 2,273,144 | `1c34a3e8dd7e4dc647a83585824ef502` | RMOP Find X3 载荷派生（**未包含**） | K40 适配版 credpunch（打补丁后）；提权核心 |
| `k40/rootshell` | 2,220,792 | `66b609f751646770cb50bc67a4b7a237` | RMOP 载荷（**未包含**） | root 命令通道客户端：`rootshell -c '<cmd>'` 经 `rksh.sock` 连到 rootshelld |
| `k40/rootshelld` | 2,247,368 | `d900b744cafac51d4093733b41d287b6` | RMOP 载荷（**未包含**） | 提权后由 `GL_EXEC` 拉起的常驻守护进程（监听 `/data/local/tmp/rksh.sock`） |

说明：

- `ksu/kernelsu-k40-munch.ko` 的 vermagic 为 `4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64`，与设备内核一致；模块 `__versions` 为空，必须经 `absloader` 加载。
- `ksu/k40beat2.ko` 是心跳模块的构建产物文件名；源码编译产物名为 `k40beat.ko`（见 `build/build-k40-module.sh`）。
- `k40/credpunch`、`k40/rootshell`、`k40/rootshelld` 与 `k40/k40-stage.sh`、`k40/run-alioth.sh`、`k40/k40.sig` 需放在同一目录（脚本默认 `/data/local/tmp`）再执行 `sh k40-stage.sh`。

## 缺失文件与获取方式（不随仓库分发的三个第三方二进制）

`k40/credpunch`、`k40/rootshell`、`k40/rootshelld` 来自第三方 `RMOP-FindX3-32715-v1.10.apk` 的加密载荷（`com.penm00.oneclick` / libguard.so 的 KSU2 容器）。本仓库**不重分发**这些专有二进制。自己获取步骤：

1. 取得 `RMOP-FindX3-32715-v1.10.apk`，解包拿到 `lib/arm64-v8a/libguard.so` 与 `assets`（或任意位置）里的 `f.bin`（KSU2 容器文件，6,607,708 字节），以及 APK 签名证书 DER 的 SHA-256（本 APK 为 `1614211d7979dd4aafb750fd955ed37f6e0e9d7f0fccd88375d9fa99cd4eda54`，可用 `apksigner verify --print-certs` 或 androguard 提取）。
2. 用 `ksu2_unpack.py` 校验并解密容器：

   ```sh
   python3 payload/ksu2_unpack.py libguard.so f.bin 1614211d7979dd4aafb750fd955ed37f6e0e9d7f0fccd88375d9fa99cd4eda54 payload.bin
   # 输出应包含 "TAG MATCH"；payload.bin 是 gzip 压缩的 tar（6,607,623 字节）
   ```

   （也可以直接从 APK 解出 `libksud.so` 里的载荷；仓库不含 RMOP APK 本体。）

3. 解出 tar 里的 `credpunch`（Find X3 原版，2,273,144 字节，md5 未打补丁版随 RMOP 版本而异），用本仓库的 `patch-credpunch.py` 打成 K40 版：

   ```sh
   python3 payload/patch-credpunch.py /path/to/original/credpunch payload/k40/credpunch
   # 期望输出 md5=1c34a3e8dd7e4dc647a83585824ef502 且打印 OK
   ```

   补丁内容（`patch-credpunch.py` 会自动搜索并替换，仅两条 AArch64 指令）：

   | 文件偏移 | 原（Find X3，`pi_blocked_on=0x8e8`） | 改为（K40，`pi_blocked_on=0x8d8`） |
   |---|---|---|
   | `0x1ec8c` | `mov w9, #0x8e8`（`0x52811d09`） | `mov w9, #0x8d8`（`0x52811b09`） |
   | `0x1ec90` | `mov w1, #0x8e8`（`0x52811d01`） | `mov w1, #0x8d8`（`0x52811b01`） |

4. 把 RMOP 载荷里的 `rootshell`、`rootshelld`（原样，见上表 md5）放到 `payload/k40/`，与 `k40-stage.sh`、`run-alioth.sh`、`k40.sig` 放在一起。

## 使用流程（设备端）

```sh
# 0) 准备：把 payload/k40/ 下全部文件（含自行补齐的 credpunch/rootshell/rootshelld）和 payload/ksu/ 下文件
#    推到 /data/local/tmp，chmod 755。

# 1) 提权（credpunch，约 7 秒；SELinux 变 permissive；临时 root，重启失效）
sh /data/local/tmp/k40-stage.sh
#    成功判据: enfor=0, /data/local/tmp/root-ready-alioth.txt, rootshell -c 'id -u' → 0

# 2) 加载心跳模块与 KernelSU 模块（需 root 通道）
/data/local/tmp/rootshell -c 'echo 0 > /proc/sys/kernel/kptr_restrict'
/data/local/tmp/rootshell -c '/data/local/tmp/absloader /data/local/tmp/k40beat2.ko'
/data/local/tmp/rootshell -c '/data/local/tmp/absloader /data/local/tmp/kernelsu.ko k40_skip=2'
#    期望: init_module -> 0；/proc/modules 显示 kernelsu ... Live；dmesg 见 Crowning manager

# 3) 打开 KernelSU Manager（xxKSU 32762，UAPI 6；官方 3.3.1/3.3.2 与内核 UAPI 不匹配）
```

- `k40-ksu.sh` 用法：`sh k40-ksu.sh pstore|load|status`（`load` 会用 absloader 加载 `/data/local/tmp/kernelsu.ko` 并把 kptr_restrict 置 0）。
- 更详细的原理、偏移与踩坑记录见 `docs/` 下的适配报告。
