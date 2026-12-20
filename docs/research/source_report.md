# 红米 K40（alioth）内核源码调研报告

调研日期：2026-12-20
范围：仅离线与服务器（构建机）研究；未在手机上执行任何写入、重启、刷机或内核 exploit。
构建机 工作目录：`构建机:/root/k40adapt/`

## 0. 目标设备内核事实（从原厂 Image 验证）

来源：`构建机:/root/k40rom/unpack/kernel`（md5 `f284895421afabdc73005ba51b6f30b7`，boot.img md5 `96acf75a634953f2977e257e95889b75`）

- `strings kernel | grep "Linux version"`：
  `Linux version 4.19.157-perf-g92c089fc2d37 (builder@pangu-build-component-vendor-727090-8pdx4-w2b4x-lb74b) (clang version 10.0.7 for Android NDK, GNU ld (binutils-2.27-bd24d23f) 2.27.0.20170315) #1 SMP PREEMPT Wed Oct 29 11:41:46 UTC 2025`
- vermagic（strings 验证）：
  `4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64`
- 内嵌配置（`构建机:/root/k40rom/unpack/kconfig.txt`，来自 `extract-ikconfig kernel`，共 5271 个 CONFIG 符号）：
  - `CONFIG_LOCALVERSION="-perf"`
  - `CONFIG_LOCALVERSION_AUTO=y`
  - `CONFIG_PREEMPT=y`、`CONFIG_SMP=y`、`CONFIG_ARM64_VA_BITS=39`、`CONFIG_ARM64_4K_PAGES=y`
  - `CONFIG_MODVERSIONS=y`
  - `# CONFIG_MODULE_SIG is not set`
  - `CONFIG_CC_IS_CLANG=y`、`CONFIG_CLANG_VERSION=100007`
  - `CONFIG_STATIC_USERMODEHELPER_PATH="/system/bin/micd"`（与公开 defconfig 不同，见第 2 节）
  - `CONFIG_IKCONFIG=y`、`CONFIG_IKCONFIG_PROC=y`
- boot 头信息（`构建机:/root/k40rom/unpack/header`）：`os_version=13.0.0`、`os_patch_level=2024-04`
- 构建者域 `pangu-build-component-vendor-...` 是小米内部 pangu 构建系统产物标识。

## 1. Xiaomi 官方开源内核（MiCode）

- 仓库 URL：https://github.com/MiCode/Xiaomi_Kernel_OpenSource
- alioth 相关 ref（`git ls-remote --heads --tags` 全量检查，仅 1 个）：
  - 分支：`alioth-r-oss`
  - 分支 HEAD commit：`2fdca387269615872d4ff798e8da7d33345c1338`
  - 提交时间：2021-03-19 06:56:47 UTC（committer 08:03:54 UTC），作者 `bsp-open <bsp-open@xiaomi.com>`
  - 提交信息：`Kernel: Xiaomi kernel changes for Mi 10S and Redmi K40 Android R`；基于 `QualComm release TAG:LA.UM.9.12.r1-08000-SMxx50.0-1`；使用 `thyme_user_defconfig` 与 `alioth_user_defconfig`。
  - 无 `alioth-s-oss` / `alioth-t-oss` / HyperOS 分支；全仓库 ref 名中只有以上一个含 `alioth`。
- 该分支顶层 `Makefile`：
  - `VERSION=4 PATCHLEVEL=19 SUBLEVEL=113`（即 **4.19.113**，不是设备上的 4.19.157）
- defconfig：
  - `arch/arm64/configs/alioth_user_defconfig` 是指向 `vendor/alioth_user_defconfig` 的符号链接
  - `arch/arm64/configs/vendor/alioth_user_defconfig`：769 行，含 `CONFIG_LOCALVERSION="-perf"`、`CONFIG_LOCALVERSION_AUTO=y`、`CONFIG_IKCONFIG=y`、`CONFIG_MODVERSIONS` 相关选项等
  - 另有 `arch/arm64/configs/vendor/kona-perf_defconfig` / `kona_defconfig`（CAF 通用）。
- 源码获取（已验证可下载，tar 内容完整）：
  - tarball：`https://codeload.github.com/MiCode/Xiaomi_Kernel_OpenSource/tar.gz/refs/heads/alioth-r-oss`
  - 构建机 本地：`构建机:/root/k40adapt/alioth-r-oss.tar.gz` 解压到 `构建机:/root/k40adapt/micode-alioth-r/`（约 999 MB）
