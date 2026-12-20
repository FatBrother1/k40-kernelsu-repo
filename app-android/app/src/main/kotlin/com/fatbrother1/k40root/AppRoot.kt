package com.fatbrother1.k40root

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.fatbrother1.k40root.core.FlowController
import com.fatbrother1.k40root.ui.ConfirmFlowDialog
import com.fatbrother1.k40root.ui.FlowPage
import com.fatbrother1.k40root.ui.LogPage
import com.fatbrother1.k40root.ui.OverviewPage
import com.fatbrother1.k40root.ui.SettingsPage
import io.github.suqi8.coui.kmp.basic.FloatingNavigationBar
import io.github.suqi8.coui.kmp.basic.FloatingNavigationBarItem
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.basic.SmallTopAppBar
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Home
import io.github.suqi8.coui.kmp.icon.extended.Notes
import io.github.suqi8.coui.kmp.icon.extended.NotesFill
import io.github.suqi8.coui.kmp.icon.extended.Playlist
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.SettingsFill
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch

private data class Tab(val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

private val tabs = listOf(
    Tab("概览", COUIIcons.Home, COUIIcons.Home),
    Tab("流程", COUIIcons.Playlist, COUIIcons.Playlist),
    Tab("日志", COUIIcons.Notes, COUIIcons.NotesFill),
    Tab("设置", COUIIcons.Settings, COUIIcons.SettingsFill),
)

@Composable
fun AppRoot(prefs: Prefs) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember {
        FlowController(context.applicationContext, scope) { prefs.endpoint }
    }
    DisposableEffect(Unit) {
        onDispose { controller.close() }
    }

    val pagerState = rememberPagerState(pageCount = { tabs.size })
    val bottomPadding = WindowInsets.navigationBars.asPaddingValues()
        .calculateBottomPadding()
        .let { if (it != 0.dp) 8.dp + it else 28.dp }

    var confirmFlow by remember { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            SmallTopAppBar(
                title = "K40 Root",
                color = COUITheme.colorScheme.backgroundWithCard,
            )
        },
        bottomBar = {
            Box(modifier = Modifier.padding(bottom = bottomPadding)) {
                FloatingNavigationBar(materialEffect = false) {
                    tabs.forEachIndexed { index, tab ->
                        FloatingNavigationBarItem(
                            selected = pagerState.currentPage == index,
                            onClick = {
                                scope.launch { pagerState.animateScrollToPage(index) }
                            },
                            icon = if (pagerState.currentPage == index) tab.selectedIcon else tab.icon,
                            label = tab.label,
                        )
                    }
                }
            }
        },
    ) { inner ->
        val top = inner.calculateTopPadding() + 8.dp
        val bottom = inner.calculateBottomPadding() + 16.dp
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            when (page) {
                0 -> OverviewPage(
                    top = top,
                    bottom = bottom,
                    prefs = prefs,
                    controller = controller,
                    onOpenFlow = { scope.launch { pagerState.animateScrollToPage(1) } },
                    onRunFull = { confirmFlow = true },
                )
                1 -> FlowPage(
                    top = top,
                    bottom = bottom,
                    controller = controller,
                    onRunFull = { confirmFlow = true },
                )
                2 -> LogPage(top = top, bottom = bottom, controller = controller)
                else -> SettingsPage(
                    top = top,
                    bottom = bottom,
                    prefs = prefs,
                    controller = controller,
                )
            }
        }
    }

    if (confirmFlow) {
        ConfirmFlowDialog(
            localMode = controller.localMode,
            onDismiss = { confirmFlow = false },
            onConfirm = {
                confirmFlow = false
                controller.runFullFlow()
            },
        )
    }
}
