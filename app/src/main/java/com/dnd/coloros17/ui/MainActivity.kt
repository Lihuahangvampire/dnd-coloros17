package com.dnd.coloros17.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dnd.coloros17.Dnd17Hooks
import com.dnd.coloros17.R
import dev.irisui.content.IrisGroupedList
import dev.irisui.content.IrisListItem
import dev.irisui.content.IrisSectionHeader
import dev.irisui.inputs.IrisNumberPicker
import dev.irisui.inputs.IrisSwitch
import dev.irisui.navigation.IrisLargeTitleScaffold
import dev.irisui.navigation.titleScrollOffset
import dev.irisui.popups.IrisDialog
import dev.irisui.ui.IrisApp
import dev.irisui.core.IrisText
import dev.irisui.core.IrisTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppRoot()
        }
    }
}

private const val PREFS_UI = "dnd17_ui"
private const val KEY_THEME_MODE = "theme_mode"

/** 0 = 跟随系统，1 = 浅色，2 = 深色 */
private fun themeModeLabel(mode: Int): String = when (mode) {
    1 -> "浅色"
    2 -> "深色"
    else -> "跟随系统"
}

@Composable
private fun AppRoot() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE) }
    var themeMode by remember { mutableStateOf(prefs.getInt(KEY_THEME_MODE, 0)) }

    val darkTheme = when (themeMode) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }

    fun cycleTheme() {
        themeMode = (themeMode + 1) % 3
        prefs.edit().putInt(KEY_THEME_MODE, themeMode).apply()
    }

    IrisApp(darkTheme = darkTheme) {
        SettingsPage(themeMode = themeMode, onCycleTheme = { cycleTheme() })
    }
}

/** 标题栏右侧的主题模式图标：点一下 跟随系统 → 浅色 → 深色 → 跟随系统 */
@Composable
private fun ThemeModeIcon(
    themeMode: Int,
    onCycle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val icon = when (themeMode) {
        1 -> R.drawable.ic_theme_light
        2 -> R.drawable.ic_theme_dark
        else -> R.drawable.ic_theme_auto
    }
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(IrisTheme.colors.surfaceVariant)
            .clickable(onClick = onCycle),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(icon),
            contentDescription = "主题模式：" + themeModeLabel(themeMode),
            colorFilter = ColorFilter.tint(IrisTheme.colors.content),
            modifier = Modifier.size(22.dp),
        )
    }
}

private const val KEY_PRECISE = "dnd_precise_enabled"
private const val KEY_PRESETS = "dnd_custom_presets"
private const val SYSTEM_MINUTES = "60,120,300,480"