- 厂商预编译工具链：Xiaomi 的 MiCode 源码树内**不含** `prebuilts/` 工具链；CAF 树亦不含。设备编译字符串显示：
  - `clang version 10.0.7 for Android NDK`
  - `GNU ld (binutils-2.27-bd24d23f) 2.27.0.20170315`
  - 该 clang 版本字符串与 AOSP 官方 prebuilt 命名均不能一一对应（见第 3 节）。

## 2. OS1.0.10.0.TKHCNXM 是否与 GitHub 公开源码一致

结论：**不一致**。公开 `MiCode/Xiaomi_Kernel_OpenSource` 的 alioth 源码是 2021-03-19 的 Android R（4.19.113）快照；设备 HyperOS 内核是 2025-10-29 构建的 4.19.157 内部版本，提交号未公开。

证据（均已在本机/构建机 验证）：

1. **版本号不同**：公开分支 Makefile `4.19.113`；设备 `Linux version 4.19.157-perf-g92c089fc2d37`。
2. **提交号不在公开仓库**：
   - GitHub API `GET /repos/MiCode/Xiaomi_Kernel_OpenSource/commits/92c089fc2d37` 返回 422 `No commit found for SHA: 92c089fc2d37`。
   - GitHub commit 搜索 `q=92c089fc2d37` 与 issues 搜索均为 `total_count: 0`。
3. **本地版本后缀来自内部 git 仓库**：`CONFIG_LOCALVERSION="-perf"` + `CONFIG_LOCALVERSION_AUTO=y`，`scripts/setlocalversion` 在无 annotate tag 时输出 `-g$(git rev-parse --verify --short HEAD)`；设备后缀 `-g92c089fc2d37` 表明其源码树 HEAD 为私有提交（12 位缩写，且无 `-dirty`，即干净工作树）。
4. **配置对比（用公开 4.19.113 defconfig 生成 .config 与设备内嵌 kconfig.txt 比较）**：
   - 设备 5271 个符号，本地生成 4.19.113 配置 5149 个；共同 5145 个；仅设备有 126 个；仅本地有 4 个；值不同 9 个。
   - 仅设备有、但公开 4.19.113 的 Kconfig 完全没有的符号中，至少 64 个在 CAF 4.19.157 树里有定义，例如：
     `ARM64_ERRATUM_1542419`、`CRYPTO_BLAKE2S`、`CRYPTO_LIB_BLAKE2S`、`CRYPTO_LIB_CHACHA`、`CRYPTO_CURVE25519`、`WIREGUARD`、`MMC_CRYPTO`、`QCOM_DCC`、`GENERIC_GETTIMEOFDAY`、`HAVE_GENERIC_VDSO`、`INIT_STACK_ALL_PATTERN`、`INIT_STACK_ALL_ZERO`、`HID_PLAYSTATION`、`QRTR_WAKEUP_MS`、`REGULATOR_CPR` 等（均在 CAF LA.UM.9.12.r1-14700 树 grep Kconfig 验证存在，在 4.19.113 树不存在）。
   - 另外设备配置里还出现公开 4.19.113 与 CAF 14700 都没有的 Xiaomi/其他机型 Kconfig 符号（多数为 `# ... is not set`），例如 `BACKLIGHT_KTZ8866`、`BACKLIGHT_DUALKTZ8866`、`CHARGER_LN8000`、`CHARGER_LN8000_PSYCHE`（`grep` 两树 Kconfig 均无定义）——说明内部树包含后续新增的机型配置项。
   - 9 个值不同的符号（格式 `(符号, 本地4.19.113生成值, 设备值)`）：
     - `BRIDGE_IGMP_SNOOPING: N -> y`
     - `CPU_FREQ_STAT: N -> y`
     - `IOSCHED_BFQ: y -> N`（设备配置里 BFQ 关闭）
     - `LAST_TOUCH_EVENTS: N -> y`
     - `NETFILTER_XT_MATCH_CONNBYTES: N -> y`
     - `STATIC_USERMODEHELPER_PATH: "" -> "/system/bin/micd"`
     - `THERMAL_DIMMING: N -> y`
     - `ZRAM_WRITEBACK: N -> y`
     - `CLANG_VERSION: 100006 -> 100007`（本地用公开 clang 10.0.6；设备 clang 10.0.7）
   - 仅本地生成的 4 个符号：`BFQ_GROUP_IOSCHED`、`CC_HAS_AUTO_VAR_INIT`、`INIT_STACK_ALL`、`SLA_STAIC_COLLECT`。
   - 注意：上述 `CONFIG_CONFIG_AIROHA_GPS=y` 是设备配置中真实存在的双前缀行（解析时作为异常项保留，未计入有效差异结论）。
