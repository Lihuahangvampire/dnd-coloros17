package com.dnd.coloros17.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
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

/** 时间档位卡片右上角的刷新按钮：外部（磁贴）改动后手动拉一次 */
@Composable
private fun RefreshIconButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(IrisTheme.colors.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_refresh),
            contentDescription = "刷新档位",
            colorFilter = ColorFilter.tint(IrisTheme.colors.contentSecondary),
            modifier = Modifier.size(17.dp),
        )
    }
}

/** 说明行右侧的问号小图标，点整行或图标都会弹出完整说明 */
@Composable
private fun InfoBadge() {
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(IrisTheme.colors.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        IrisText(
            "?",
            style = IrisTheme.typography.bodySmall,
            color = IrisTheme.colors.contentSecondary,
        )
    }
}

private const val KEY_PRECISE = "dnd_precise_enabled"
private const val KEY_PRESETS = "dnd_custom_presets"
private const val KEY_SYSTEM_PRESETS = "dnd_system_presets"
private val DEFAULT_MINUTES = listOf(60, 120, 300, 480)

/** 说明卡片的完整文案：第一行只放摘要，点问号后再展示这一整段 */
private const val INFO_TEXT =
    "精细开：只用自定义档位（默认 1/2/5/8 小时，可加非整点时长）。\n" +
        "精细关：只用系统原生 int 档位（默认 1/2/5/8 小时，同样可增删）。\n" +
        "两套数据完全独立；磁贴里增删档位会写回同一组键，应用重新进入或点右上角刷新即可同步。"

/** 与 SystemUI 内 hook 约定的同步通道：应用写 Settings.Global 无权限，由模块代写并立刻刷新磁贴 */
private const val ACTION_PROXY_SAVE = "com.dnd.coloros17.action.PROXY_SAVE"
private const val EXTRA_OP = "op"
private const val EXTRA_PRESETS = "presets"
private const val EXTRA_PRECISE = "precise"
private const val OP_PRESETS = "presets"
private const val OP_SYSTEM_PRESETS = "system_presets"
private const val OP_PRECISE = "precise"
private const val OP_RESTORE = "restore"

/** 写一套档位：直写（有权限时）+ 广播都发，广播让 SystemUI 内的 hook 立刻重建磁贴列表 */
private fun writeMinutes(context: Context, key: String, op: String, presets: List<Int>) {
    val csv = presets.joinToString(",")
    try {
        Settings.Global.putString(context.contentResolver, key, csv)
    } catch (t: Throwable) {
    }
    try {
        context.sendBroadcast(
            Intent(ACTION_PROXY_SAVE)
                .setPackage("com.android.systemui")
                .putExtra(EXTRA_OP, op)
                .putExtra(EXTRA_PRESETS, csv),
        )
    } catch (t: Throwable) {
    }
}

private fun writePresets(context: Context, presets: List<Int>) =
    writeMinutes(context, KEY_PRESETS, OP_PRESETS, presets)

private fun writeSystemPresets(context: Context, presets: List<Int>) =
    writeMinutes(context, KEY_SYSTEM_PRESETS, OP_SYSTEM_PRESETS, presets)

private fun writePrecise(context: Context, on: Boolean) {
    try {
        Settings.Global.putInt(context.contentResolver, KEY_PRECISE, if (on) 1 else 0)
    } catch (t: Throwable) {
    }
    try {
        context.sendBroadcast(
            Intent(ACTION_PROXY_SAVE)
                .setPackage("com.android.systemui")
                .putExtra(EXTRA_OP, OP_PRECISE)
                .putExtra(EXTRA_PRECISE, on),
        )
    } catch (t: Throwable) {
    }
}

private fun requestRestoreSystem(context: Context) {
    try {
        context.sendBroadcast(
            Intent(ACTION_PROXY_SAVE)
                .setPackage("com.android.systemui")
                .putExtra(EXTRA_OP, OP_RESTORE),
        )
    } catch (t: Throwable) {
    }
}

