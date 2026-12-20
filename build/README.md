# 构建说明（KernelSU LKM for Redmi K40 / alioth，4.19.157）

本目录用于从零复现 `payload/ksu/kernelsu-k40-munch.ko`（最终版 md5 `1b3e4a92144bec5dafcb08815c80e482`）和 `payload/ksu/k40beat2.ko`。

- 目标内核：`4.19.157-perf-g92c089fc2d37`（HyperOS OS1.0.10.0.TKHCNXM，Android 13，alioth）
- vermagic 必须逐字为：`4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64`
- 模块源码：`ksu/ksu_k40_safe/`（unity build，基于 Najip/xxKSU `42423a3` 的 `kernel/` 目录改造，GPL-2.0）
- 加载器源码：`loader/loader.c`；心跳模块源码：`ksu/k40beat/`；偏移验证模块：`ksu/offtest/`、`ksu/hello/`

## 文件

| 文件 | 说明 |
|---|---|
| `build-k40-module.sh` | 一键构建脚本（准备 config → 打补丁 → olddefconfig/modules_prepare → 生成 compile.h/flask.h → 编 kernelsu.ko、k40beat.ko、absloader → 校验 vermagic） |
| `munch-selinux-getneigh.patch` | 给 munch-s-oss 树补回 `android_netlink_getneigh` 字段的补丁（见下文「已知坑 2」） |
| `checksums-payload.txt` | `payload/` 与 `ksu/` 下所有文件的 md5 清单 |

## 环境依赖

- 构建机：x86_64 Linux（原环境为 Ubuntu，可用手机上的 cccodroid 终端或任意云主机）
- 工具链：`clang-10`（Android NDK clang r377782d，或系统 clang-10；**不要**用更新的 clang，内核 4.19 老的编译器选项在新 clang 上可能报错）、aarch64-linux-gnu binutils（`aarch64-linux-gnu-ld` 等）、主机 `gcc`（编译 genheaders）、`make`、`python3`、`binutils`（`strings`）、`patch`、`gzip`、`md5sum`、`git`/`curl`
  - 原构建实际用的是 Android clang `clang-r377782d`（clang 10.0.6），设备内核自身是 clang 10.0.7 for Android NDK 编的；10.0.6 编出的模块已在 K40 上实测加载成功。
- 磁盘：源码树约 1 GB，输出目录约几百 MB

## 获取内核源码（munch-s-oss）

Redmi K40 的 4.19.157-perf HyperOS 内核来自小米 `MiCode/Xiaomi_Kernel_OpenSource` 的 **`munch-s-oss`** 分支（同代 kona 平台，4.19.157）。GitHub 上并没有单独的 alioth 4.19.157 分支（`alioth-r-oss` 是 4.19.113）。

```sh
# 方式 A：git（浅克隆）
git clone --depth 1 --branch munch-s-oss https://github.com/MiCode/Xiaomi_Kernel_OpenSource.git munch-s-oss

# 方式 B：codeload tarball（约 176 MB，解压后目录名 Xiaomi_Kernel_OpenSource-munch-s-oss，需改名）
curl -L -o munch-s-oss.tar.gz \
  https://codeload.github.com/MiCode/Xiaomi_Kernel_OpenSource/tar.gz/refs/heads/munch-s-oss
tar xzf munch-s-oss.tar.gz && mv Xiaomi_Kernel_OpenSource-munch-s-oss munch-s-oss
```

> codeload 不支持 `-C -` 断点续传；若超时需整包重下。带宽有限时先在构建服务器上下载，再 `scp` 到本地。

## 获取设备配置

本仓库已带一份从 K40 设备拉取的 `/proc/config.gz`：

- `configs/k40/device.config`（明文，6499 行）与 `configs/k40/config.gz`（原始）

想自己重新获取：

```sh
adb shell 'cat /proc/config.gz' > config.gz
```

## 构建步骤

```sh
cd k40-kernelsu-repo
./build/build-k40-module.sh --src=/path/to/munch-s-oss --out=/path/to/out-munch
# 可选: --config=configs/k40/device.config  --modsrc=ksu/ksu_k40_safe
#       --toolchain=/path/to/clang-r377782d/bin  --cc=clang-10  --jobs=16
```

脚本做的事：