5. **数值上最匹配的上游基线**：
   - 高通 CAF 仓库 https://git.codelinaro.org/clo/la/kernel/msm-4.19.git
   - tag `LA.UM.9.12.r1-14700-SMxx50.0`（tag object `372bebd612c70242f36de5c421e09eb9034f0651`，指向 commit `363d67322d1875139dde1888cc0552170a1942b0`，提交日期 2022-09-04；同 commit 还打了 `LA.UM.9.12.r1-14700.01/03-SMxx50.QSSI12/13.0` 标签）
   - 该 tag 的 `Makefile`：`VERSION=4 PATCHLEVEL=19 SUBLEVEL=157`——**与设备内核主版本 4.19.157 完全一致**（已在 构建机 shallow clone 到 `构建机:/root/k40adapt/caf-14700` 验证）。
   - 但 CAF 树不含任何 Xiaomi alioth 设备代码/配置（如 `MACH_XIAOMI_ALIOTH`、Xiaomi 充电/触控驱动等）；Xiaomi 的公开代码停留在基于 08000 tag 的 4.19.113。
   - 由此推断：设备 4.19.157 内核大概率是 Xiaomi 内部树在 CAF 14700（或同代 QSSI 分支）之上合入 Xiaomi 设备改动后再打补丁/重编的版本；**其确切源码未公开发布**。

### 可行的最接近基线（按用途）

| 基线 | URL / ref | 版本 | 优点 | 局限 |
|---|---|---|---|---|
| Xiaomi 公开 alioth 源码 | `MiCode/Xiaomi_Kernel_OpenSource` `alioth-r-oss` @ `2fdca387269615872d4ff798e8da7d33345c1338` | 4.19.113 | 官方设备代码最全（alioth 设备树/驱动/defconfig） | 比设备低 44 个 stable 子版本、缺少 4 年内部修复；构建 vermagic/CRC 不匹配 |
| CAF 14700 | `clo/la/kernel/msm-4.19` tag `LA.UM.9.12.r1-14700-SMxx50.0` @ `363d67322d1875139dde1888cc0552170a1942b0` | 4.19.157 | 与设备主版本数值一致，是数值上最近的上游 | 无 Xiaomi alioth 设备补丁；不能直接当 alioth 内核用 |
| LineageOS sm8250 | `LineageOS/android_kernel_xiaomi_sm8250` `lineage-22.2` @ `a04dba03999b36cc8f472c014063395b41fb1022` | 4.19.325 | 活跃维护（feed 更新至 2026-01），含 alioth 配置片段与 Xiaomi 代码 | 非原厂同源，vermagic/符号/驱动行为与 HyperOS 原厂不同 |
| KosminorKernel hyper-2 | `KopsourcesORG/KosminorKernel-Alioth` `hyper-2` @ `14895afd2b865b6f097d552e794e20d8ee0d3fae` | 4.19.325 | 声明支持 MIUI/HyperOS A12-16，alioth 专用 defconfig | 第三方社区树，基于 Utsav/liyafe1997 修改，未经本机验证 |

**说明**：以上任何一个公开基线都无法复现设备原厂 `4.19.157-perf-g92c089fc2d37` 的 vermagic、导出符号 CRC 与二进制布局。若目标是替换 boot 中的内核同时继续加载原厂 vendor `.ko`，必须先解决 `CONFIG_MODVERSIONS=y` 的符号 CRC 与 vermagic 不一致问题（见第 6 节风险）。

## 3. 工具链与构建复现

### 3.1 设备原厂工具链标识与公开等价物

- 设备：`clang version 10.0.7 for Android NDK` + `GNU ld (binutils-2.27-bd24d23f) 2.27.0.20170315`。
- **GNU binutils 已精确匹配**：AOSP prebuilt `android-11.0.0_r48` 的 `aarch64-linux-android-4.9`（从 googlesource archive 下载到 `构建机:/root/k40adapt/toolchains/aarch64-linux-android-4.9`），实测：
  `aarch64-linux-android-ld --version` → `GNU ld (binutils-2.27-bd24d23f) 2.27.0.20170315`（与设备字符串逐字一致）。
  下载 URL：`https://android.googlesource.com/platform/prebuilts/gcc/linux-x86/aarch64/aarch64-linux-android-4.9/+archive/refs/tags/android-11.0.0_r48.tar.gz`