@Composable
private fun SettingsPage(themeMode: Int, onCycleTheme: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var precise by remember { mutableStateOf(true) }
    var presets by remember { mutableStateOf(DEFAULT_MINUTES) }
    var systemPresets by remember { mutableStateOf(DEFAULT_MINUTES) }
    var moduleActive by remember { mutableStateOf(false) }
    var hasRoot by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    var showAdd by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<Int?>(null) }

    fun readMinutes(key: String): List<Int> =
        try {
            val raw = Settings.Global.getString(context.contentResolver, key)
            if (raw == null) {
                DEFAULT_MINUTES
            } else {
                raw.split(',')
                    .mapNotNull { it.trim().toIntOrNull() }
                    .filter { it in 1..1440 }
                    .distinct()
                    .sorted()
            }
        } catch (t: Throwable) {
            DEFAULT_MINUTES
        }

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
        presets = readMinutes(KEY_PRESETS)
        systemPresets = readMinutes(KEY_SYSTEM_PRESETS)
        refresh++
    }

    val activePresets = if (precise) presets else systemPresets
    fun saveActive(list: List<Int>) {
        if (precise) writePresets(context, list) else writeSystemPresets(context, list)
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
                                showChevron = true,
                                onClick = { openLsposed(context) },
                            )
                        }
                        item {
                            IrisListItem(
                                headline = "Root",
                                supporting = if (hasRoot) {
                                    "已检测到 su / KernelSU，点击打开 KernelSU"
                                } else {
                                    "未检测到：部分设置写入需要 Root 授权，点击打开 KernelSU"
                                },
                                value = if (hasRoot) "可用" else "不可用",
                                showChevron = true,
                                onClick = { openKernelsu(context) },
                            )
                        }
                        item {
                            IrisListItem(
                                headline = "作用域",
                                supporting = "需勾选「系统界面 / SystemUI」，点击打开 LSPosed",
                                value = if (moduleActive) "已包含" else "待检查",
                                showChevron = true,
                                onClick = { openLsposed(context) },
                            )
                        }
                    }

                    // 单张卡片：精细开关 + 当前模式的档位列表 + 新增 / 恢复默认
                    IrisSectionHeader(
                        "时间档位",
                        topPadding = 24.dp,
                        trailing = { RefreshIconButton { reload() } },
                    )

                    IrisGroupedList {
                        item {
                            IrisListItem(
                                headline = "精细时间档位",
                                supporting = if (precise) {
                                    "磁贴只用自定义档位（默认 1/2/5/8 小时，可加非整点时长）"
                                } else {
                                    "磁贴只用系统原生档位（默认 1/2/5/8 小时，可增删）"
                                },
                                trailing = {
                                    IrisSwitch(checked = precise, onCheckedChange = { on ->
                                        precise = on
                                        writePrecise(context, on)
                                        // 代理写入是异步的，稍后再读回真实值并让磁贴立即重建
                                        Handler(Looper.getMainLooper()).postDelayed({ reload() }, 300)
                                    })
                                },
                            )
                        }
                        activePresets.forEach { minutes ->
                            item {
                                IrisListItem(
                                    headline = Dnd17Hooks.formatPreset(minutes),
                                    value = "点按删除",
                                    onClick = { pendingDelete = minutes },
                                )
                            }
                        }
                        if (activePresets.isEmpty()) {
                            item {
                                IrisListItem(
                                    headline = "暂无档位",
                                    supporting = "点下面的“新增档位”添加，或一键恢复系统默认时间",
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
                        item {
                            IrisListItem(
                                headline = "恢复系统默认时间",
                                supporting = "把 1 / 2 / 5 / 8 小时加进列表，已有档位保留",
                                showChevron = true,
                                onClick = {
                                    requestRestoreSystem(context)
                                    Handler(Looper.getMainLooper())
                                        .postDelayed({ reload() }, 300)
                                },
                            )
                        }
                    }

                    IrisSectionHeader("说明", topPadding = 24.dp)
                    IrisGroupedList {
                        item {
                            IrisListItem(
                                headline = "两种模式、两套数据",
                                supporting = "点右侧问号查看完整说明",
                                trailing = { InfoBadge() },
                                onClick = { showInfo = true },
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
                                value = "17.2.30",
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        AddDialog(
            existing = activePresets,
            onDismiss = { showAdd = false },
            onConfirm = { minutes ->
                val merged = (activePresets + minutes).distinct().sorted()
                saveActive(merged)
                showAdd = false
                Handler(Looper.getMainLooper()).postDelayed({ reload() }, 300)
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
                saveActive(activePresets.filter { it != minutes })
                pendingDelete = null
                Handler(Looper.getMainLooper()).postDelayed({ reload() }, 300)
            },
        )
    }

    if (showInfo) {
        IrisDialog(
            visible = true,
            onDismissRequest = { showInfo = false },
            title = "说明",
            message = INFO_TEXT,
            confirmText = "知道了",
            dismissText = null,
            onConfirm = { showInfo = false },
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
    val duplicate = existing.contains(total)
    val valid = total in 1..1440 && !duplicate && existing.size < 10

    IrisDialog(
        visible = true,
        onDismissRequest = onDismiss,
        title = "新增档位",
        message = when {
            duplicate -> "该时长已存在"
            existing.size >= 10 -> "档位最多 10 个"
            else -> "总时长 ${Dnd17Hooks.formatPreset(total.coerceAtLeast(1))}"
        },
        confirmText = "添加",
        dismissText = "取消",
        confirmEnabled = valid,
        onConfirm = { onConfirm(total) },
        content = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(48.dp, Alignment.CenterHorizontally),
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

/** 跳转到 LSPosed 管理器（显式组件优先，兼容旧版 Xposed Installer） */
private fun openLsposed(context: Context) {
    // LSPosed 的管理器在部分版本里 getLaunchIntentForPackage 返回 null，
    // 直接点名 Activity，保证点“LSPosed 模块 / 作用域”一定能进管理器
    val components = listOf(
        "org.lsposed.manager" to "org.lsposed.manager.ui.activity.MainActivity",
        "de.robv.android.xposed.installer" to "de.robv.android.xposed.installer.WelcomeActivity",
        "com.android.xposed.installer" to "com.android.xposed.installer.WelcomeActivity",
    )
    for ((pkg, cls) in components) {
        try {
            context.startActivity(
                Intent().setClassName(pkg, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        } catch (t: Throwable) {
        }
    }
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
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (t: Throwable) {
            }
        }
    }
    // 都找不到时退到应用详情，让用户自行定位
    openAppDetails(context)
}

/** 跳转到 KernelSU 管理器（显式组件优先，兼容 KernelSU Next / SuKiSU） */
private fun openKernelsu(context: Context) {
    val components = listOf(
        "me.weishu.kernelsu" to "me.weishu.kernelsu.ui.MainActivity",
        "com.rifsxd.ksunext" to "com.rifsxd.ksunext.ui.MainActivity",
        "com.sukisu.ultra" to "com.sukisu.ultra.ui.MainActivity",
    )
    for ((pkg, cls) in components) {
        try {
            context.startActivity(
                Intent().setClassName(pkg, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        } catch (t: Throwable) {
        }
    }
    val candidates = listOf(
        "me.weishu.kernelsu",
        "com.rifsxd.ksunext",
        "com.sukisu.ultra",
    )
    for (pkg in candidates) {
        val intent = try {
            context.packageManager.getLaunchIntentForPackage(pkg)
        } catch (t: Throwable) {
            null
        }
        if (intent != null) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (t: Throwable) {
            }
        }
    }
    Toast.makeText(context, "未找到 KernelSU 管理器", Toast.LENGTH_SHORT).show()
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