1. 拷贝/解压设备 config 到 `$OUT/.config`，固定 `CONFIG_LOCALVERSION="-perf-g92c089fc2d37"` 并关闭 `CONFIG_LOCALVERSION_AUTO`（否则 vermagic 会带上 `-dirty`/git hash）。
2. 幂等打 `munch-selinux-getneigh.patch`（检查 `policydb.h` 是否已含 `android_netlink_getneigh`）。
3. `make -C $SRC O=$OUT ARCH=arm64 CC=clang-10 CLANG_TRIPLE=aarch64-linux-gnu- CROSS_COMPILE=aarch64-linux-gnu- LD=aarch64-linux-gnu-ld olddefconfig`，再 `modules_prepare -j`。
   - 老脚本里的 `python` 调用在只有 `python3` 的机器上会报 `python: not found`；脚本会自动在 `$OUT/.bin/python -> python3` 加进 PATH。
4. 若 `$OUT/include/generated/compile.h` 不存在则手写一份（见坑 3）。
5. 若 `$OUT/security/selinux/{flask.h,av_permissions.h}` 不存在，用主机 gcc 编译 `scripts/selinux/genheaders/genheaders.c` 并生成（见坑 4）。
6. `make -C $SRC O=$OUT M=$MODSRC ... CONFIG_KSU=m modules`，拷贝 `kernelsu.ko` 为 `kernelsu-k40-munch.ko`，并校验 vermagic。
7. `make ... M=$REPO/ksu/k40beat modules` 生成 `k40beat.ko`。
8. 用 `clang --target=aarch64-linux-gnu -O2 -fno-builtin -nostdlib -static -Wl,-e,_start` 编译 `absloader`（必须 `-fno-builtin`，否则 clang 会把循环优化成对 `strlen` 的调用而静态无 libc 链接失败）。
9. 打印产物 md5。

### 手动对照（脚本内部使用的命令）

```sh
export PATH=/path/to/clang-r377782d/bin:$PATH
make -C /path/to/munch-s-oss O=/path/to/out ARCH=arm64 CC=clang-10 \
  CLANG_TRIPLE=aarch64-linux-gnu- CROSS_COMPILE=aarch64-linux-gnu- \
  LD=aarch64-linux-gnu-ld olddefconfig
make -C /path/to/munch-s-oss O=/path/to/out ARCH=arm64 CC=clang-10 \
  CLANG_TRIPLE=aarch64-linux-gnu- CROSS_COMPILE=aarch64-linux-gnu- \
  LD=aarch64-linux-gnu-ld -j16 modules_prepare
make -C /path/to/munch-s-oss O=/path/to/out M=$PWD/ksu/ksu_k40_safe ARCH=arm64 CC=clang-10 \
  CLANG_TRIPLE=aarch64-linux-gnu- CROSS_COMPILE=aarch64-linux-gnu- \
  LD=aarch64-linux-gnu-ld CONFIG_KSU=m modules
```

## 已知坑（都踩过）

1. **必须用 munch-s-oss + 设备 config，不能用 CAF 通用树。**
   用 `caf-14700`（CAF msm-4.19.157）或 4.19.113 的 alioth 树编译，`task_struct` 从 `cred` 起整体少/多 8 字节：caf 版 `cred=2016 / sighand=2080 / seccomp.mode=2184`，K40 实际是 **`cred=2024 / sighand=2088 / seccomp.mode=2192 / comm=0x7f0 / parent=1608`**。错位模块会把 `seccomp.mode` 清到 `blocked` 信号集、拿 cred 指针当 sighand 加锁，Manager 永远 `Seccomp: 2`。munch-s-oss 的 `task_struct` 自带小米 vendor 字段（`top_app/inherit_top_app/critical_task/critical_rt_task(CONFIG_PERF_CRITICAL_RT_TASK)/sf_binder_task(CONFIG_SF_BINDER)`），与设备一致；所以设备 config 里这两项小米选项必须保留（`olddefconfig` 后检查 `CONFIG_PERF_CRITICAL_RT_TASK=y`、`CONFIG_SF_BINDER=y`）。

2. **munch-s-oss 要先补 `android_netlink_getneigh` 字段（本仓库 `munch-selinux-getneigh.patch`）。**
   设备 HyperOS 4.19.157 的 `struct policydb` 有 `int android_netlink_getneigh`（与 CAF 一致；设备 `policydb_read` 里 `memset` 0x1f0、`symtab` 从 `p+0x10` 开始），munch 树没有该字段（`symtab` 在 `p+0x8`、sizeof 少 8 字节）。不补的话 `selinux_ss.policy_rwlock` 被算成 `ss+0x1f0` 而设备实际是 **`ss+0x1f8`**，模块 init 走到 `apply_kernelsu_rules` 时在错误地址自旋（dmesg RCU stall，`/proc/modules` 停在 `kernelsu ... Loading`，必须重启）。补丁同时给 `security/selinux/include/security.h` 的 `struct selinux_state` 加回 `bool android_netlink_getneigh;`（保持 `avc` 0x10、`ss` 0x18 不变）。
   补丁后关键偏移（已用 `ksu/offtest` offsetof 测试模块 + 设备 vmlinux 反汇编核对）：`policydb@ss+0x8`、`policy_rwlock=ss+0x1f8`、`latest_granting=ss+0x200`、`selinux_state.avc=0x10`、`selinux_state.ss=0x18`、`sizeof(policydb)=0x1f0`。