- **clang 10.0.7 精确版未在 AOSP 公开 prebuilt 中找到**：
  - 实测 `android-11.0.0_r48` 的 prebuilts/clang 目录里各 tarball 的真实版本（通过 `lib64/clang/<ver>` 目录确认）：
    `clang-r365631c`=9.0.8（实测 `clang --version` 也是 9.0.8）、`clang-r370808`=10.0.1、`clang-r370808b`=10.0.2、`clang-r377782b`=10.0.4、`clang-r377782c`=10.0.5、`clang-r377782d`=10.0.6、`clang-r383902`=11.0.1、`clang-r383902b`=11.0.2；该 tag 列表中没有 10.0.7。
  - 设备字符串带 `for Android NDK` 后缀，更像 Xiaomi/高通内部自建的 NDK 风格 clang 10.0.7 工具链，非 AOSP 公开 prebuilt。
  - 公开可用最接近替代：AOSP `clang-r377782d`（clang 10.0.6，r377782d），下载 URL：
    `https://android.googlesource.com/platform/prebuilts/clang/host/linux-x86/+archive/refs/tags/android-11.0.0_r48/clang-r377782d.tar.gz`
    已下载到 `构建机:/root/k40adapt/toolchains/clang-r377782d`，实测 `clang.real --version` → `Android (6364210 based on r377782d) clang version 10.0.6 ...`。
    用它配置时 `CONFIG_CLANG_VERSION=100006`（设备为 100007）。
- AOSP prebuilt 的 `bin/clang` 是 `#!/usr/bin/env python` 脚本，且 Xiaomi 源码 `Makefile` 第 394 行硬编码 `CC = $(PYTHON) $(srctree)/scripts/gcc-wrapper.py $(REAL_CC)`（`gcc-wrapper.py` 是 Python 2 语法，且需要 `python`/`python2`）。在现代只有 python3 的宿主机上，做法：
  - 建立自己的 bin 目录，直接 symlink 到 `clang.real` / `clang++.real`（绕开 python wrapper）；
  - 在 make 命令行显式传 `CC=clang`（命令行变量覆盖 Makefile 的 gcc-wrapper 定义）即可正常配置/编译。
- CAF 14700 的 `build.config.common` 标注 `CLANG_PREBUILT_BIN=prebuilts-master/clang/host/linux-x86/clang-r399163b/bin`；`AndroidKernel.mk` 里使用 `REAL_CC=<clang> CLANG_TRIPLE=aarch64-linux-gnu-`。这是 CAF 自家构建配置，非 Xiaomi 10.0.7。

### 3.2 Xiaomi alioth-r-oss 构建命令（本机已实际执行，结果见下）

准备（已验证下载/解压）：

```sh
mkdir -p 构建机:/root/k40adapt && cd 构建机:/root/k40adapt
curl -L -o alioth-r-oss.tar.gz \
  https://codeload.github.com/MiCode/Xiaomi_Kernel_OpenSource/tar.gz/refs/heads/alioth-r-oss
mkdir -p micode-alioth-r && tar xzf alioth-r-oss.tar.gz -C micode-alioth-r --strip-components=1

mkdir -p toolchains/{clang-r377782d,aarch64-linux-android-4.9,}
curl -L https://android.googlesource.com/platform/prebuilts/clang/host/linux-x86/+archive/refs/tags/android-11.0.0_r48/clang-r377782d.tar.gz \
  | tar xzf - -C toolchains/clang-r377782d
curl -L https://android.googlesource.com/platform/prebuilts/gcc/linux-x86/aarch64/aarch64-linux-android-4.9/+archive/refs/tags/android-11.0.0_r48.tar.gz \
  | tar xzf - -C toolchains/aarch64-linux-android-4.9
mkdir -p bin
ln -sf 构建机:/root/k40adapt/toolchains/clang-r377782d/bin/clang.real   bin/clang
ln -sf 构建机:/root/k40adapt/toolchains/clang-r377782d/bin/clang++.real bin/clang++
```

配置 + 编译：

