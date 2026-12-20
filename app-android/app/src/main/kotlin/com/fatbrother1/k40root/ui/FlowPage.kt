package com.fatbrother1.k40root.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fatbrother1.k40root.core.FlowController
import com.fatbrother1.k40root.model.RunState
import com.fatbrother1.k40root.model.StageId
import com.fatbrother1.k40root.model.StageState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
fun FlowPage(
    top: Dp,
    bottom: Dp,
    controller: FlowController,
    onRunFull: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = top, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            PanelCard {
                Text("完整流程", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "推荐在刚整机重启、尚未加载 kernelsu 的 boot 上执行。若 kernelsu 已在本 boot 加载，全链路会自动跳过部署/提权/加载，只做 k40fix、强制模式与打开 Manager。",
                    fontSize = 12.sp,
                    color = COUITheme.colorScheme.labelSecondaryVariant,
                )
                PrimaryButton(
                    text = if (controller.busy) "运行中…" else "一键全链路",
                    enabled = !controller.busy && controller.shizukuGranted,
                    onClick = onRunFull,
                )
                if (controller.busy && controller.currentAction.isNotEmpty()) {
                    Text("正在：${controller.currentAction}", fontSize = 13.sp, color = WarnOrange)
                }
                controller.lastError?.let {
                    Text(it, fontSize = 12.sp, color = ErrorRed)
                }
            }
        }

        item { SectionTitle("分阶段") }

        StageId.entries.forEach { stage ->
            item(key = stage.name) {
                StageCard(stage, controller)
            }
        }
    }
}

@Composable
private fun StageCard(stage: StageId, controller: FlowController) {
    val state = controller.stageStates[stage] ?: StageState()
    val riskColor = when (stage.risk) {
        "低" -> OkGreen
        "中" -> WarnOrange
        else -> ErrorRed
    }
    PanelCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stage.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("风险 ${stage.risk}", riskColor)
                StateChip(state.state, state.message)
            }
        }
        Text(
            if (stage == StageId.CONNECT && controller.localMode) {
                "本机模式：直接通过本机 Shizuku 校验内核 4.19.157-perf-g92c089fc2d37 并读取状态，无需 IP / 端口"
            } else {
                stage.subtitle
            },
            fontSize = 12.sp,
            color = COUITheme.colorScheme.labelSecondaryVariant,
        )
        TextButton(
            text = if (state.state == RunState.RUNNING) "运行中…" else "运行此步",
            onClick = { controller.runStage(stage) },
            modifier = Modifier.fillMaxWidth(),
            enabled = !controller.busy && controller.shizukuGranted,
        )
    }
}