3. **`include/generated/compile.h` 要手补。**
   `modules_prepare` 不生成 `compile.h`，而 `ksu_k40_safe/kernel_includes.h` 包含 `<generated/compile.h>`。脚本会写一份（内容见脚本内模板）；字段本身不参与加载校验，vermagic 来自 `utsrelease.h`。

4. **`security/selinux/{flask.h,av_permissions.h}` 要用 genheaders 生成。**
   否则编译报 `fatal error: 'flask.h' file not found`。编译 genheaders 时 include 顺序很关键：`-I$SRC/scripts/selinux/genheaders -I$SRC/include/uapi -I$SRC/include -I$SRC/security/selinux/include`。若把宿主 `linux/capability.h` 误排到前面会触发 `#error New capability defined, please update COMMON_CAP2_PERMS.`（宿主内核头比 4.19 新）。

5. **vermagic 必须精确。**
   检查 `strings kernelsu.ko | grep '^vermagic='`：必须是 `4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64`。`CONFIG_LOCALVERSION_AUTO=y` + 源码树带 git 会变成 `-perf-g92c089fc2d37-dirty` 之类，加载被拒。脚本已强制改写 config。

6. **模块 `__versions` 为空（CRC 未填），靠 absloader 加载。**
   内核 `CONFIG_MODVERSIONS=y` 但模块未用 `Module.symvers` 填 CRC（`__versions` 段 size 0），内核 `check_version` 只告警不拒绝。模块有 224 个未定义符号（其中 165 个内核已导出、59 个未导出，例如 `__arm64_sys_prctl`、`__arm64_sys_seccomp`、`__arm64_sys_execve`、`selinux_state`、`param_ops_int` 等）；`absloader` 读 `/proc/kallsyms` 把这些未定义符号改写为运行期绝对地址（`SHN_ABS`）后调 `init_module`。因此加载前必须 `echo 0 > /proc/sys/kernel/kptr_restrict`（否则 kallsyms 地址全为 0 / `init_module` 返回 `-ENOEXEC`），且脚本输出应显示 `missing=0`。

7. **`CONFIG_KSU=m` 必须传给 make。**
   `ksu/ksu_k40_safe/Makefile` 用 `obj-$(CONFIG_KSU) := kernelsu.o`，不传的话 `modules` 什么都不编。

8. **`ksu_k40_safe/ksu.c` 内部已定义**（不需要外部 Kconfig）：`CONFIG_KSU_LSM_SECURITY_HOOKS 1`、`CONFIG_KSU_TAMPER_SYSCALL_TABLE 1`（`CONFIG_KSU_HACK_ARM64_BRANCH_LINK` 注释掉）、以及 `k40_skip` 模块参数（加载时 `k40_skip=2`：跳过 `setenforce(true)`，其余功能开启）。

9. **`ksu/offtest` 的 Makefile 里 include 路径是硬编码的构建机路径**（`/root/k40adapt/munch-s-oss/...`），只在原构建机上用过；在其他机器上要改路径才能编。`off.c` 也一样硬编码了绝对 include。它仅用于验证偏移，不是运行所需。

10. **在手机上用 cccodroid 的 clang 交叉编译 absloader**：`clang --target=aarch64-linux-gnu -O2 -fno-builtin -nostdlib -static -Wl,-e,_start loader.c -o absloader` 已实测可编出 aarch64 静态 ELF（无 libc 依赖）。

## 加载与验证（设备端，需先有 root）

```sh
# 前提：先跑 payload/k40/k40-stage.sh 拿到 credpunch root（SELinux permissive）
echo 0 > /proc/sys/kernel/kptr_restrict
/data/local/tmp/absloader /data/local/tmp/k40beat2.ko
/data/local/tmp/absloader /data/local/tmp/kernelsu.ko k40_skip=2
# 期望: init_module -> 0；/proc/modules 显示 "kernelsu ... Live"；dmesg 有 "Crowning manager: uid=..."
```

Manager 使用 Najip/xxKSU 32762（UAPI 6，签名在模块 `is_manager_apk()` 白名单内），Manager 进程应显示 `Seccomp: 0` 且 fd 指向 `anon_inode:[ksu_driver]`。