```sh
export PATH=构建机:/root/k40adapt/bin:/root/k40adapt/toolchains/aarch64-linux-android-4.9/bin:$PATH
cd 构建机:/root/k40adapt/micode-alioth-r

# 1) 生成配置（已验证成功；必须传 CC 覆盖 py2 gcc-wrapper）
make ARCH=arm64 O=构建机:/root/k40adapt/out-r-oss \
  CC=clang CLANG_TRIPLE=aarch64-linux-gnu- CROSS_COMPILE=aarch64-linux-android- \
  HOSTCFLAGS=-fcommon alioth_user_defconfig

# 2) 编译 Image.gz（以及 Image/vmlinux）
make ARCH=arm64 O=构建机:/root/k40adapt/out-r-oss \
  CC=clang CLANG_TRIPLE=aarch64-linux-gnu- CROSS_COMPILE=aarch64-linux-android- \
  HOSTCFLAGS=-fcommon -j14 Image.gz
```

关键点：

- `alioth_user_defconfig` 实际经符号链接指向 `vendor/alioth_user_defconfig`，`make` 可用。
- `CLANG_TRIPLE=aarch64-linux-gnu-` 与 `CROSS_COMPILE=aarch64-linux-android-` 必须按该组合：Xiaomi 4.19 Makefile 在 clang 且 `CROSS_COMPILE` 非空时会加 `--target=$(CLANG_TRIPLE)`，然后 `scripts/clang-android.sh` 若检测到 `__ANDROID__` 宏会报错退出；`aarch64-linux-gnu` 目标不会触发该检查。同时 `GCC_TOOLCHAIN_DIR` 取 `which $(CROSS_COMPILE)elfedit` 所在目录（即 gcc 4.9 bin），clang 自动加 `--prefix`/`--gcc-toolchain` 与 `-no-integrated-as`（调用 binutils 2.27 的 GNU as/ld）。
- `HOSTCFLAGS=-fcommon`：Ubuntu 24.04 宿主机 gcc 13 默认 `-fno-common`，编译 4.19 的 `scripts/dtc` 会报 `multiple definition of 'yylloc'`（已实际复现并以此参数修复）；也可改为给 `scripts/dtc/Makefile` 打 `-fcommon` 补丁。
- 输出：
  - `out-r-oss/arch/arm64/boot/Image`
  - `out-r-oss/arch/arm64/boot/Image.gz`
  - `out-r-oss/vmlinux`
- 实测配置检查（`make ... alioth_user_defconfig` 后）：
  `CONFIG_CC_IS_CLANG=y`、`CONFIG_CLANG_VERSION=100006`、`CONFIG_LOCALVERSION="-perf"`、`CONFIG_LOCALVERSION_AUTO=y`、`CONFIG_PREEMPT=y`、`CONFIG_ARM64_VA_BITS=39`、`CONFIG_MODVERSIONS=y`。

### 3.3 CAF 14700（4.19.157）参考命令（未做完整编译，仅验证 clone 与 Makefile）

```sh
git clone --depth 1 --branch LA.UM.9.12.r1-14700-SMxx50.0 \
  https://git.codelinaro.org/clo/la/kernel/msm-4.19.git 构建机:/root/k40adapt/caf-14700
# CAF 通用 SM8250 配置为 vendor/kona-perf_defconfig（不是 alioth 设备树；alioth 需额外合入 Xiaomi alioth 配置/驱动）
make -C 构建机:/root/k40adapt/caf-14700 O=构建机:/root/k40adapt/out-caf14700 ARCH=arm64 \
  CC=clang CLANG_TRIPLE=aarch64-linux-gnu- CROSS_COMPILE=aarch64-linux-android- \
  HOSTCFLAGS=-fcommon vendor/kona-perf_defconfig
make -C 构建机:/root/k40adapt/caf-14700 O=构建机:/root/k40adapt/out-caf14700 ARCH=arm64 \
  CC=clang CLANG_TRIPLE=aarch64-linux-gnu- CROSS_COMPILE=aarch64-linux-android- \
  HOSTCFLAGS=-fcommon -j14 Image.gz
```
（CAF 14700 按 `build.config.common` 官方推荐工具链为 clang-r399163b；上表用统一工具链仅作示例。）

### 3.4 vermagic 核对方法

源码树/构建产物侧：

```sh
grep UTS_RELEASE 构建机:/root/k40adapt/out-r-oss/include/generated/utsrelease.h
make -s ARCH=arm64 O=构建机:/root/k40adapt/out-r-oss kernelrelease
strings 构建机:/root/k40adapt/out-r-oss/vmlinux | grep -m1 "SMP preempt mod_unload modversions aarch64"
# 或针对某个模块：
modinfo out-r-oss/drivers/xxx/yyy.ko | grep vermagic
```

设备原厂 Image 侧（已在 构建机 对 `构建机:/root/k40rom/unpack/kernel` 验证）：

