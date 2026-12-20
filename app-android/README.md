# k40-root — Redmi K40 全链路控制端 App（COUI）

Android app（包名 `com.fatbrother1.k40root`，版本 1.0.0）把 K40 的整条临时 root 链路做成
一键操作：部署载荷 → credpunch 提权 → 心跳模块 → 加载 kernelsu（`k40_skip=2`）→ k40fix →
SELinux 强制模式 → 启动 KernelSU Manager。

预编译 APK 见 GitHub Releases（`k40-root-1.0.0.apk`）。

## 两种运行模式（自动检测）

| 模式 | 检测条件 | 执行方式 |
|---|---|---|
| **本机模式** | app 运行在 K40 本机（`System.getProperty("os.version")` == `4.19.157-perf-g92c089fc2d37`） | 直接通过本机 Shizuku（uid 2000）执行 `/data/local/tmp/k40ctl.sh`；**不需要 IP / 端口 / 无线调试 / 内置 adb** |
| **主机模式** | 其他手机（如控制端手机） | 通过 Shizuku 以 uid 2000 启动内置 adb server（`127.0.0.1:15037`）→ `adb connect <IP>:<端口>` → 远程驱动 K40 |

## 本机模式要求

- K40 上已安装并启动 **Shizuku**（13.x），已授权本应用（uid 2000 即可，不需要 root）。
- 内核必须是 `4.19.157-perf-g92c089fc2d37`（HyperOS OS1.0.10.0.TKHCNXM）。

## 界面

- **概览**：设备状态（机型/内核/SELinux/checkreqprot/uptime/Shizuku）、kernelsu/k40fix/k40beat
  模块状态、Manager pid 与 Seccomp、一键全链路。
- **流程**：8 个阶段（连接 → 部署载荷 → credpunch 提权 → 心跳模块 → 加载 KernelSU LKM →
  修复 SELinux 状态 → 切换到强制模式 → 启动 Manager），可单步运行。
- **日志**：命令输出实时显示。
- **设置**：主题、重新部署、打开 Shizuku。

若 kernelsu 已在本 boot 加载，全链路会自动跳过部署/提权/加载，只做必要步骤。

## 构建

工程为 Gradle（AGP 9.4.1 / Kotlin 2.4.20 / JDK 21，`compileSdk 37`、`minSdk 33`、`targetSdk 36`）。
release 签名配置引用 `k40root.jks`（本地生成的研究用密钥，不入库）；自行构建时请生成自己的
keystore 或改 `app/build.gradle.kts` 的 `signingConfigs`。

依赖：`io.github.suqi8.coui.kmp:coui-*-android:2.3.0`（UI，Apache-2.0）、
`dev.rikka.shizuku:api/provider:13.1.0`、`androidx.activity:activity-compose:1.13.0`。

```sh
# 需要 app/src/main/assets/{runtime.tar,payload.tar}：
#   payload.tar   = 设备端载荷（payload/k40/* + payload/ksu/* + 自行取得的 RMOP credpunch/rootshell/rootshelld + k40ctl.sh）
#                   平铺成顶层文件：tar -C <payload目录> -cf payload.tar .
#   runtime.tar   = 主机模式用：Termux adb (aarch64) + 58 个依赖库 + home/.android/{adbkey,adbkey.pub} + payload/
#                   （本仓库不分发 adb 运行时与 adbkey；发布用的 APK 里 adbkey 为随机生成的占位密钥）
./gradlew assembleRelease
```

## 关键实现

- `core/FlowController.kt`：本机/主机双模式流程状态机；本机模式用 Shizuku shell 直接跑
  `sh /data/local/tmp/k40ctl.sh <stage>`，主机模式用内置 adb。
- `core/RuntimeAssets.kt`：运行时/载荷部署；本机模式解包 `assets/payload.tar` 到 `/data/local/tmp`
  （AAPT2 会把 `.gz` 资源自动解压，因此资源必须是未压缩的 `.tar`）。
- `core/ShizukuShell.kt`：Shizuku `newProcess` 封装（stdin 写入、超时管理）。
- 设备端脚本 `k40ctl.sh`：`escalate` 幂等（已有 rootshell 通道则跳过 credpunch）；root 判定用
  `rootshell -c 'id -u'` == 0（credpunch 残留的无效 gid 会让 toybox `id` 直接报错），
  回退读 `/proc/self/status` 的 `Uid:`。

## 真机验证（2026-12-21，K40 本机模式，Shizuku uid 2000）

8 步全链路全部通过：credpunch → k40beat Live → kernelsu Live（`k40_skip=2`）→ k40fix →
Enforcing → Manager `pid=14391 Seccomp=0`；`getenforce` = Enforcing，`zygote`/`surfaceflinger`/
`netd`/`shizuku_server` 正常，设备未重启。
