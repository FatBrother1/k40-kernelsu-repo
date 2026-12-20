package com.fatbrother1.k40root.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fatbrother1.k40root.BuildConfig
import com.fatbrother1.k40root.Prefs
import com.fatbrother1.k40root.core.FlowController
import com.fatbrother1.k40root.core.RuntimeAssets
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
fun ConfirmFlowDialog(localMode: Boolean = false, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            insideMargin = PaddingValues(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("确认执行全链路", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (localMode) {
                        "将依次执行：部署载荷 → credpunch 提权（约 7 秒）→ 心跳模块 → 加载 kernelsu（k40_skip=2）→ k40fix → SELinux 强制模式 → 启动 KernelSU Manager。本机模式直接通过本机 Shizuku 执行。"
                    } else {
                        "将依次执行：连接 K40 → 部署载荷 → credpunch 提权（约 7 秒）→ 心跳模块 → 加载 kernelsu（k40_skip=2）→ k40fix → SELinux 强制模式 → 启动 KernelSU Manager。"
                    },
                    fontSize = 13.sp,
                    color = COUITheme.colorScheme.labelSecondaryVariant,
                )
                Text(
                    if (localMode) {
                        "要求：仅限你自己的 Redmi K40（alioth，内核 4.19.157-perf-g92c089fc2d37）；已在 K40 上打开 Shizuku 并授权本应用；接受内核卡死/重启或失联的风险；当前 boot 尚未加载 kernelsu（已加载时会自动跳过前几步）。"
                    } else {
                        "要求：仅限你自己的 Redmi K40（alioth，内核 4.19.157-perf-g92c089fc2d37）；K40 已打开无线调试并填好端口；接受内核卡死/重启或失联的风险；当前 boot 尚未加载 kernelsu（已加载时会自动跳过前几步）。"
                    },
                    fontSize = 13.sp,
                    color = ErrorRed,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton("取消", onClick = onDismiss)
                    TextButton("开始", onClick = onConfirm)
                }
            }
        }
    }
}

@Composable
fun SettingsPage(
    top: Dp,
    bottom: Dp,
    prefs: Prefs,
    controller: FlowController,
) {
    val context = LocalContext.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = top, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            PanelCard {
                Text("外观", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("主题", fontSize = 13.sp, color = COUITheme.colorScheme.labelSecondaryVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeChoice("跟随系统", prefs.themeMode == 0) { prefs.updateThemeMode(0) }
                    ThemeChoice("浅色", prefs.themeMode == 1) { prefs.updateThemeMode(1) }
                    ThemeChoice("深色", prefs.themeMode == 2) { prefs.updateThemeMode(2) }
                }
            }
        }

        item {
            PanelCard {
                Text("运行时", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    RuntimeAssets.DIR,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = COUITheme.colorScheme.labelSecondaryVariant,
                )
                Text(
                    if (controller.localMode) {
                        "本机模式：K40 载荷（credpunch / rootshell / absloader / *.ko / k40ctl.sh）由本机 Shizuku 部署到 /data/local/tmp，不需要内置 adb。"
                    } else {
                        "内置 adb（aarch64，含 58 个依赖库）、adbkey 与 K40 载荷都在这个目录，由 Shizuku（uid 2000）部署并运行。"
                    },
                    fontSize = 12.sp,
                    color = COUITheme.colorScheme.labelSecondaryVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        "重新部署",
                        onClick = { controller.ensureRuntime(force = true) },
                        modifier = Modifier.weight(1f),
                        enabled = !controller.busy && controller.shizukuGranted,
                    )
                    TextButton(
                        "重读状态",
                        onClick = { controller.refreshEnvironment() },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!controller.localMode) {
                        TextButton(
                            "启动 adb server",
                            onClick = { controller.startHostServer() },
                            modifier = Modifier.weight(1f),
                            enabled = !controller.busy && controller.shizukuGranted,
                        )
                    }
                    TextButton(
                        "打开 Shizuku",
                        onClick = {
                            val intent = context.packageManager
                                .getLaunchIntentForPackage("moe.shizuku.privileged.api")
                            if (intent != null) {
                                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item {
            PanelCard {
                Text("关于", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                StatusRow("应用", "K40 Root ${BuildConfig.VERSION_NAME}")
                StatusRow("目标内核", RuntimeAssets.KERNEL_RELEASE)
                StatusRow("UI", "COUI 2.3.0 (suqi8/coui)")
                Text(
                    "研究工具。内核写、SELinux 临时关闭、未签名模块加载均可能造成 panic 或重启；仅限自有或获授权设备。临时 root 重启即失效，重启后重新执行全链路即可。",
                    fontSize = 11.sp,
                    color = COUITheme.colorScheme.labelSecondaryVariant,
                )
            }
        }
    }
}

@Composable
private fun ThemeChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    if (selected) {
        Chip(label, AccentOrange)
    } else {
        TextButton(label, onClick = onClick)
    }
}