```sh
strings -a 构建机:/root/k40rom/unpack/kernel | grep -m1 "SMP preempt mod_unload modversions aarch64"
# -> 4.19.157-perf-g92c089fc2d37 SMP preempt mod_unload modversions aarch64
```

说明：

- vermagic 构造：内核 `UTS_RELEASE`（`Makefile SUBLEVEL` + `CONFIG_LOCALVERSION` + `scripts/setlocalversion` 输出）拼接 `SMP preempt mod_unload modversions aarch64`（取决于 CONFIG_SMP/PREEMPT/MODULE_UNLOAD/MODVERSIONS/ARM64）。
- 若从 **tar 包**（无 `.git`）编译 4.19.113，`setlocalversion` 不输出 `-g...`，UTS_RELEASE 预期为 `4.19.113-perf`；若从 **git clone**（HEAD=2fdca387，无 tag）编译，会得到 `4.19.113-perf-g<短哈希>`（本机实测结果见第 5 节）。
- 想强行伪造与原厂一致的 vermagic，可在配置中设置 `CONFIG_LOCALVERSION="-perf-g92c089fc2d37"` 且关闭 `CONFIG_LOCALVERSION_AUTO`（或 `scripts/config --file out/.config -s LOCALVERSION '"-perf-g92c089fc2d37"' -d LOCALVERSION_AUTO` 后 `make olddefconfig`）。但**仅改 vermagic 不能解决 CONFIG_MODVERSIONS 的符号 CRC 不一致与内核代码/符号布局差异**。

## 4. 其他 GitHub 上可用于 alioth 4.19 的源码镜像/fork

均为 4.19 系，非原厂 4.19.157 同源；head SHA 来自 `git ls-remote`，日期来自 `commits/<branch>.atom`（约反映分支最近更新）。

| 仓库 URL | 分支 | HEAD SHA | Makefile 版本 | 最近更新 | 配置路径 | 可信度/说明 |
|---|---|---|---|---|---|---|
| https://github.com/LineageOS/android_kernel_xiaomi_sm8250 | `lineage-22.2` | `a04dba03999b36cc8f472c014063395b41fb1022` | 4.19.325 | 2026-01-20 | 设备树 `TARGET_KERNEL_CONFIG` 为 `vendor/kona-perf_defconfig` + `vendor/debugfs.config` + `vendor/xiaomi/sm8250-common.config` + `vendor/xiaomi/alioth.config`（已在 LineageOS android_device_xiaomi_sm8250-common / android_device_xiaomi_alioth lineage-22.2 验证；alioth.config 含 `MACH_XIAOMI_ALIOTH`、触控/指纹/充电选项） | 高（LineageOS 官方，活跃维护） |
| https://github.com/UtsavBalar1231/kernel_xiaomi_sm8250 | `android14-stable` | `99352d52fed224160798675f138d6af0051a5e5c` | 4.19.315 | 2024-06-23 | `vendor/xiaomi/xiaomi-kona-common.config` + `vendor/xiaomi/alioth.config` | 中：README 说明基于 CAF `LA.UM.9.12.r1-14700` 并合入 `android-4.19-stable`；含 Xiaomi alioth 片段 |
| https://github.com/KopsourcesORG/KosminorKernel-Alioth | `hyper-2` | `14895afd2b865b6f097d552e794e20d8ee0d3fae` | 4.19.325 | 2026-04-17 | `arch/arm64/configs/alioth_defconfig`（820 行，`LOCALVERSION="-perf"`，`LOCALVERSION_AUTO` 关闭） | 中低：社区树，README 声明面向 MIUI/HyperOS A12-16，基于 `liyafe1997/kernel_xiaomi_sm8250_mod`、致谢 UtsavBalar1231 |
| https://github.com/raystef66/InfiniR_kernel_alioth | `16.0-alioth` / `17.0-alioth` / `ksu_next` / `non-ksu` / `redline-ksu` | 16.0: `020d4f36260801c92bcfa20ffc6f7d0a8805e1bd`；ksu_next: `eef19e4af2680a7d9683c82ed8c7b184ec2d0bfe`；non-ksu: `2a679fb1c45008b0ad15f533288472b8cc4f4047` | 未逐一验证 | 2026-02 | 未验证 | 社区：描述 “Based on OD & RK \| kernelSU ready”，每条分支区分 KSU-next/非 KSU/redline 等 |
| https://github.com/PixelExperience-Devices/kernel_xiaomi_alioth | `thirteen` | `84d2846c307353f7c30e64722b8287d90d4ccbb9` | 4.19.289 | 2023-08-03 | `vendor/alioth_defconfig`（775 行，`LOCALVERSION="-DeathRhythm"`）及 `alioth_defconfig`（749 行，`-perf`） | 中低：PixelExperience 设备树依赖，已陈旧 |
| https://github.com/LeviMarvin/android_kernel_xiaomi_alioth | `tenduo` | `e7065bc9ead4a0ca183f51101e07dd45a9d5c558` | 未验证 | 2023-04-06 | 未验证 | 低：README 声明主开发已迁往 `https://gitea.com/LeviMarvin/kernel_xiaomi_alioth`（README 将其标为 Codeberg 链接），GitHub 为自动同步镜像 |
| https://github.com/ArrowOS-Devices/android_kernel_xiaomi_alioth | `arrow-12.1` | `610ea6d6ef7d9c9398c69eee869dda76e753a85d` | 未验证 | 2022-11-29 | 未验证 | 低：已停更 |
| https://github.com/AliothDevelopment/android_kernel_xiaomi_alioth | `QC-177` | `7187489dc25016533de3a9f344c37cb7bd193a99` | 未验证 | 未查 | 未验证 | 低：仅列作备选 |
| （上游基线，不含设备树）https://git.codelinaro.org/clo/la/kernel/msm-4.19 | tag `LA.UM.9.12.r1-14700-SMxx50.0` | `363d67322d1875139dde1888cc0552170a1942b0` | 4.19.157 | 2022-09-04 | `vendor/kona-perf_defconfig` | 高通官方 CAF，可信；但无 Xiaomi alioth 代码 |