@Composable
private fun SettingsPage(themeMode: Int, onCycleTheme: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var precise by remember { mutableStateOf(true) }
    var presets by remember { mutableStateOf(listOf<Int>()) }
    var moduleActive by remember { mutableStateOf(false) }
    var hasRoot by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    var showAdd by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<Int?>(null) }

    fun reload() {
        precise = try {
            Settings.Global.getInt(context.contentResolver, KEY_PRECISE, 1) == 1
        } catch (t: Throwable) {
            true
        }
        // 前置条件：模块激活标志 / Root 标志都由 SystemUI 进程里的 hook 写入 Settings.Global
        moduleActive = try {
            Settings.Global.getInt(context.contentResolver, "dnd_custom_module_active", 0) == 1
        } catch (t: Throwable) {
            false
        }
        hasRoot = try {
            Settings.Global.getInt(context.contentResolver, "dnd_custom_has_root", 0) == 1
        } catch (t: Throwable) {
            false
        }
        presets = try {
            val raw = Settings.Global.getString(context.contentResolver, KEY_PRESETS) ?: ""
            raw.split(',')
                .mapNotNull { it.trim().toIntOrNull() }
                .filter { it in 1..1440 }
                .distinct()
                .sorted()
        } catch (t: Throwable) {
            emptyList()
        }
        refresh++
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reload()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val listState = rememberLazyListState()

    IrisLargeTitleScaffold(
        title = "免打扰时长",
        scrollOffset = listState.titleScrollOffset(),
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding,
        ) {
            item {
                Box(Modifier.fillMaxWidth()) {
                    LargeTitle()
                    // 与展开态大标题同一行：右侧 16 dp 边距，垂直方向贴着标题行居中
                    ThemeModeIcon(
                        themeMode = themeMode,
                        onCycle = onCycleTheme,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 1.dp, end = 16.dp),
                    )
                }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    IrisSectionHeader("前置条件", topPadding = 0.dp)
                    IrisGroupedList {
                        item {
                            IrisListItem(
                                headline = "LSPosed 模块",
                                supporting = if (moduleActive) {
                                    "已激活，作用于系统界面（SystemUI）进程"
                                } else {
                                    "未激活：请在 LSPosed 中启用本模块"
                                },
                                value = if (moduleActive) "已激活" else "未激活",
                                showChevron = !moduleActive,
                                onClick = { if (!moduleActive) openLsposed(context) },
                            )
                        }
                        item {
                            IrisListItem(
                                headline = "Root",
                                supporting = if (hasRoot) {
                                    "已检测到 su / KernelSU"
                                } else {
                                    "未检测到：部分设置写入需要 Root 授权"
                                },
                                value = if (hasRoot) "可用" else "不可用",
                            )
                        }
                        item {
                            IrisListItem(
                                headline = "作用域",
                                supporting = "需勾选「系统界面 / SystemUI」，否则免打扰面板不会生效",
                                value = if (moduleActive) "已包含" else "待检查",
                                showChevron = true,
                                onClick = { openAppDetails(context) },
                            )
                        }
                    }

                    IrisGroupedList {
                        item {
                            IrisListItem(
                                headline = "精细时间档位",
                                supporting = if (precise) {
                                    "非整点档位生效，面板底部提供“自定义时长…”入口"
                                } else {
                                    "已关闭：仅保留系统整点档位 1 / 2 / 5 / 8 小时"
                                },
                                trailing = {
                                    IrisSwitch(checked = precise, onCheckedChange = { on ->
                                        precise = on
                                        try {
                                            Settings.Global.putInt(
                                                context.contentResolver, KEY_PRECISE, if (on) 1 else 0
                                            )
                                        } catch (t: Throwable) {
                                            reload()
                                        }
                                    })
                                },
                            )
                        }
                    }

                    IrisSectionHeader("自定义档位", topPadding = 24.dp)

                    IrisGroupedList {
                        presets.forEach { minutes ->
                            item {
                                IrisListItem(
                                    headline = Dnd17Hooks.formatPreset(minutes),
                                    value = "点按删除",
                                    onClick = { pendingDelete = minutes },
                                )
                            }
                        }
                        if (presets.isEmpty()) {
                            item {
                                IrisListItem(
                                    headline = "暂无自定义档位",
                                    supporting = "点下面的“新增档位”添加，例如 1 小时 32 分钟",
                                )
                            }
                        }
                        item {
                            IrisListItem(
                                headline = "新增档位…",
                                showChevron = true,
                                onClick = { showAdd = true },
                            )
                        }
                    }

                    IrisSectionHeader("系统原生档位", topPadding = 24.dp)
                    IrisGroupedList {
                        SYSTEM_MINUTES.split(',')
                            .mapNotNull { it.trim().toIntOrNull() }
                            .forEach { minutes ->
                                item {
                                    IrisListItem(
                                        headline = Dnd17Hooks.formatPreset(minutes),
                                        value = "系统原生",
                                        supporting = "不可在此删除；关闭“精细时间档位”后仍保留",
                                    )
                                }
                            }
                    }

                    IrisSectionHeader("说明", topPadding = 24.dp)
                    IrisGroupedList {
                        item {
                            IrisListItem(
                                headline = "与系统档位混排",
                                supporting = "自定义档位会按分钟数插入系统档位之间，点击后由系统免打扰通道生效。" +
                                    "关闭“精细时间档位”后整个模块退回原生行为，无需卸载。",
                            )
                        }
                        item {
                            IrisListItem(
                                headline = "主题模式",
                                value = themeModeLabel(themeMode),
                                onClick = onCycleTheme,
                            )
                        }
                        item {
                            IrisListItem(
                                headline = "版本",
                                value = "17.2.24",
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        AddDialog(
            existing = presets,
            onDismiss = { showAdd = false },
            onConfirm = { minutes ->
                val merged = (presets + minutes).distinct().sorted()
                try {
                    Settings.Global.putString(
                        context.contentResolver, KEY_PRESETS, merged.joinToString(",")
                    )
                } catch (t: Throwable) {
                }
                showAdd = false
                reload()
            },
        )
    }

    pendingDelete?.let { minutes ->
        IrisDialog(
            visible = true,
            onDismissRequest = { pendingDelete = null },
            title = "删除档位",
            message = "删除“${Dnd17Hooks.formatPreset(minutes)}”？",
            confirmText = "删除",
            dismissText = "取消",
            destructive = true,
            onConfirm = {
                val merged = presets.filter { it != minutes }
                try {
                    Settings.Global.putString(
                        context.contentResolver, KEY_PRESETS, merged.joinToString(",")
                    )
                } catch (t: Throwable) {
                }
                pendingDelete = null
                reload()
            },
        )
    }
}

@Composable
private fun AddDialog(
    existing: List<Int>,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var hours by remember { mutableStateOf(0) }
    var minutes by remember { mutableStateOf(45) }

    val total = hours * 60 + minutes
    val duplicate = existing.contains(total) || SYSTEM_MINUTES.split(',').map { it.toInt() }.contains(total)
    val valid = total in 1..1440 && !duplicate && existing.size < 10

    IrisDialog(
        visible = true,
        onDismissRequest = onDismiss,
        title = "新增档位",
        message = when {
            duplicate -> "该时长已存在"
            existing.size >= 10 -> "自定义档位最多 10 个"
            else -> "总时长 ${Dnd17Hooks.formatPreset(total.coerceAtLeast(1))}"
        },
        confirmText = "添加",
        dismissText = "取消",
        confirmEnabled = valid,
        onConfirm = { onConfirm(total) },
        content = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IrisNumberPicker(
                        value = hours,
                        onValueChange = { hours = it },
                        range = 0..23,
                    )
                    IrisText("小时", style = IrisTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IrisNumberPicker(
                        value = minutes,
                        onValueChange = { minutes = it },
                        range = 0..59,
                    )
                    IrisText("分钟", style = IrisTheme.typography.bodySmall)
                }
            }
        },
    )
}

/** 跳转到 LSPosed 管理器（优先新版包名，兼容旧版 Xposed Installer） */
private fun openLsposed(context: Context) {
    val candidates = listOf(
        "org.lsposed.manager",
        "de.robv.android.xposed.installer",
        "com.android.xposed.installer",
    )
    for (pkg in candidates) {
        val intent = try {
            context.packageManager.getLaunchIntentForPackage(pkg)
        } catch (t: Throwable) {
            null
        }
        if (intent != null) {
            try {
                context.startActivity(intent)
                return
            } catch (t: Throwable) {
            }
        }
    }
    // 都找不到时退到应用详情，让用户自行定位
    openAppDetails(context)
}

/** 跳转到本应用详情页（用于设置 LSPosed 作用域 / 权限） */
private fun openAppDetails(context: Context) {
    try {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:" + context.packageName),
        )
        context.startActivity(intent)
    } catch (t: Throwable) {
    }
}









