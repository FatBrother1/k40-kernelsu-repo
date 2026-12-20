package com.fatbrother1.k40root.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fatbrother1.k40root.Prefs
import com.fatbrother1.k40root.core.FlowController
import com.fatbrother1.k40root.core.RuntimeAssets
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
fun OverviewPage(
    top: Dp,
    bottom: Dp,
    prefs: Prefs,
    controller: FlowController,
    onOpenFlow: () -> Unit,
    onRunFull: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = top, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            PanelCard {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("K40 Root", fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Redmi K40 / alioth · credpunch + KernelSU LKM 全链路",
                        fontSize = 12.sp,
                        color = COUITheme.colorScheme.labelSecondaryVariant,
                    )
                }
            }
        }

        item {
            PanelCard {
                Text("K40 连接", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                if (controller.localMode) {
                    Text(
                        "本机模式：app 运行在 K40 上，直接通过本机 Shizuku 执行，无需 IP / 端口。",
                        fontSize = 12.sp,
                        color = COUITheme.colorScheme.labelSecondaryVariant,
                    )
                } else {
                    TextField(
                        value = prefs.hostIp,
                        onValueChange = { prefs.updateHostIp(it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = "K40 IP",
                        singleLine = true,
                    )
                    TextField(
                        value = prefs.port,
                        onValueChange = { prefs.updatePort(it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = "无线调试端口（每次重启会变）",
                        singleLine = true,
                    )
                    Text(
                        "内置 adb v${controller.hostAdbVersion.removePrefix("Android Debug Bridge version ")} 由 Shizuku（uid 2000）运行；先在 K40 上打开「无线调试」。",
                        fontSize = 11.sp,
                        color = COUITheme.colorScheme.labelSecondaryVariant,
                    )
                }
                PrimaryButton(
                    text = when {
                        controller.busy -> "运行中…"
                        !controller.shizukuGranted -> "授权 Shizuku"
                        controller.localMode -> "读取本机状态"
                        controller.connected -> "重新连接 / 刷新状态"
                        else -> "连接 K40"
                    },
                    enabled = !controller.busy && (!controller.shizukuGranted || controller.localMode || prefs.endpoint.isNotEmpty()),
                    onClick = {
                        if (!controller.shizukuGranted) controller.requestShizuku()
                        else controller.connect()
                    },
                )
            }
        }

        item {
            PanelCard {
                Text("设备状态", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                StatusRow("机型", controller.deviceModel)
                StatusRow(
                    "内核",
                    controller.deviceKernel,
                    if (controller.deviceSupported) OkGreen else COUITheme.colorScheme.labelPrimary,
                )
                StatusRow(
                    "SELinux",
                    controller.enforceMode,
                    when (controller.selinux) {
                        "Enforcing" -> OkGreen
                        "Permissive" -> WarnOrange
                        else -> COUITheme.colorScheme.labelPrimary
                    },
                )
                StatusRow("checkreqprot", controller.checkreqprot)
                StatusRow("uptime", controller.uptime)
                StatusRow(
                    "Shizuku",
                    when {
                        !controller.shizukuAlive -> "未运行"
                        !controller.shizukuGranted -> "已连接，未授权"
                        else -> "已授权 · uid ${controller.shizukuUid ?: "?"}"
                    },
                    when {
                        controller.shizukuGranted -> OkGreen
                        controller.shizukuAlive -> WarnOrange
                        else -> ErrorRed
                    },
                )
                if (!controller.localMode) {
                    StatusRow("内置 adb server", if (controller.serverUp) "127.0.0.1:${RuntimeAssets.SERVER_PORT}" else "未启动",
                        if (controller.serverUp) OkGreen else COUITheme.colorScheme.labelSecondaryVariant)
                }
                if (!controller.deviceSupported && controller.deviceKernel != "—") {
                    Text(
                        "本工具只支持内核 ${RuntimeAssets.KERNEL_RELEASE}。",
                        fontSize = 12.sp,
                        color = ErrorRed,
                    )
                }
            }
        }

        item {
            PanelCard {
                Text("KernelSU 状态", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("kernelsu", if (controller.ksuLive) OkGreen else Muted)
                    Chip("k40fix", if (controller.fixLive) OkGreen else Muted)
                    Chip("k40beat", if (controller.beatLive) OkGreen else Muted)
                }
                StatusRow("Manager 进程", if (controller.managerPid == "—") "未运行" else "pid ${controller.managerPid}")
                StatusRow(
                    "Manager Seccomp",
                    controller.managerSeccomp,
                    if (controller.managerSeccomp == "0") OkGreen else COUITheme.colorScheme.labelPrimary,
                )
                Text(
                    "全链路：部署载荷 → credpunch 提权 → 心跳模块 → 加载 kernelsu（k40_skip=2）→ k40fix → 强制模式 → 打开 Manager。",
                    fontSize = 12.sp,
                    color = COUITheme.colorScheme.labelSecondaryVariant,
                )
                if (controller.busy && controller.currentAction.isNotEmpty()) {
                    Text("正在：${controller.currentAction}", fontSize = 13.sp, color = WarnOrange)
                }
                controller.lastError?.let {
                    Text(it, fontSize = 12.sp, color = ErrorRed)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onRunFull,
                        modifier = Modifier.weight(1f),
                        enabled = !controller.busy && controller.shizukuGranted && (controller.localMode || prefs.endpoint.isNotEmpty()),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(if (controller.busy) "运行中…" else "一键全链路", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                    Button(
                        onClick = onOpenFlow,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(),
                    ) {
                        Text("分步查看", fontSize = 14.sp)
                    }
                }
            }
        }
    }
}