KernelSU 相关仓库（供后续集成参考，非内核源码本身；本机 构建机 `构建机:/root/k40adapt/` 已有只读 clone）：

- https://github.com/tiann/KernelSU (`main`，本地 HEAD `aa2bf79f14b2ccb416f6e9cf5cc7ff3d76210e15`，2026-12-19)
- https://github.com/5ec1cff/KernelSU (`main`，本地 HEAD `6a4cac03f35751b066fcbb08e24fb8198ca354e1`，2026-09-01)
- 注：直接探无可信仓库未集成 KernelSU（raw 404）：LineageOS `lineage-22.2`、Kosminor `hyper-2` 根目录下 `drivers/kernelsu/`、`KernelSU/` 均不存在；InfiniR 显式提供 `ksu_next`/`non-ksu` 分支。4.19 属非 GKI 内核，需源码内集成或适配非 GKI patch，具体适配另见 `kernelsu_report.md`。

## 5. 实测验证记录（已完成/进行中）

- 已验证：
  - MiCode 仓库 alioth 仅 `alioth-r-oss` 分支，HEAD 与 Makefile 4.19.113；`git ls-remote --heads --tags` 全量过滤。
  - GitHub API 查 `92c089fc2d37` 不存在；commit/issue 搜索 0 条。
  - 设备 Image 的 Linux version / vermagic / 内嵌 kconfig 提取与比对。
  - AOSP gcc 4.9 binutils `aarch64-linux-android-ld` 版本与设备逐字一致。
  - clang-r365631c=9.0.8、clang-r377782d=10.0.6，AOSP android-11.0.0_r48 prebuilt 列表无 10.0.7。
  - Xiaomi 源码 `alioth_user_defconfig` 在 clang 10.0.6 + gcc 4.9 binutils 下配置成功。
  - CAF clone 成功，`LA.UM.9.12.r1-14700-SMxx50.0` 的 Makefile 为 4.19.157。
  - `HOSTCFLAGS=-fcommon` 修复 gcc 13 下 `scripts/dtc` 的 `yylloc` multiple definition。
