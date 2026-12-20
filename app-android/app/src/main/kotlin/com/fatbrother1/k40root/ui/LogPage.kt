package com.fatbrother1.k40root.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fatbrother1.k40root.core.FlowController
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
fun LogPage(top: Dp, bottom: Dp, controller: FlowController) {
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()

    LaunchedEffect(controller.logLines.size) {
        if (controller.logLines.isNotEmpty()) {
            listState.animateScrollToItem(controller.logLines.size - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 16.dp, end = 16.dp, top = top),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("运行日志", fontSize = 16.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    "复制",
                    onClick = {
                        clipboard.setText(AnnotatedString(controller.logLines.joinToString("\n")))
                    },
                )
                TextButton("清空", onClick = { controller.clearLogs() })
            }
        }

        SelectionContainer {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 8.dp, bottom = bottom),
            ) {
                items(controller.logLines) { line ->
                    val color = when {
                        line.contains("PASS") || line.contains("uid=0 OK") -> OkGreen
                        line.contains("FAIL") || line.contains("失败") ||
                            line.contains("error", ignoreCase = true) -> ErrorRed
                        line.startsWith("==") -> AccentOrange
                        else -> COUITheme.colorScheme.labelSecondaryVariant
                    }
                    Text(
                        text = line,
                        modifier = Modifier.padding(vertical = 1.dp),
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontFamily = FontFamily.Monospace,
                        color = color,
                    )
                }
            }
        }
    }
}