- **完整编译已成功（2026-12-20 00:31 CST，构建机）**：
  - 日志：`构建机:/root/k40adapt/build-r-oss.log`，`make[1]: Leaving directory ... out-r-oss`，退出码 0。
  - 产物：
    - `构建机:/root/k40adapt/out-r-oss/vmlinux`：336,333,984 字节
    - `构建机:/root/k40adapt/out-r-oss/arch/arm64/boot/Image`：39,806,988 字节，md5 `d7998fadcfc60528c359ab535151bc1c`
    - `构建机:/root/k40adapt/out-r-oss/arch/arm64/boot/Image.gz`：15,990,784 字节，md5 `1310e3044fa25e6b4be7daf2df5acb12`
  - 产物版本字符串（实测）：
    - `include/generated/utsrelease.h`：`#define UTS_RELEASE "4.19.113-perf"`
    - `strings -a vmlinux | grep -m1 "SMP preempt mod_unload modversions aarch64"` →
      `4.19.113-perf SMP preempt mod_unload modversions aarch64`
    - `strings -a arch/arm64/boot/Image | grep -m1 "Linux version"` →
      `Linux version 4.19.113-perf (root@NB091486) (Android (6364210 based on r377782d) clang version 10.0.6 (...)) #1 SMP PREEMPT Sun Dec 20 00:12:13 CST 2026`
  - 与设备原厂对比：主版本 4.19.113 vs **4.19.157**；localversion `-perf`（tar 无 git，无 `-g<sha>`）vs `-perf-g92c089fc2d37`；编译 clang 10.0.6 vs 10.0.7；Image 39.8 MB vs 原厂 50.6 MB（配置/补丁/工具链均不同，仅作版本不匹配的旁证）。
  - 构建过程中出现 genksyms 对个别 asm 导出符号的 `version generation failed, symbol will not be versioned` 警告（如 `gsi_write_channel_scratch`），属 msm 4.19 在 clang/binutils 组合下的常见导出符号警告，不影响 Image 生成；未在真机加载验证。
  - 说明：tar 包无 `.git`，故 `CONFIG_LOCALVERSION_AUTO=y` 未附加 `-g<sha>`；若用 git clone 并在 `2fdca387` 干净工作树构建，UTS_RELEASE 会变为 `4.19.113-perf-g2fdca38`（短哈希长度可能随仓库对象唯一性变化，**不是** `-g92c089fc2d37`，除非改 LOCALVERSION）。
- 未验证（明确声明）：
  - 没有在真机运行任何东西；没有测试构建产物能否启动、能否加载原厂 vendor 模块。
  - 没有验证 CAF 14700 合并 Xiaomi alioth-r-oss 设备代码的可行性/工作量。
  - 没有找到 Xiaomi 私有 clang 10.0.7 的公开下载；10.0.6 与 10.0.7 在 4.19 上是否产生完全相同代码未验证（版本宏已不同）。
  - 未验证社区树（LineageOS/Utsav/Kosminor/InfiniR 等）构建产物与 HyperOS 原厂 vendor 模块的兼容性。

## 6. 风险与结论要点

1. **无法从公开源码复现原厂 4.19.157 内核**：公开 alioth 源码是 4.19.113（2021-03），设备是 4.19.157 私有提交 `92c089fc2d37`（2025-10 构建）；数值上最近的 CAF 基线是 LA.UM.9.12.r1-14700（4.19.157），但缺 Xiaomi 设备改动。
2. **替换 boot 内内核的兼容性风险**：设备配置 `CONFIG_MODVERSIONS=y` 且 `CONFIG_MODULE_SIG` 未启用。原厂 vendor 分区里的 `.ko` 带有针对原厂树的 vermagic 和符号 CRC；用任何公开基线重建的 Image，即使把 vermagic 改成 `4.19.157-perf-g92c089fc2d37`，符号 CRC 也会不匹配，加载厂商模块会报版本/CRC 错误，可能导致 Wi-Fi/音频/相机等不可用。要实现可日常使用的替换内核，通常需要一并重编 vendor 模块或使用对应的完整树。
3. **配置差异**：原厂配置相对公开 4.19.113 defconfig 有 126 个独有符号、9 个值差异（含 `STATIC_USERMODEHELPER_PATH="/system/bin/micd"`、`ZRAM_WRITEBACK=y`、`THERMAL_DIMMING=y` 等），这些是 HyperOS 行为与 Android 13 需求的改动，公开源码默认不包含。
4. **工具链差异**：公开环境只能用 clang 10.0.6（AOSP r377782d，已配置可用）近似 10.0.7；GNU binutils 可做到字符串级一致（4.9 / 2.27）。工具链版本宏 `CONFIG_CLANG_VERSION` 原厂为 100007，公开等价构建为 100006。
5. 如需继续推进“boot 替换 + KernelSU”路线，优先评估 **LineageOS 22.2 sm8250**（活跃、含 alioth 配置、4.19.325）或 **Kosminor hyper-2**（声明支持 HyperOS）作为工作树，但必须把“原厂 vendor 模块能否加载 / 是否自带完整模块编译”作为首要验证项；如走漏洞路线（不动 boot），应以原厂 `构建机:/root/k40rom/unpack/kernel` 做离线符号/偏移分析，而不是依赖重建内核。
