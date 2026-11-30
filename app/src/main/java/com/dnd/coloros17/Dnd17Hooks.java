package com.dnd.coloros17;

import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Build;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import com.dnd.coloros17.xp.LoadPackageParam;
import com.dnd.coloros17.xp.XC_MethodHook;
import com.dnd.coloros17.xp.XposedBridge;
import com.dnd.coloros17.xp.XposedHelpers;

public final class Dnd17Hooks {

    // 自定义/预设行在 ListView item 上标记 tile 引用的 tag key（避免与系统资源 id 冲突）
    private static final int CUSTOM_TILE_KEY = 0x7f0a0001;
    // 行内标记该行对应的分钟数：-1 表示"自定义时长…"入口行，>0 表示预设档位（分钟）
    private static final int CUSTOM_MIN_KEY = 0x7f0a0002;
    // 精细模式的自定义档位（分钟，逗号分隔）；未写入过时默认等于系统原生 1/2/5/8 小时
    private static final String KEY_PRESETS = "dnd_custom_presets";
    // 系统模式的档位（分钟，逗号分隔）；未写入过时默认 1/2/5/8 小时，可在应用内增删
    private static final String KEY_SYSTEM_PRESETS = "dnd_system_presets";
    // 精细时间总开关（1 = 精细，0 = 纯系统原生）
    private static final String KEY_PRECISE = "dnd_precise_enabled";
    // 两套默认档位（分钟）：系统模式 / 精细模式各自独立，默认值相同
    private static final int[] DEFAULT_PRESET_MINUTES = {60, 120, 300, 480};
    // 管理面板（普通应用进程）无写 Settings.Global 权限：通过广播交由 SystemUI（hook 进程）代理写入，
    // 顺带立刻刷新磁贴面板列表，实现"应用 <-> 磁贴"双向同步
    private static final String ACTION_PROXY_SAVE = "com.dnd.coloros17" + ".action.PROXY_SAVE";
    private static final String EXTRA_PRESETS = "presets";
    private static final String EXTRA_OP = "op";
    private static final String EXTRA_PRECISE = "precise";
    private static final String OP_PRESETS = "presets";
    private static final String OP_SYSTEM_PRESETS = "system_presets";
    private static final String OP_PRECISE = "precise";
    private static final String OP_RESTORE = "restore";
    private static volatile boolean proxyReceiverReady = false;

    // 当前选中的预设档位（分钟）；系统档位/直到下次切换/倒计时变化时归 -1
    private static volatile int currentPresetMin = -1;
    // 当前选中的系统档位（分钟；0 = 直到下次关闭）。互斥由模块自管，不依赖系统 sel key。
    private static volatile int systemSelectedMin = 0;

    // 行级自管长按检测（系统长按通道在"直到下次关闭"等状态下可能失效）：
    // DOWN 记录目标行分钟并启动 550ms 定时，MOVE 超阈值/UP/CANCEL 取消，定时到则进入删除模式
    private static final Handler deleteLpHandler = new Handler(Looper.getMainLooper());
    private static volatile int lpRowMinutes = -1;

    // v13.6 滚动修复：ColorOS ViewDialog 分发层会消费面板内触摸，COUIListView 收不到滑动。
    // 通过 hook ViewGroup.dispatchTouchEvent（ViewDialog 走基类），将列表区触摸手动转交列表处理滚动。
    private static volatile View sDndList = null;
    private static volatile boolean sTouchHandling = false;
    private static final int[] sListLoc = new int[2];
    private static volatile float lpDownX = 0, lpDownY = 0;
    private static volatile long lpDownMs = 0;
    private static final Runnable lpRunnable = () -> {
        try {
            if (lpRowMinutes > 0) enterDeleteModeFromLongPress(lpRowMinutes);
        } catch (Throwable ignored) {
        }
        lpRowMinutes = -1;
    };

    private static void enterDeleteModeFromLongPress(int minutes) {
        if (pendingDeleteMinutes == -1) {
            pendingDeleteMinutes = minutes;
            if (lastTile != null) refreshList(lastTile);
            XposedBridge.log("DNDCustom: row touch long-press " + minutes + "min -> delete mode");
        }
    }

    private static void cancelLp() {
        deleteLpHandler.removeCallbacks(lpRunnable);
        lpRowMinutes = -1;
    }

    /** 行级长按自管：DOWN 启动 550ms 定时；UP/CANCEL 或滑动超阈值取消；不消费事件（返回 false） */
    private static void armRowLongPress(final View v, final int minutes, final Object tile) {
        try {
            v.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View view, MotionEvent ev) {
                    int a = ev.getActionMasked();
                    if (a == MotionEvent.ACTION_DOWN) {
                        lpRowMinutes = minutes;
                        lpDownX = ev.getRawX();
                        lpDownY = ev.getRawY();
                        lpDownMs = ev.getEventTime();
                        deleteLpHandler.removeCallbacks(lpRunnable);
                        deleteLpHandler.postDelayed(lpRunnable, 550);
                    } else if (a == MotionEvent.ACTION_MOVE) {
                        if (lpRowMinutes == minutes) {
                            try {
                                float slop = android.view.ViewConfiguration.get(view.getContext())
                                        .getScaledTouchSlop();
                                if (Math.abs(ev.getRawX() - lpDownX) > slop
                                        || Math.abs(ev.getRawY() - lpDownY) > slop) {
                                    cancelLp();
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                        cancelLp();
                    }
                    return false;
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: arm row long-press err " + t);
        }
    }

    // ---------- 第二轮改动：删除模式 + 可变系统档位 ----------
    // 删除图标 holder 的 tag（wrapCheckWithDelete 幂等标记：check 已包进 holder 时跳过重包）
    private static final int DELETE_HOLDER_TAG = 0x7f0a0003;
    // 磁贴一级面板内嵌"新增预设时长"滚轮的覆盖层 tag（融合面板，不跳管理界面）
    private static final int WHEEL_OVERLAY_TAG = 0x7f0a0005;
    // 最近一次展示的磁贴 detail 面板根容器（点击"自定义时长…"时在其内部覆盖滚轮）
    private static volatile ViewGroup lastDetailRoot = null;
    // 内嵌滚轮时被临时隐藏的时长列表（LinearLayout 占位：列表 GONE 后滚轮覆盖层才能占满）
    private static volatile View lastListView = null;
    // 内嵌滚轮显示中标志：滚轮显示时允许面板根放行子 View 的垂直手势（滑动滚轮）
    private static volatile boolean inlineWheelActive = false;
    // 删除模式目标分钟；-1 = 非删除模式（长按行进入，点击减号/其他操作退出）
    private static volatile int pendingDeleteMinutes = -1;
    // 用户真实选中的档位分钟；-1 = 交给系统判定。
    // 非整点档位无法用整数小时表示，系统按"当前 zen 时长反查数组"会把
    // zen_mode_duration_selected 归零，导致圆点消失或错位，故由本模块自己记账、
    // 在每行 bind 后覆盖选中态。
    private static volatile int sPickedMinutes = -1;
    // 最近一次"用户点档位"的时间戳：setZen 异步生效，状态刷新可能早于新条件落地，
    // 1.5s 内不做记账校准，避免刚点完就被自己的同步逻辑清掉圆点
    private static volatile long sPickAtMs = 0L;
    private static final int PRESS_TAG_ID = 0x0D0D00A1;
    // 最近一次行点击时间：抬手后系统若立刻整表重绑，会把还在淡出的按压高亮
    // 连同被复用的 View 一起画到上一个下标（白闪）。在淡出窗口内把重绑推迟到
    // 动画结束之后，高亮就能在本行原地收尾。
    private static volatile long sClickAtMs = 0L;
    private static final long REBIND_DELAY_MS = 260L;
    private static final Handler sRebindHandler = new Handler(Looper.getMainLooper());
    private static volatile boolean sRebindScheduled = false;
    // 删除态所在行的 RadioButton：长按时把圆点临时换成红叉。
    // 不包装、不换父容器，避免滚动后结构改动导致面板空白。
    private static volatile RadioButton sDeleteCheck = null;
    // 系统原生圆点 drawable 缓存：长按时记录，bind 时恢复被替换成红叉的行。
    // 不在"退出删除态"时恢复——zen 关闭瞬间列表处于 VISIBLE→GONE 过渡，
    // 此时 setButtonDrawable 会打断 RecyclerView 布局，导致再呼面板一片空白。
    private static volatile Drawable sOrigButtonDrawable = null;
    // ColorOS 17（RecyclerView 新架构）标志：一旦命中，ColorOS 16 的 ListView 通道整体让路，
    // 两套 hook / 状态互不进入对方的执行路径。
    private static volatile boolean sNewArch = false;
    // 删除模式退出通道1的辅助状态（DOWN 落在非目标项上 -> UP 时收回）
    private static volatile boolean downOutsideDeleteTarget = false;
    private static volatile int downOldPending = -1;
    // 最近一次展示的磁贴实例（删除通道/列表重绘用；参考仓库同思路 lastTile）
    private static volatile Object lastTile = null;
    // 系统档位（分钟）——内存态可变列表：删除后对应档位行消失，SystemUI 重启恢复系统默认
    private static final List<Integer> currentDurations = new ArrayList<>();
    // 新架构：与 mZenModeDurationTime 扩展数组逐项对应的档位分钟快照（系统档位 + 用户预设，升序）
    private static volatile List<Integer> sAllMinutes = new ArrayList<>();

    private static void ensureDurations() {
        synchronized (currentDurations) {
            if (currentDurations.isEmpty()) {
                // 第三轮改动：默认档位 1/2/5/8 小时（用户要求；原为 1/2/3/4/6/8/12）
                currentDurations.addAll(Arrays.asList(1, 2, 5, 8));
            }
        }
    }

    private static int[] durationsArray() {
        ensureDurations();
        synchronized (currentDurations) {
            int[] a = new int[currentDurations.size()];
            for (int i = 0; i < a.length; i++) a[i] = currentDurations.get(i);
            return a;
        }
    }

    /** 分钟是否属于系统档位（currentDurations 存小时，比较时 *60） */
    private static boolean isSystemDuration(int minutes) {
        ensureDurations();
        synchronized (currentDurations) {
            for (int h : currentDurations) {
                if (h * 60 == minutes) return true;
            }
        }
        return false;
    }

    /**
     * 档位列表组装：两种模式各用一套独立数据源，绝不混排。
     * - 精细关闭（系统模式）：只用 dnd_system_presets（默认 1/2/5/8 小时），可增删、可一键恢复
     * - 精细开启（精细模式）：只用 dnd_custom_presets（默认同为 1/2/5/8 小时），不再拼系统 4 档前缀
     */
    private static List<Integer> sortedAllMinutes(Context ctx) {
        ensureDurations();
        if (preciseEnabled(ctx)) return presetsList(ctx);
        return systemPresetsList(ctx);
    }

    // 精细时间总开关：关闭时整个模块退化为系统原生（只有整点档位，无入口行、无删除态）
    private static volatile boolean sPrecise = true;
    private static volatile long sPreciseAt = 0L;

    static boolean preciseEnabled(Context ctx) {
        if (ctx == null) return sPrecise;
        long now = System.currentTimeMillis();
        if (now - sPreciseAt < 1000L) return sPrecise;
        boolean v = true;
        try {
            v = Settings.Global.getInt(ctx.getContentResolver(), "dnd_precise_enabled", 1) == 1;
        } catch (Throwable ignored) {
        }
        sPrecise = v;
        sPreciseAt = now;
        return v;
    }

    /**
     * 同步系统档位数组 mZenModeDurationTime：
     * 混排列表（all）中，系统档位位置填对应小时，预设位置填 0（预设行被 getView 拦截，
     * 系统渲染不会取这些槽位；系统行渲染按列表索引取数，必须与列表顺序一致）。
     */
    private static void syncDurationsField(Object tile) {
        try {
            Context ctx = (Context) XposedHelpers.getObjectField(tile, "mContext");
            List<Integer> all = sortedAllMinutes(ctx);
            int[] want = new int[all.size()];
            for (int idx = 0; idx < all.size(); idx++) {
                int m = all.get(idx);
                want[idx] = isSystemDuration(m) ? m / 60 : 0;
            }
            XposedHelpers.setObjectField(tile, "mZenModeDurationTime", want);
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: syncDurationsField err " + t);
        }
    }

    /** libxposed 102 入口：只安装 ColorOS 17 需要的 hook。 */
    public static void install(final LoadPackageParam lpp) {
        hookModuleActiveMarker(lpp);
        hookNewArch(lpp);
    }

    /**
     * 重绑护栏：只对免打扰面板的 Adapter 生效。
     * 行点击后的 260ms 内，系统若请求整表重绑，先压住，等按压高亮淡出结束再真正执行。
     */
    private static void installRebindGuard(ClassLoader cl) {
        try {
            Class<?> base = XposedHelpers.findClassIfExists(
                    "androidx.recyclerview.widget.RecyclerView$Adapter", cl);
            if (base == null) {
                XposedBridge.log("DND17: RecyclerView.Adapter not found, rebind guard skipped");
                return;
            }
            XposedHelpers.findAndHookMethod(base, "notifyDataSetChanged", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject == null) return;
                    String owner = param.thisObject.getClass().getName();
                    if (!owner.startsWith("com.oplus.systemui.qs.tiles.OplusDndTile")) return;
                    long dt = System.currentTimeMillis() - sClickAtMs;
                    if (sClickAtMs == 0L || dt > REBIND_DELAY_MS) return;
                    param.setResult(null);
                    if (sRebindScheduled) return;
                    sRebindScheduled = true;
                    final Object adapter = param.thisObject;
                    long delay = Math.max(40L, REBIND_DELAY_MS - dt + 40L);
                    sRebindHandler.postDelayed(() -> {
                        sRebindScheduled = false;
                        try {
                            XposedHelpers.callMethod(adapter, "notifyDataSetChanged");
                        } catch (Throwable ignored) {
                        }
                    }, delay);
                    XposedBridge.log("DND17: rebind deferred by " + delay + "ms (dt=" + dt + ")");
                }
            });
            XposedBridge.log("DND17: rebind guard installed");
        } catch (Throwable t) {
            XposedBridge.log("DND17: rebind guard miss " + t);
        }
    }

    private static void hookNewArch(final LoadPackageParam lpp) {
        // 架构隔离：置位后，ColorOS 16 的 ListView 转交 hook / 长按通道全部直接 return
        sNewArch = true;
        XposedBridge.log("DND17: new-arch (RecyclerView) path, legacy16 disabled");

        // 1) 构造函数：写入扩展档位数组
        try {
            Class<?>[] types = {
                    findSafely(lpp, "com.android.systemui.qs.QSHost"),
                    findSafely(lpp, "com.android.systemui.qs.QsEventLogger"),
                    Looper.class, Handler.class,
                    findSafely(lpp, "com.android.systemui.plugins.FalsingManager"),
                    findSafely(lpp, "com.android.internal.logging.MetricsLogger"),
                    findSafely(lpp, "com.android.systemui.plugins.statusbar.StatusBarStateController"),
                    findSafely(lpp, "com.android.systemui.plugins.ActivityStarter"),
                    findSafely(lpp, "com.android.systemui.qs.logging.QSLogger"),
                    findSafely(lpp, "com.android.systemui.statusbar.policy.ZenModeController"),
                    SharedPreferences.class,
                    findSafely(lpp, "com.android.systemui.util.settings.SecureSettings"),
                    findSafely(lpp, "com.android.systemui.animation.DialogTransitionAnimator"),
                    findSafely(lpp, "com.oplus.systemui.qs.detail.interactor.OplusQSDetailInteractor$Factory"),
                    findSafely(lpp, "com.android.systemui.user.domain.interactor.SelectedUserInteractor"),
            };
            boolean ok = true;
            for (Class<?> c : types) {
                if (c == null) {
                    ok = false;
                    break;
                }
            }
            if (!ok) throw new NoSuchMethodException("constructor param type unresolved");
            Object[] hookArgs = new Object[types.length + 1];
            System.arraycopy(types, 0, hookArgs, 0, types.length);
            hookArgs[types.length] = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        applyDurationsNewArch(param.thisObject);
                        lastTile = param.thisObject;
                        // 常驻注册同步接收器：应用侧任何写入都经此落到 SystemUI 并立刻刷新面板
                        try {
                            Context c0 = (Context) XposedHelpers.getObjectField(
                                    param.thisObject, "mContext");
                            ensureProxyReceiver(c0);
                        } catch (Throwable ignored) {
                        }
                        XposedBridge.log("DNDCustom: new-arch durations -> "
                                + Arrays.toString(durationsArray()));
                    } catch (Throwable t) {
                        XposedBridge.log("DNDCustom: new-arch ctor after err " + t);
                    }
                }
            };
            XposedHelpers.findAndHookConstructor("com.oplus.systemui.qs.tiles.OplusDndTile",
                    lpp.classLoader, hookArgs);
            XposedBridge.log("DNDCustom: hooked new-arch OplusDndTile ctor (15 params)");
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: new-arch ctor hook miss: " + t);
        }

        installRebindGuard(lpp.classLoader);

        // 1b) 兜底：状态更新时幂等校正数组（构造 hook 未命中时仍能扩展档位）
        try {
            XposedHelpers.findAndHookMethod("com.oplus.systemui.qs.tiles.OplusDndTile",
                    lpp.classLoader, "handleUpdateState",
                    XposedHelpers.findClass("com.android.systemui.plugins.qs.QSTile$BooleanState",
                            lpp.classLoader),
                    Object.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                applyDurationsNewArch(param.thisObject);
                                try {
                                    Context c0 = (Context) XposedHelpers.getObjectField(
                                            param.thisObject, "mContext");
                                    ensureProxyReceiver(c0);
                                } catch (Throwable ignored) {
                                }
                                // 免打扰开/关会触发状态更新：关闭时清掉模块记账，
                                // 保证"关闭再打开"后圆点/删除态跟真实状态一致
                                syncPickWithRealityNewArch(param.thisObject);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            XposedBridge.log("DNDCustom: hooked new-arch handleUpdateState fallback");
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: new-arch handleUpdateState hook miss: " + t);
        }

        // 1c) 长按磁贴：ColorOS 17 原生长按即打开档位面板（实测两次长按均直接进入 panel，
        //     且 QSTileImpl.handleLongClick(Expandable) 从未被调用），故此处不再 hook，
        //     完全交给系统原生链路，避免重复打开面板或干扰长按语义。

        // 1d) 行文本：系统按占位小时渲染完标题后，用精确分钟覆盖（非整点显示 "1 小时 31 分钟"）。
        //     只改文本，不改布局/控件，视觉与系统行完全一致。
        try {
            Class<?> adapterCls = XposedHelpers.findClass(
                    "com.oplus.systemui.qs.tiles.OplusDndTile$Adapter", lpp.classLoader);
            Class<?> vhCls = XposedHelpers.findClass(
                    "androidx.recyclerview.widget.RecyclerView$ViewHolder", lpp.classLoader);
            XposedHelpers.findAndHookMethod(adapterCls, "onBindViewHolder", vhCls, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                int pos = (Integer) param.args[1];
                                Context rowCtx = null;
                                try {
                                    Object iv0 = XposedHelpers.getObjectField(param.args[0], "itemView");
                                    if (iv0 instanceof View) rowCtx = ((View) iv0).getContext();
                                } catch (Throwable ignored) {
                                }
                                // 两种模式都要接管长按（系统模式=删系统档位，精细模式=删自定义档位），
                                // 所以这里不做 precise 早退；标题/圆点按各自列表渲染即可。
                                // 恢复系统原生按压高亮（COUIStateEffectDrawable）。
                                // 白闪的真正成因是：抬手后系统整表重绑，正在淡出的高亮跟被复用的
                                // View 一起跑到上一个下标。解决办法不是关掉高亮，而是让重绑等
                                // 淡出动画结束（见 deferRebindIfNeeded），高亮就能在本行原地收尾。
                                try {
                                    Object bv = XposedHelpers.getObjectField(param.args[0], "itemView");
                                    if (bv instanceof View) {
                                        View iv = (View) bv;
                                        // 只有 ListSelectedItemLayout 这类行容器才有这个方法，
                                        // Header 等 LinearLayout 行没有，避免每次绑定打一条 miss 日志
                                        if (hasMethodInHierarchy(iv.getClass(), "setBackgroundAnimationEnabled")) {
                                            XposedHelpers.callMethod(iv, "setBackgroundAnimationEnabled", true);
                                        }
                                        iv.setAlpha(1f);
                                    }
                                } catch (Throwable ignored) {
                                }
                                if (pos < 2) {
                                    // Header 行与"保持开启"行不参与删除：清掉复用 itemView 上
                                    // 残留的档位长按监听，否则长按这两行会把删除图标弹到别的档位上
                                    try {
                                        Object hv = XposedHelpers.getObjectField(param.args[0], "itemView");
                                        if (hv instanceof View) ((View) hv).setOnLongClickListener(null);
                                    } catch (Throwable ignored) {
                                    }
                                    return;
                                }
                                int idx = pos - 2;
                                List<Integer> all = sAllMinutes;
                                if (all == null) return;
                                Object holder = param.args[0];
                                Object title = XposedHelpers.getObjectField(holder, "mTitle");
                                if (idx == all.size()) {
                                    // 末行：「自定义时长…」入口；入口行永不参与选中态
                                    if (title instanceof TextView) {
                                        ((TextView) title).setText("自定义时长…");
                                    }
                                    Object check = XposedHelpers.getObjectField(holder, "mCheckedTextView");
                                    if (check instanceof RadioButton) {
                                        ((RadioButton) check).setChecked(false);
                                    }
                                    // 入口行不可删除：清掉复用 itemView 上残留的长按监听
                                    try {
                                        Object iv = XposedHelpers.getObjectField(holder, "itemView");
                                        if (iv instanceof View) ((View) iv).setOnLongClickListener(null);
                                    } catch (Throwable ignored) {
                                    }
                                    return;
                                }
                                if (idx < 0 || idx > all.size()) return;
                                final int minutes = all.get(idx);
                                if (title instanceof TextView) {
                                    ((TextView) title).setText(formatPreset(minutes));
                                }
                                Object checkObj = XposedHelpers.getObjectField(holder, "mCheckedTextView");
                                // 选中态每次 bind 都归一化，避免复用 itemView 残留上一个状态的圆点：
                                // - 有模块记账（非整点档位系统算不准）→ 以记账为准
                                // - 无记账 → 跟系统 zen_mode_duration_selected 走（0 = 无档位选中）
                                if (checkObj instanceof RadioButton) {
                                    boolean want;
                                    if (sPickedMinutes > 0) {
                                        want = minutes == sPickedMinutes;
                                    } else {
                                        int sel = 0;
                                        try {
                                            sel = Settings.Secure.getInt(
                                                    ((Context) XposedHelpers.getObjectField(
                                                            XposedHelpers.getObjectField(param.thisObject, "this$0"),
                                                            "mContext")).getContentResolver(),
                                                    "zen_mode_duration_selected", 0);
                                        } catch (Throwable ignored) {
                                        }
                                        want = sel == idx + 1;
                                    }
                                    RadioButton rbNorm = (RadioButton) checkObj;
                                    rbNorm.setChecked(want);
                                }
                                // 长按：弹面板同材质的确认框（取消 / 删除），不再进入任何"删除图标"状态。
                                // 两种模式下所有时长行都可删，删乱了用应用内"恢复系统默认时间"还原。
                                Object itemViewObj = XposedHelpers.getObjectField(holder, "itemView");
                                if (itemViewObj instanceof View) {
                                    final View itemView = (View) itemViewObj;
                                    final int rowMinutes = minutes;
                                    itemView.setOnLongClickListener(new View.OnLongClickListener() {
                                        @Override
                                        public boolean onLongClick(View v) {
                                            Object t = lastTile;
                                            showDeleteConfirm(t, v.getContext(), rowMinutes, v);
                                            return true;
                                        }
                                    });
                                    itemView.setLongClickable(true);
                                }
                            } catch (Throwable ignored) {
                                // 单行文本失败不影响系统渲染
                            }
                        }
                    });
            XposedBridge.log("DNDCustom: hooked new-arch bind text");
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: new-arch bind text hook miss: " + t);
        }

        // 1e) 行点击：整小时档位放行系统原逻辑（含埋点）；非整点档位接管，
        //     用真实分钟调 ZenModeConfig.toTimeCondition + ZenModeController.setZen（系统 API）。
        try {
            Class<?> lambdaCls = XposedHelpers.findClass(
                    "com.oplus.systemui.qs.tiles.OplusDndTile$Adapter$$ExternalSyntheticLambda0",
                    lpp.classLoader);
            XposedHelpers.findAndHookMethod(lambdaCls, "onClick", View.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        int pos1 = XposedHelpers.getIntField(param.thisObject, "f$1");
                        Object adpGate = XposedHelpers.getObjectField(param.thisObject, "f$0");
                        Object tileGate = XposedHelpers.getObjectField(adpGate, "this$0");
                        Context ctxGate = (Context) XposedHelpers.getObjectField(tileGate, "mContext");
                        boolean precise = preciseEnabled(ctxGate);
                        // 记录点击时刻：重绑护栏据此把整表重绑推迟到按压高亮淡出之后
                        sClickAtMs = System.currentTimeMillis();
                        // 合成点击/手势被打断时 ACTION_UP 可能收不到，这里兜底把压暗的透明度复原
                        resetRowAlpha();
                        XposedBridge.log("DNDCustom: click pos1=" + pos1 + " precise=" + precise
                                + " t=" + (System.currentTimeMillis() % 100000));
                        if (pos1 <= 0) {
                            // "保持开启，直到手动关闭"：清掉模块的选中记账，交回系统判定
                            sPickedMinutes = -1;
                            sPickAtMs = System.currentTimeMillis();
                            return;
                        }
                        int idx = pos1 - 1;
                        List<Integer> all = sAllMinutes;
                        if (all == null) return;
                        if (precise && idx == all.size()) {
                            // 末行「自定义时长…」：打开内嵌滚轮新增预设（只有精细模式有这一行）
                            Object adp0 = XposedHelpers.getObjectField(param.thisObject, "f$0");
                            Object tile0 = XposedHelpers.getObjectField(adp0, "this$0");
                            Context ctx0 = (Context) XposedHelpers.getObjectField(tile0, "mContext");
                            showInlineWheel(tile0, ctx0, (View) param.args[0]);
                            param.setResult(null);
                            XposedBridge.log("DNDCustom: open inline wheel");
                            return;
                        }
                        if (idx < 0 || idx >= all.size()) return;
                        int minutes = all.get(idx);
                        // 系统模式下的整点档位：完全交回系统原链路，模块不做任何干预
                        if (!precise && minutes % 60 == 0) return;
                        // 记账：无论整点还是非整点，圆点都跟着这条记录走
                        sPickedMinutes = minutes;
                        sPickAtMs = System.currentTimeMillis();
                        if (minutes % 60 == 0) return; // 整点档位走系统原链路
                        Object adapter = XposedHelpers.getObjectField(param.thisObject, "f$0");
                        Object tile = XposedHelpers.getObjectField(adapter, "this$0");
                        Context ctx = (Context) XposedHelpers.getObjectField(tile, "mContext");
                        Object sui = XposedHelpers.getObjectField(tile, "mSelectedUserInteractor");
                        int userId = (Integer) XposedHelpers.callMethod(sui, "getSelectedUserId");
                        Object cond = XposedHelpers.callStaticMethod(
                                XposedHelpers.findClass("android.service.notification.ZenModeConfig",
                                        lpp.classLoader),
                                "toTimeCondition", ctx, minutes, userId);
                        Object condId = XposedHelpers.getObjectField(cond, "id");
                        Object ctrl = XposedHelpers.getObjectField(tile, "mController");
                        XposedHelpers.callMethod(ctrl, "setZen", "zen_mode_manual_duration", condId, 1);
                        // 编译期 SDK 未暴露 putIntForUser，走反射调用
                        XposedHelpers.callStaticMethod(Settings.Secure.class, "putIntForUser",
                                ctx.getContentResolver(), "zen_mode_duration_selected", pos1, userId);
                        // 不再 notifyDataSetChanged：整表重绑会把按下的行复用给上一个下标，
                        // 按压白底随即“跑到上一行”再淡出。圆点就地更新，其余行不动。
                        updateChecksInPlace(pos1);
                        param.setResult(null);
                        XposedBridge.log("DNDCustom: pick " + minutes + "min idx=" + idx);
                    } catch (Throwable t) {
                        // 接管失败不阻断：放行后系统按占位小时生效（时长有偏差，但不会崩）
                        XposedBridge.log("DNDCustom: pick err " + t);
                    }
                }
            });
            XposedBridge.log("DNDCustom: hooked new-arch item click");
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: new-arch item click hook miss: " + t);
        }

        // 2) 面板创建：确保 zen 已开启（否则系统返回空态）、缓存列表引用、刷新数据
        try {
            Class<?> detailAdapter = XposedHelpers.findClass(
                    "com.oplus.systemui.qs.tiles.OplusDndTile$ColorDndDetailAdapter", lpp.classLoader);
            XposedHelpers.findAndHookMethod(detailAdapter, "createDetailView",
                    Context.class, ViewGroup.class, boolean.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object tile = XposedHelpers.getObjectField(param.thisObject, "this$0");
                                // 免打扰关闭态：完全交回系统原生，不做任何干预。
                                // 此时系统返回"免打扰已关闭"空态，时长列表处于 GONE。
                                // 任何对列表的改动（改数组/notify/清删除态）都会在面板挂载后
                                // 留下 0x0 的内容宿主，导致之后重开面板一片空白。
                                // 模块在关闭态本就没有可见元素需要维护，直接放行即可。
                                Context zctx = (Context) XposedHelpers.getObjectField(tile, "mContext");
                                int zz = android.provider.Settings.Global.getInt(
                                        zctx.getContentResolver(), "zen_mode", 0);
                                if (zz == 0) {
                                    // 关闭态只做一件事：确保 sAllMinutes 已初始化。
                                    // 否则模块加载后第一次打开面板就是关闭态时，之后在面板里
                                    // 直接开启免打扰，bind 会因 sAllMinutes==null 而退回到系统
                                    // stock 档位，自定义档位（如 22:30）会暂时丢失。
                                    if (sAllMinutes == null) {
                                        sAllMinutes = new ArrayList<>(sortedAllMinutes(zctx));
                                    }
                                    return;
                                }
                                // 面板重建即退出删除态：否则 pendingDeleteMinutes 会跨面板残留，
                                // 退出控制中心再进来还能看到删除图标，且长按错位
                                exitDeleteModeNewArch();
                                // 面板重建即清掉内嵌滚轮残留：上次滚轮可能因为面板被提前关闭
                                // 而没走到 removeInlineWheel，列表会一直保持 GONE，
                                // 下一次打开面板就是一片空白（只剩背景模糊/压暗）
                                removeInlineWheel();
                                lastDetailRoot = null;
                                // 免打扰处于关闭态时，模块侧记账（选中/删除态）一律作废，
                                // 显示完全交回系统：关闭再打开的效果与原生一致
                                syncPickWithRealityNewArch(tile);
                                applyDurationsNewArch(tile);
                            } catch (Throwable t) {
                                XposedBridge.log("DNDCustom: new-arch cDV before err " + t);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object tile = XposedHelpers.getObjectField(param.thisObject, "this$0");
                                View list = (View) XposedHelpers.getObjectField(tile, "mDndList");
                                if (list != null) {
                                    sDndList = list;
                                    XposedBridge.log("DNDCustom: new-arch list="
                                            + list.getClass().getName());
                                }
                                Context actx = (Context) XposedHelpers.getObjectField(tile, "mContext");
                                int zenNow = android.provider.Settings.Global.getInt(
                                        actx.getContentResolver(), "zen_mode", 0);
                                // zen 关闭时系统返回的是"免打扰已关闭"空态视图。
                                // 旧实现会把它换成本地缓存的列表父容器——但那个父容器
                                // 属于上一次已经被移除的面板视图树，挂不进新窗口，
                                // 结果整个面板空白（只剩模糊+压暗）。这里交回系统原生视图。
                                View res = (View) param.getResult();
                                if (res != null) {
                                    // ★ 关键：zen 关闭态不干预 res 的 visibility/alpha。
                                    // 之前无条件 setVisibility(VISIBLE)+setAlpha(1f) 会干扰系统
                                    // 对空态视图的挂载/淡入流程（滚动后尤其明显），
                                    // 导致 ViewDialog 容器空挂（容器在、内容 0x0）。
                                    if (zenNow != 0) {
                                        if (res.getVisibility() != View.VISIBLE) res.setVisibility(View.VISIBLE);
                                        if (res.getAlpha() != 1f) res.setAlpha(1f);
                                    }
                                    XposedBridge.log("DNDCustom: cDV res=" + res.getClass().getSimpleName()
                                            + (list != null && containsView(res, list) ? " (with list)" : " (native)"));
                                }
                                // 数组已改写：通知 adapter 重算 item 数并重绑。
                                // 关键：只在免打扰真实开启（zen != 0）时才 notify。
                                // ColorOS 17 的 zen 关闭空态实现是：mDndList 自身保持 VISIBLE，
                                // 但通过祖先容器 GONE 隐藏它，所以 getVisibility() 会误判为可见，
                                // isShown() 才是 false。对这条隐藏列表 notify 会把面板内容高度
                                // 算成 0，之后从控制中心再点磁贴呼出的面板就是一片空白。
                                XposedBridge.log("DNDCustom: cDV list vis="
                                        + (list != null ? list.getVisibility() : -1)
                                        + " shown=" + (list != null && list.isShown())
                                        + " zen=" + zenNow);
                                if (zenNow != 0 && list != null) {
                                    // 系统在 createDetailView 里会用原生档位重置 mZenModeDurationTime，
                                    // 构建行时用的就是重置后的数组。必须在它返回后重新写一次，
                                    // 再统一 notify 一次（只 notify 一次，避免高度算 0 导致空白面板）。
                                    boolean changed = writeDurationsField(tile);
                                    XposedBridge.log("DNDCustom: cDV after rewrite changed=" + changed
                                            + " field=" + Arrays.toString((int[]) XposedHelpers
                                            .getObjectField(tile, "mZenModeDurationTime"))
                                            + " sAll=" + sAllMinutes);
                                    try {
                                        Object adp = XposedHelpers.getObjectField(tile, "mAdapter");
                                        if (adp != null) {
                                            Object cnt = XposedHelpers.callMethod(adp, "getItemCount");
                                            XposedBridge.log("DNDCustom: adapter count=" + cnt
                                                    + " cls=" + adp.getClass().getName());
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                    try {
                                        Object adp = XposedHelpers.getObjectField(tile, "mAdapter");
                                        if (adp != null) XposedHelpers.callMethod(adp, "notifyDataSetChanged");
                                    } catch (Throwable ignored) {
                                    }
                                }
                            } catch (Throwable t) {
                                XposedBridge.log("DNDCustom: new-arch cDV after err " + t);
                            }
                        }
                    });
            XposedBridge.log("DNDCustom: hooked new-arch createDetailView");
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: new-arch createDetailView hook miss: " + t);
        }

        // 3) 列表触摸转交（RecyclerView 与旧 ListView 同为 ViewGroup，面板分发层同样会吞事件）
        try {
            XposedHelpers.findAndHookMethod(android.view.ViewGroup.class, "dispatchTouchEvent",
                    android.view.MotionEvent.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!(param.thisObject instanceof android.view.View)) return;
                            String cn = param.thisObject.getClass().getName();
                            if (!cn.contains("SysUIViewDialogFrameLayout")) return;
                            View cur = sDndList;
                            if (cur == null || !cur.isShown()) {
                                return;
                            }
                            MotionEvent ev = (MotionEvent) param.args[0];
                            int a = ev.getActionMasked();
                            if (a == MotionEvent.ACTION_DOWN) {
                                cur.getLocationOnScreen(sListLoc);
                                float rx = ev.getRawX();
                                float ry = ev.getRawY();
                                int inBottom = sListLoc[1] + cur.getHeight();
                                boolean in = rx >= sListLoc[0] && rx <= sListLoc[0] + cur.getWidth()
                                        && ry >= sListLoc[1] && ry <= inBottom;
                                if (in) {
                                    // 不手动转交事件：请求祖先不要拦截，让系统按原生路径
                                    // 把触摸分发到 RecyclerView。手动 dispatchTouchEvent + 坐标偏移
                                    // 会让 RecyclerView 的嵌套滚动状态失效（canScrollVertically(-1)
                                    // 恒为 false），表现为只能往一个方向滚、滑不回顶部。
                                    try {
                                        android.view.ViewParent vp = cur.getParent();
                                        int guard = 0;
                                        while (vp != null && guard++ < 12) {
                                            vp.requestDisallowInterceptTouchEvent(true);
                                            vp = vp.getParent();
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        }
                    });
            XposedBridge.log("DNDCustom: hooked new-arch list touch relay");
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: new-arch touch relay err " + t);
        }
    }

    /**
     * 新架构：把档位表写入 mZenModeDurationTime（扩展数组法）。
     *
     * 设计要点：数组长度 = 系统档位数 + 用户预设档位数，系统据此推导
     * getItemCount / 分割线末行 / 卡片圆角分组 / 选中索引，全部自动正确，
     * 无需 hook Adapter 的计数与布局。
     *
     * 元素语义：整小时档位写真实小时（系统点击 ×60 后结果正确，走原生链路）；
     * 非整点档位写“四舍五入的占位小时”，仅用于撑起行数，真实分钟由
     * lambda.onClick 的 before hook（整小时放行、非整点接管）保证。
     */
    private static void applyDurationsNewArch(Object tile) {
        if (writeDurationsField(tile)) {
            try {
                Object adp = XposedHelpers.getObjectField(tile, "mAdapter");
                if (adp != null) XposedHelpers.callMethod(adp, "notifyDataSetChanged");
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 只写 mZenModeDurationTime，不 notify（返回是否发生变化）。
     * 拆出来是因为 createDetailView 的系统实现会在构建行之前重置该字段：
     * 必须在它返回之后重新写一次，再统一 notify 一次。
     */
    private static boolean writeDurationsField(Object tile) {
        try {
            Context ctx = (Context) XposedHelpers.getObjectField(tile, "mContext");
            boolean precise = preciseEnabled(ctx);
            List<Integer> all = sortedAllMinutes(ctx);
            sAllMinutes = new ArrayList<>(all);
            // 精细关闭：列表完全等于系统原生档位，不注入任何占位槽/入口行
            int extra = precise ? 1 : 0;
            int[] want = new int[all.size() + extra];
            for (int i = 0; i < all.size(); i++) {
                int m = all.get(i);
                // 系统按"小时"渲染原生行并据此决定行数：这里必须全部给正数（0 会被当成空槽丢掉），
                // 非整点档位先按四舍五入成小时占位，真实标题由 bind 钩子用精确分钟覆盖
                want[i] = Math.max(1, Math.round(m / 60f));
            }
            if (precise) want[all.size()] = 1; // 入口占位：撑起"自定义时长…"行
            Object cur = XposedHelpers.getObjectField(tile, "mZenModeDurationTime");
            boolean changed = !(cur instanceof int[] && Arrays.equals((int[]) cur, want));
            if (changed) {
                XposedHelpers.setObjectField(tile, "mZenModeDurationTime", want);
                XposedBridge.log("DNDCustom: durations -> " + Arrays.toString(want)
                        + " minutes=" + all + " precise=" + precise);
            }
            return changed;
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: writeDurationsField err " + t);
            return false;
        }
    }

    /** 沿类继承链探测无参方法是否存在（旧版 XposedHelpers 无 findMethodExactIfExists） */
    private static boolean hasMethodInHierarchy(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                c.getDeclaredMethod(name);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static Class<?> findSafely(LoadPackageParam lpp, String name) {
        Class<?> c = XposedHelpers.findClassIfExists(name, lpp.classLoader);
        if (c == null) {
            XposedBridge.log("DNDCustom: ctor param class not found: " + name);
        }
        return c;
    }

    /**
     * 构建注入行（预设档位行 / "自定义时长…"入口行共用）：
     * minutes > 0 -> 预设档位（点击应用倒计时、长按删除）；minutes == -1 -> 自定义入口（点击弹滚轮选择器）
     */
    private static View buildCustomRow(Context ctx, ViewGroup parent, final Object tile, Class<?> holderClass,
                                        String layout, String titleId, String checkId, String divId,
                                        final String titleText, final int minutes) {
        try {
            int layoutId = ctx.getResources().getIdentifier(layout, "layout", "com.android.systemui");
            if (layoutId == 0 || holderClass == null) {
                XposedBridge.log("DNDCustom: custom row inflate unavailable, skipping");
                return null;
            }
            // 与系统档位行同源渲染：系统行由 DetailInteractor 的 themeContext 渲染，
            // 此前自定义行用 tile.mContext（SystemUI 深色 theme）inflate，导致 radio 未选中
            // 圆环等控件色偏暗、与系统档位行不一致；统一改用 themeContext inflate。
            Context inflateCtx = ctx;
            try {
                Object di = XposedHelpers.getObjectField(tile, "mDetailInteractor");
                Context tc = (Context) XposedHelpers.callMethod(di, "getThemeContext");
                if (tc != null) inflateCtx = tc;
            } catch (Throwable th) {
                XposedBridge.log("DNDCustom: theme ctx err " + th);
            }
            View v = LayoutInflater.from(inflateCtx).inflate(layoutId, parent, false);
            int titleRid = ctx.getResources().getIdentifier(titleId, "id", "com.android.systemui");
            int checkRid = ctx.getResources().getIdentifier(checkId, "id", "com.android.systemui");
            int divRid = ctx.getResources().getIdentifier(divId, "id", "com.android.systemui");
            try {
                Object vh = null;
                try {
                    Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
                    java.lang.reflect.Field uf = unsafeClass.getDeclaredField("theUnsafe");
                    uf.setAccessible(true);
                    Object unsafe = uf.get(null);
                    vh = unsafeClass.getMethod("allocateInstance", Class.class).invoke(unsafe, holderClass);
                } catch (Throwable th2) {
                    XposedBridge.log("DNDCustom: unsafe alloc err " + th2);
                }
                if (vh == null) {
                    XposedBridge.log("DNDCustom: custom row viewholder unavailable");
                    return null;
                }
                XposedHelpers.setObjectField(vh, "mTitle", titleRid != 0 ? v.findViewById(titleRid) : new TextView(ctx));
                XposedHelpers.setObjectField(vh, "mCheckedTextView", checkRid != 0 ? v.findViewById(checkRid) : new RadioButton(ctx));
                XposedHelpers.setObjectField(vh, "mDividerLine", divRid != 0 ? v.findViewById(divRid) : new View(ctx));
                v.setTag(vh);
                v.setTag(CUSTOM_TILE_KEY, tile);
                v.setTag(CUSTOM_MIN_KEY, minutes);
            } catch (Throwable th) {
                XposedBridge.log("DNDCustom: custom row viewholder setup err " + th);
            }
            TextView title = titleRid != 0 ? (TextView) v.findViewById(titleRid) : null;
            if (title != null) {
                title.setText(titleText);
                // 改进1：与原生选项一致的颜色（couiColorLabelPrimary 主题属性）
                try {
                    Context themeCtx = (Context) XposedHelpers.callMethod(
                            XposedHelpers.getObjectField(tile, "mDetailInteractor"), "getThemeContext");
                    if (themeCtx != null) {
                        int attrId = themeCtx.getResources().getIdentifier(
                                "couiColorLabelPrimary", "attr", "com.android.systemui");
                        Class<?> occ = Class.forName("com.oplus.util.OplusContextUtil");
                        Method gm = occ.getMethod("getAttrColor", Context.class, int.class);
                        title.setTextColor((Integer) gm.invoke(null, themeCtx, attrId));
                    }
                } catch (Throwable ce) {
                    title.setTextColor(0xFFFFFFFF);
                }
            }
            if (divRid != 0 && v.findViewById(divRid) != null) {
                // 分割线规则（与系统原生一致）：预设档位行之间保留细分割线；
                // 仅"自定义时长…"入口行（列表末项）隐藏分割线
                View dvr = v.findViewById(divRid);
                dvr.setVisibility(minutes == -1 ? View.GONE : View.VISIBLE);
                // 第三轮改动①：分割线颜色与系统档位行统一（消除半透明叠加色差）
                dvr.setBackgroundColor(0xFF3A3A3F);
            }
            // 预设行：选中态跟随 currentPresetMin（系统档位/直到下次关闭的选中由 systemSelectedMin 互斥）
            RadioButton check = checkRid != 0 ? (RadioButton) v.findViewById(checkRid) : null;
            if (check != null) {
                check.setChecked(minutes > 0 && minutes == currentPresetMin);
            }
            if (minutes > 0) {
                // 预设档位行：点击应用倒计时（第三轮改动③：若处于删除模式先退出删除模式，再执行操作）
                v.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        XposedBridge.log("DNDCustom: preset row CLICKED " + minutes + "min");
                        if (pendingDeleteMinutes != -1) {
                            pendingDeleteMinutes = -1;
                            refreshList(tile);
                        }
                        currentPresetMin = minutes;
                        systemSelectedMin = 0;
                        clearSysSelection(ctx);
                        applyCountdown(tile, minutes);
                        refreshList(tile);
                    }
                });
                // 预设档位行：长按进入删除模式（出现删除图标，点击图标执行删除）
                v.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override
                    public boolean onLongClick(View view) {
                        XposedBridge.log("DNDCustom: preset row LONG clicked " + minutes + "min -> delete mode");
                        pendingDeleteMinutes = minutes;
                        refreshList(tile);
                        return true;
                    }
                });
                // 自管长按（系统长按通道在"直到下次关闭"等状态下失效时的兜底）
                armRowLongPress(v, minutes, tile);
                // 删除图标：删除模式下该行 RadioButton 右侧出现同尺寸红底白叉，
                // 点击图标直接删除该预设（不再弹确认框）
                if (check != null) {
                    wrapCheckWithDelete(v, tile, ctx, check, minutes, false);
                }
            } else {
                // 自定义入口行：点击弹滚轮选择器（第三轮改动③：先退出删除模式再弹面板）
                v.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        XposedBridge.log("DNDCustom: custom row CLICKED");
                        if (pendingDeleteMinutes != -1) {
                            pendingDeleteMinutes = -1;
                            refreshList(tile);
                        }
                        showInlineWheel(tile, ctx, view);
                    }
                });
            }
            return v;
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: custom row build err " + t);
            return null;
        }
    }

    /** 通知 Adapter 重绘（预设选中态/删除后刷新） */
    private static void refreshList(Object tile) {
        try {
            Object adapter = XposedHelpers.getObjectField(tile, "mAdapter");
            XposedHelpers.callMethod(adapter, "notifyDataSetChanged");
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: refreshList err " + t);
        }
    }

    // ---------- 第二轮改动：长按删除模式（参考仓库 wrapCheckWithDelete + DeleteIconView） ----------

    /**
     * 把行右侧 RadioButton 包进同尺寸 FrameLayout；删除模式下（pendingDeleteMinutes==minutes）
     * 在其几何中心覆盖一个等直径的红底白叉删除图标，点击图标执行删除。
     * 幂等：ListView convertView 复用时 check 已包进带 DELETE_HOLDER_TAG 的 holder，
     * 则跳过重包，仅更新图标可见性与点击目标。
     */
    private static void wrapCheckWithDelete(final View itemView, final Object tile, final Context ctx,
                                            final RadioButton check, final int minutes, final boolean isSystemRow) {
        try {
            ViewGroup parent = (ViewGroup) check.getParent();
            if (parent == null) return;
            FrameLayout holder = null;
            if (parent instanceof FrameLayout && parent.getTag() != null
                    && ((Integer) parent.getTag()) == DELETE_HOLDER_TAG) {
                holder = (FrameLayout) parent;
            }
            if (holder == null) {
                ViewGroup.LayoutParams lp = check.getLayoutParams();
                int idx = parent.indexOfChild(check);
                parent.removeView(check);
                holder = new FrameLayout(ctx);
                holder.setTag(DELETE_HOLDER_TAG);
                holder.setLayoutParams(lp);
                check.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER));
                holder.addView(check);
                parent.addView(holder, idx);
            }
            DeleteIconView icon = null;
            if (holder.getChildCount() > 1 && holder.getChildAt(1) instanceof DeleteIconView) {
                icon = (DeleteIconView) holder.getChildAt(1);
            } else {
                icon = new DeleteIconView(ctx);
                // 直径与 RadioButton 灰圈一致（buttonDrawable bounds - 2dp；兜底 24dp）
                final int[] size = {dp(ctx, 24)};
                try {
                    Drawable bd = check.getButtonDrawable();
                    Rect b = bd != null ? bd.getBounds() : null;
                    if (b != null && b.width() > 8 && b.width() < 96) {
                        size[0] = b.width() - dp(ctx, 2);
                    } else if (bd != null && bd.getIntrinsicWidth() > 8 && bd.getIntrinsicWidth() < 96) {
                        size[0] = bd.getIntrinsicWidth() - dp(ctx, 2);
                    }
                } catch (Throwable ignored) {
                }
                holder.addView(icon, new FrameLayout.LayoutParams(size[0], size[0],
                        Gravity.LEFT | Gravity.CENTER_VERTICAL));
            }
            final int fMin = minutes;
            final Object fTile = tile;
            final boolean fSys = isSystemRow;
            icon.setVisibility(pendingDeleteMinutes == minutes ? View.VISIBLE : View.GONE);
            icon.setOnClickListener(vv -> {
                try {
                    pendingDeleteMinutes = -1;
                    if (fSys) {
                        // 系统档位：从可变列表移除，行消失（内存态，SystemUI 重启恢复系统默认）
                        // fMin 为分钟（混排列表值），currentDurations 存小时，需 /60
                        synchronized (currentDurations) {
                            currentDurations.remove(Integer.valueOf(fMin / 60));
                        }
                        syncDurationsField(fTile);
                        XposedBridge.log("DNDCustom: system duration deleted " + fMin);
                    } else {
                        // 用户预设：从 Settings.Global 移除
                        Context c = (Context) XposedHelpers.getObjectField(fTile, "mContext");
                        List<Integer> presets = presetsList(c);
                        presets.remove(Integer.valueOf(fMin));
                        savePresets(c, presets);
                        if (currentPresetMin == fMin) currentPresetMin = -1;
                        XposedBridge.log("DNDCustom: preset deleted " + fMin);
                    }
                    refreshList(fTile);
                } catch (Throwable t) {
                    XposedBridge.log("DNDCustom: delete icon click err " + t);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: wrapCheckWithDelete err " + t);
        }
    }

    /** 删除图标自绘视图：红色圆形背景 + 白色叉线（参考仓库 DeleteIconView） */
    private static class DeleteIconView extends View {
        private final Paint circlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint crossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DeleteIconView(Context c) {
            super(c);
            circlePaint.setColor(0xFFE53935);
            crossPaint.setColor(0xFFFFFFFF);
            crossPaint.setStrokeWidth(Math.max(1.5f, c.getResources().getDisplayMetrics().density * 2f));
            crossPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(getWidth(), getHeight()) / 2f - 1f;
            if (r <= 0) return;
            canvas.drawCircle(cx, cy, r, circlePaint);
            float len = r * 0.55f;
            canvas.drawLine(cx - len, cy - len, cx + len, cy + len, crossPaint);
            canvas.drawLine(cx - len, cy + len, cx + len, cy - len, crossPaint);
        }
    }

    /**
     * 删除态红叉 Drawable：直接替换 RadioButton 的 buttonDrawable，不改行结构。
     * 与 DeleteIconView 视觉一致（红底白叉），但作为 drawable 原地替换圆点，
     * 从而彻底避免"包装/拆装父容器"带来的 RecyclerView 测量异常。
     */
    private static class RedCrossDrawable extends Drawable {
        private final Paint circlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint crossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;
        private int alpha = 255;

        RedCrossDrawable(Context c, int size) {
            this.size = size;
            circlePaint.setColor(0xFFE53935);
            crossPaint.setColor(0xFFFFFFFF);
            crossPaint.setStrokeWidth(Math.max(1.5f, c.getResources().getDisplayMetrics().density * 2f));
            crossPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            circlePaint.setAlpha(alpha);
            crossPaint.setAlpha(alpha);
            float cx = b.exactCenterX(), cy = b.exactCenterY();
            float r = Math.min(b.width(), b.height()) / 2f - 1f;
            if (r <= 0) return;
            canvas.drawCircle(cx, cy, r, circlePaint);
            float len = r * 0.55f;
            canvas.drawLine(cx - len, cy - len, cx + len, cy + len, crossPaint);
            canvas.drawLine(cx - len, cy + len, cx + len, cy - len, crossPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            this.alpha = alpha;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            circlePaint.setColorFilter(colorFilter);
            crossPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }

        @Override
        public int getIntrinsicWidth() {
            return size;
        }

        @Override
        public int getIntrinsicHeight() {
            return size;
        }
    }

    // ---------- 新架构（RecyclerView）行级长按删除 + 选中索引迁移 ----------

    /**
     * 进入删除态（新架构）：把目标行 RadioButton 的圆点临时换成红叉，不改行结构、不通知 Adapter。
     * 长按发生在手势期间，任何全量重绑都会打断按压态，视觉上是白底在行间闪；
     * 任何"包装/拆装父容器"的结构改动都会让滚动后回收复用异常（关再开面板一片空白）。
     */
    private static void enterDeleteModeNewArch(int minutes, RadioButton check) {
        if (pendingDeleteMinutes == minutes && sDeleteCheck == check) return;
        // 长按新行前，先把上一行的红叉还原回圆点（此刻列表 VISIBLE，setButtonDrawable 安全），
        // 保证同一时刻只有一行处于删除态，不会出现多条删除图标。
        restoreDeleteIconNow();
        pendingDeleteMinutes = minutes;
        sDeleteCheck = check;
        if (check != null) {
            try {
                Context cc = check.getContext();
                Drawable orig = check.getButtonDrawable();
                if (orig != null && !(orig instanceof RedCrossDrawable)) {
                    sOrigButtonDrawable = orig;
                }
                int size = 0;
                if (orig != null) {
                    Rect b = orig.getBounds();
                    if (b != null && b.width() > 8 && b.width() < 96) {
                        size = b.width() - dp(cc, 2);
                    } else if (orig.getIntrinsicWidth() > 8 && orig.getIntrinsicWidth() < 96) {
                        size = orig.getIntrinsicWidth() - dp(cc, 2);
                    }
                }
                if (size <= 0) size = dp(cc, 24);
                check.setButtonDrawable(new RedCrossDrawable(cc, size));
            } catch (Throwable ignored) {
            }
        }
        XposedBridge.log("DNDCustom: enter delete mode " + minutes + "min");
    }

    /** 退出删除态（新架构）：还原圆点，不动 Adapter */
    private static void exitDeleteModeNewArch() {
        pendingDeleteMinutes = -1;
        hideDeleteIconDirect();
    }

    /** 是否为默认档位（1/2/5/8 小时），仅用于提示与占位，不再限制删除 */
    private static boolean isDefaultPresetMinutes(int minutes) {
        for (int m : DEFAULT_PRESET_MINUTES) {
            if (m == minutes) return true;
        }
        return false;
    }

    /**
     * 长按档位行 -> 面板内嵌确认层（取消 / 删除）。
     * 与点击「自定义时长…」完全同一套通道：在 QS 面板自己的内容容器里铺一层透明覆盖层，
     * 背景就是 ColorOS 面板本体的材质，不用任何自绘浮窗，因此和滚轮选择器的观感一致。
     */
    private static void showDeleteConfirm(final Object tile, final Context ctx, final int minutes,
                                          final View rowView) {
        if (ctx == null || tile == null || rowView == null) return;
        try {
            removeInlineWheel();
            View lv = (View) rowView.getParent();
            View rootV = lv != null ? (View) lv.getParent() : null;
            if (!(rootV instanceof ViewGroup)) return;
            final ViewGroup root = (ViewGroup) rootV;
            lastDetailRoot = root;
            lastListView = lv;
            if (lastListView != null) lastListView.setVisibility(View.GONE);

            LinearLayout overlay = new LinearLayout(ctx);
            overlay.setTag(WHEEL_OVERLAY_TAG);
            overlay.setOrientation(LinearLayout.VERTICAL);
            overlay.setGravity(Gravity.CENTER_HORIZONTAL);
            overlay.setBackgroundColor(Color.TRANSPARENT);
            int pad = dp(ctx, 22);
            overlay.setPadding(pad, 0, pad, 0);

            // 三段等权留白：标题组 / 说明 / 按钮行在面板内容区里竖向均分，不留单侧大空档
            overlay.addView(new View(ctx), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            // 标题组：大号「删除档位」在左、放大的警示徽标在右，标题占徽标左上方
            LinearLayout headRow = new LinearLayout(ctx);
            headRow.setOrientation(LinearLayout.HORIZONTAL);
            headRow.setGravity(Gravity.CENTER);
            TextView title = new TextView(ctx);
            title.setText("删除档位");
            title.setTextColor(0xFFFFFFFF);
            title.setTextSize(22);
            title.setTypeface(title.getTypeface(), Typeface.BOLD);
            title.setGravity(Gravity.CENTER_VERTICAL);
            TextView badge = new TextView(ctx);
            badge.setText("!");
            badge.setTextColor(0xFFE5484D);
            badge.setTextSize(26);
            badge.setTypeface(badge.getTypeface(), Typeface.BOLD);
            badge.setGravity(Gravity.CENTER);
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setShape(GradientDrawable.OVAL);
            badgeBg.setColor(0x24E5484D);
            badge.setBackground(badgeBg);
            headRow.addView(title, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(ctx, 54), dp(ctx, 54));
            badgeLp.leftMargin = dp(ctx, 12);
            badgeLp.topMargin = dp(ctx, 8);
            headRow.addView(badge, badgeLp);
            overlay.addView(headRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            overlay.addView(new View(ctx), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            TextView msg = new TextView(ctx);
            msg.setText("删除「" + formatPreset(minutes) + "」？");
            msg.setTextColor(0x99FFFFFF);
            msg.setTextSize(14);
            msg.setGravity(Gravity.CENTER);
            overlay.addView(msg, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            overlay.addView(new View(ctx), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            LinearLayout btnRow = new LinearLayout(ctx);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.CENTER);
            int gap = dp(ctx, 12);

            TextView cancel = panelButton(ctx, "取消", 0x2EFFFFFF);
            cancel.setTextSize(14);
            cancel.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    removeInlineWheel();
                }
            });
            TextView del = panelButton(ctx, "删除", 0xFFE5484D);
            del.setTextSize(14);
            del.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    // 先恢复列表可见，再改数组/notify：GONE 状态下改 itemCount 会留下坏布局
                    removeInlineWheel();
                    deleteDurationNewArch(tile, ctx, minutes);
                }
            });
            // 紧凑胶囊按钮：固定 118dp 宽，不再左右顶满面板；两枚等宽，视觉重量均衡
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(ctx, 118), dp(ctx, 40));
            blp.leftMargin = gap / 2;
            blp.rightMargin = gap / 2;
            btnRow.addView(cancel, blp);
            LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(dp(ctx, 118), dp(ctx, 40));
            blp2.leftMargin = gap / 2;
            blp2.rightMargin = gap / 2;
            btnRow.addView(del, blp2);

            overlay.addView(btnRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            overlay.addView(new View(ctx), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 3)));

            root.addView(overlay, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            XposedBridge.log("DNDCustom: delete confirm overlay " + minutes + "min");
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: showDeleteConfirm err " + t);
        }
    }

    /** 一键"恢复系统默认时间"：把 1/2/5/8 小时**加进**当前列表，已有档位原样保留 */
    private static void restoreSystemDefaults(Object tile) {
        try {
            Context c0 = tile != null
                    ? (Context) XposedHelpers.getObjectField(tile, "mContext") : null;
            if (c0 != null) {
                List<Integer> cur = new ArrayList<>(preciseEnabled(c0)
                        ? presetsList(c0) : systemPresetsList(c0));
                for (int m : DEFAULT_PRESET_MINUTES) {
                    if (!cur.contains(m)) cur.add(m);
                }
                Collections.sort(cur);
                if (preciseEnabled(c0)) savePresets(c0, cur);
                else saveSystemPresets(c0, cur);
            }
            synchronized (currentDurations) {
                currentDurations.clear();
                currentDurations.addAll(Arrays.asList(1, 2, 5, 8));
            }
        } catch (Throwable ignored) {
        }
        if (tile != null) {
            // 选中下标越界（原下标指向已不存在的档位）时归零，避免圆点停在不存在的行
            try {
                Context c = (Context) XposedHelpers.getObjectField(tile, "mContext");
                int sel = Settings.Secure.getInt(c.getContentResolver(),
                        "zen_mode_duration_selected", 0);
                int size = sortedAllMinutes(c).size();
                if (sel > size) {
                    Object sui = XposedHelpers.getObjectField(tile, "mSelectedUserInteractor");
                    int userId = (Integer) XposedHelpers.callMethod(sui, "getSelectedUserId");
                    XposedHelpers.callStaticMethod(Settings.Secure.class, "putIntForUser",
                            c.getContentResolver(), "zen_mode_duration_selected", 0, userId);
                }
            } catch (Throwable ignored) {
            }
            sPickedMinutes = -1;
            applyDurationsNewArch(tile);
            refreshList(tile);
        }
        XposedBridge.log("DNDCustom: restore defaults, list="
                + (tile != null ? sortedAllMinutes((Context) XposedHelpers.getObjectField(tile, "mContext"))
                : "[]"));
    }

    /**
     * 就地刷新档位圆点：遍历 RecyclerView 当前可见子项，按 adapter position 设置选中态。
     * 不触达 Adapter，不会重绑/重建任何行，因此不会打断按压态，也不会产生闪动。
     *
     * @param sel 与系统一致的选中下标（列表位置 - 1，0 = 保持开启/无档位）
     */
    private static void updateChecksInPlace(int sel) {
        View list = sDndList;
        if (!(list instanceof ViewGroup)) return;
        ViewGroup g = (ViewGroup) list;
        for (int i = 0; i < g.getChildCount(); i++) {
            View child = g.getChildAt(i);
            try {
                Object vh = XposedHelpers.callMethod(g, "getChildViewHolder", child);
                if (vh == null) continue;
                int pos = (Integer) XposedHelpers.callMethod(vh, "getAdapterPosition");
                if (pos < 0) continue;
                Object c = XposedHelpers.getObjectField(vh, "mCheckedTextView");
                if (c instanceof RadioButton) {
                    ((RadioButton) c).setChecked(pos - 1 == sel);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 极轻的按压反馈：按住时整行压暗一点，抬手立刻恢复。
     * 不含任何会跟随视图（被 RecyclerView 复用到别的下标）继续绘制的动画。
     */
    private static final View.OnTouchListener ROW_PRESS_DIM = new View.OnTouchListener() {
        @Override
        public boolean onTouch(View v, MotionEvent e) {
            try {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.setAlpha(0.85f);
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setAlpha(1f);
                        break;
                    default:
                        break;
                }
            } catch (Throwable ignored) {
            }
            return false;
        }
    };

    /** 把列表里所有可见行的透明度复原（按压反馈用完即清，避免残留发灰）。 */
    private static void resetRowAlpha() {
        try {
            View list = sDndList;
            if (!(list instanceof ViewGroup)) return;
            ViewGroup g = (ViewGroup) list;
            for (int i = 0; i < g.getChildCount(); i++) {
                View row = g.getChildAt(i);
                if (row.getAlpha() != 1f) row.setAlpha(1f);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 把当前删除态记账清空（幂等），不在此时恢复 drawable。
     * zen 关闭瞬间列表处于 VISIBLE→GONE 过渡，此刻 setButtonDrawable 会打断
     * RecyclerView 布局导致面板空白；红叉圆点的还原交给下一次 bind（正常渲染时刻）。
     */
    private static void hideDeleteIconDirect() {
        sDeleteCheck = null;
    }

    /**
     * 立即把当前删除态行的红叉还原回系统圆点（仅列表 VISIBLE 的稳定时刻调用：
     * 长按换行、点行执行操作等）。关闭免打扰走 bind 还原，不经过这里。
     */
    private static void restoreDeleteIconNow() {
        RadioButton rb = sDeleteCheck;
        Drawable orig = sOrigButtonDrawable;
        if (rb != null && orig != null) {
            try {
                rb.setButtonDrawable(orig);
            } catch (Throwable ignored) {
            }
        }
        sDeleteCheck = null;
    }

    /**
     * 新架构：让模块记账与真实免打扰状态对齐（与原生的"关闭再打开"表现一致）。
     *
     * 原生规则：档位圆点只在「手动倒计时生效」时才有意义。
     * - zen 关闭                      -> 无选中
     * - zen 由自动规则（如睡眠 00:00-08:00）拉起 -> manualRule.state=FALSE，仍是"无选中"
     * - 手动"保持开启"                -> manualRule.state=TRUE 且无倒计时 -> 无档位选中
     * 系统在这三种情况下都不会自己清 zen_mode_duration_selected，扩展数组又把索引
     * 对到用户预设行上，于是会出现"显示规则免打扰、圆点还在 22 小时 30 分钟"的错位。
     * 这里按 manualRule 真实状态清账，并写回 selected=0，交回系统原生渲染。
     */
    private static void syncPickWithRealityNewArch(Object tile) {
        try {
            // 刚点完档位：setZen 还在异步落地，此时不校准
            if (System.currentTimeMillis() - sPickAtMs < 1500L) return;
            Context c = (Context) XposedHelpers.getObjectField(tile, "mContext");
            int zen = android.provider.Settings.Global.getInt(c.getContentResolver(), "zen_mode", 0);
            boolean manualCountdown = false;
            if (zen != 0) {
                Object ctrl = XposedHelpers.getObjectField(tile, "mController");
                Object cfg = XposedHelpers.callMethod(ctrl, "getConfig");
                if (cfg != null) {
                    // 不用 manualRule.state（不同版本字段名不一，17 上取不到）：
                    // 只有"手动规则 + 可解析出且未过期的倒计时"才算选中了档位。
                    // 保持开启（conditionId 为空）与自动规则（如睡眠）都解析不到结束时间，按未选中处理。
                    long end = countdownEndMillis(cfg);
                    manualCountdown = end > System.currentTimeMillis();
                    if (manualCountdown) {
                        // 倒计时在跑：把"选中"对齐到与剩余时长匹配的档位。
                        // 匹配不到（预设刚被删掉、或时长被别的地方改过）就按未选中处理，
                        // 否则圆点会停在某个其实并不对应的档位上。
                        long remain = (long) Math.ceil((end - System.currentTimeMillis()) / 60000.0);
                        List<Integer> all = sortedAllMinutes(c);
                        int match = -1;
                        for (int i = 0; i < all.size(); i++) {
                            if (Math.abs(all.get(i) - remain) <= 1) {
                                match = i;
                                break;
                            }
                        }
                        if (match >= 0) {
                            sPickedMinutes = all.get(match);
                            int want = match + 1;
                            int selNow = 0;
                            try {
                                selNow = Settings.Secure.getInt(c.getContentResolver(),
                                        "zen_mode_duration_selected", 0);
                            } catch (Throwable ignored) {
                            }
                            if (selNow != want) {
                                // 只改记账，不在这里 notify：本方法跑在 handleUpdateState 里，
                                // 在这里触发重绑会把正在进行的这次状态刷新打断，副标题会丢。
                                writeSelectedIndex(c, tile, all.get(match));
                            }
                            return;
                        }
                        manualCountdown = false;
                    }
                }
            }
            if (manualCountdown) return;
            int sel = 0;
            try {
                sel = Settings.Secure.getInt(c.getContentResolver(), "zen_mode_duration_selected", 0);
            } catch (Throwable ignored) {
            }
            if (sPickedMinutes == -1 && pendingDeleteMinutes == -1 && sel == 0) return;
            sPickedMinutes = -1;
            exitDeleteModeNewArch();
            // ★ 滚动位置不在这里归零：zen 关闭瞬间列表处于 VISIBLE→GONE 过渡，
            // 此时对 mDndList 调 scrollToPosition(0) 会打断 RecyclerView 布局，
            // 正是"滚动到底再回顶 + 关闭 + 点外 + 再呼面板一片空白"的根因（已二分锁定）。
            // 空态面板内容宿主（cDV 返回的 res）由系统在展开时自行挂载，无需模块归零。
            if (sel != 0) {
                try {
                    Object sui = XposedHelpers.getObjectField(tile, "mSelectedUserInteractor");
                    int userId = (Integer) XposedHelpers.callMethod(sui, "getSelectedUserId");
                    XposedHelpers.callStaticMethod(Settings.Secure.class, "putIntForUser",
                            c.getContentResolver(), "zen_mode_duration_selected", 0, userId);
                } catch (Throwable it) {
                    XposedBridge.log("DNDCustom: clear selected err " + it);
                }
            }
            XposedBridge.log("DNDCustom: zen=" + zen + " no manual countdown -> clear picked/delete"
                    + " (selected " + sel + " -> 0)");
            // 面板若正开着，且列表此刻可见（zen 开启态）才重绘。
            // 这里绝不能盲目多次 notify：zen 关闭时列表已 GONE，对隐藏列表连续
            // notifyDataSetChanged 会把 SystemUI 的面板内容高度算成 0，
            // 之后从控制中心再点磁贴呼出的面板就是"一片空白只剩余化背景"。
            // 状态本身已经通过写 selected=0 + 图标 GONE 收干净，可见列表会自然重绑。
            final Object fTile = tile;
            Handler h = new Handler(Looper.getMainLooper());
            h.post(() -> {
                try {
                    View lv = sDndList;
                    if (lv != null && lv.isShown()) refreshList(fTile);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: syncPickWithRealityNewArch err " + t);
        }
    }

    /**
     * 删除一个档位，并把 zen_mode_duration_selected 迁移到删除后的新下标。
     *
     * 下标语义：0 = 保持开启（手动），1..N = 第 N 个时长档（按升序列表）。
     * 迁移规则：删的位置在选中项之前 → 减一；删的就是选中项 → 归零；
     * 删的位置在选中项之后 → 不变。
     */
    private static void deleteDurationNewArch(Object tile, Context ctx, int minutes) {
        try {
            List<Integer> before = sortedAllMinutes(ctx);
            int d = before.indexOf(minutes);
            if (d < 0) return;
            // 删掉的正是当前记得的选中项：清记账，避免圆点在后续行上"顺移"
            boolean deletingPicked = (minutes == sPickedMinutes);
            if (deletingPicked) sPickedMinutes = -1;
            int sel = 0;
            try {
                sel = Settings.Secure.getInt(ctx.getContentResolver(), "zen_mode_duration_selected", 0);
            } catch (Throwable ignored) {
            }
            int newSel = sel;
            if (deletingPicked) {
                // 删的就是正在跑的那个时长：没有合适的邻居可"继承"，直接回到无档位选中，
                // 否则界面会显示另一个档位已选中、而倒计时其实还是被删掉的那个时长。
                newSel = 0;
            } else if (sel > 0) {
                if (sel == d + 1) newSel = 0;
                else if (sel > d + 1) newSel = sel - 1;
            }
            // 两套数据各删各的：系统模式删 system_presets，精细模式删 custom_presets
            if (preciseEnabled(ctx)) {
                List<Integer> presets = presetsList(ctx);
                presets.remove(Integer.valueOf(minutes));
                savePresets(ctx, presets);
            } else {
                List<Integer> sys = systemPresetsList(ctx);
                sys.remove(Integer.valueOf(minutes));
                saveSystemPresets(ctx, sys);
            }
            if (newSel != sel) {
                try {
                    Object sui = XposedHelpers.getObjectField(tile, "mSelectedUserInteractor");
                    int userId = (Integer) XposedHelpers.callMethod(sui, "getSelectedUserId");
                    XposedHelpers.callStaticMethod(Settings.Secure.class, "putIntForUser",
                            ctx.getContentResolver(), "zen_mode_duration_selected", newSel, userId);
                } catch (Throwable t) {
                    XposedBridge.log("DNDCustom: migrate selected err " + t);
                }
            }
            applyDurationsNewArch(tile);
            XposedBridge.log("DNDCustom: deleted " + minutes + "min, selected " + sel + " -> " + newSel
                    + ", list=" + sortedAllMinutes(ctx));
            try {
                Object adm = XposedHelpers.getObjectField(tile, "mAdapter");
                if (adm != null) XposedHelpers.callMethod(adm, "notifyDataSetChanged");
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: deleteDurationNewArch err " + t);
        }
    }

    // ---------- 改进3：滚轮选择器（小时 + 分钟，磁贴面板深色风格） ----------

    /**
     * 打开模块时段管理界面（DndManagerActivity），并请求聚焦"新增预设时长"滚轮。
     * 与磁贴长按共用 mActivityStarter 通道；extra dnd_show_preset_wheel 让管理界面
     * 打开后直接展示新增滚轮，实现"自定义时长…"入口融入管理面板。
     */
    /**
     * 在 SystemUI 进程注册"预设写入代理"广播接收器（幂等）。
     * 管理面板（com.dnd.custom 独立进程）写 Settings.Global 无权限，由本接收器代写。
     */
    private static void ensureProxyReceiver(final Context ctx) {
        if (proxyReceiverReady || ctx == null) return;
        proxyReceiverReady = true;
        try {
            BroadcastReceiver r = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent it) {
                    String op = it.getStringExtra(EXTRA_OP);
                    try {
                        if (OP_PRECISE.equals(op)) {
                            Settings.Global.putInt(c.getContentResolver(), KEY_PRECISE,
                                    it.getBooleanExtra(EXTRA_PRECISE, true) ? 1 : 0);
                            sPreciseAt = 0L; // 让精确开关缓存立即失效
                            android.util.Log.i("DNDCustom", "proxy precise -> "
                                    + it.getBooleanExtra(EXTRA_PRECISE, true));
                        } else if (OP_RESTORE.equals(op)) {
                            Object t = lastTile;
                            if (t != null) restoreSystemDefaults(t);
                            android.util.Log.i("DNDCustom", "proxy restore system defaults");
                        } else if (OP_SYSTEM_PRESETS.equals(op)) {
                            String val = it.getStringExtra(EXTRA_PRESETS);
                            if (val != null) {
                                Settings.Global.putString(c.getContentResolver(), KEY_SYSTEM_PRESETS, val);
                                android.util.Log.i("DNDCustom", "proxy system presets: " + val);
                            }
                        } else {
                            String val = it.getStringExtra(EXTRA_PRESETS);
                            if (val != null) {
                                Settings.Global.putString(c.getContentResolver(), KEY_PRESETS, val);
                                android.util.Log.i("DNDCustom", "proxy custom presets: " + val);
                            }
                        }
                    } catch (Throwable t) {
                        android.util.Log.e("DNDCustom", "proxy write err " + t);
                    }
                    // 写完后立刻把磁贴面板列表与应用侧对齐（面板开着时能实时看到变化）
                    Object t = lastTile;
                    if (t != null) {
                        try {
                            applyDurationsNewArch(t);
                            refreshList(t);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            };
            // 管理面板进程 uid 与本进程不同，必须导出；写入值仅含数字与逗号，风险可控
            ctx.registerReceiver(r, new IntentFilter(ACTION_PROXY_SAVE), Context.RECEIVER_EXPORTED);
            android.util.Log.i("DNDCustom", "proxy receiver registered");
        } catch (Throwable t) {
            proxyReceiverReady = false;
            android.util.Log.e("DNDCustom", "proxy reg err " + t);
        }
    }

    private static void openDndManager(Object tile, Context ctx) {
        try {
            ensureProxyReceiver(ctx);
            Intent intent = new Intent();
            intent.setClassName("com.dnd.coloros17", "com.dnd.coloros17" + ".DndManagerActivity");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra("dnd_show_preset_wheel", true);
            Object starter = XposedHelpers.getObjectField(tile, "mActivityStarter");
            XposedHelpers.callMethod(starter, "postStartActivityDismissingKeyguard", intent, 0);
            XposedBridge.log("DNDCustom: custom row -> manager (show preset wheel)");
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: open manager err " + t);
        }
    }

    /**
     * 点击"自定义时长…"后，在磁贴一级 detail 面板容器内覆盖滚轮选择器（融合面板，
     * 不跳转管理界面）。背景透明，面板自身背景透过；确认后保存预设并刷新列表。
     */
    private static void showInlineWheel(final Object tile, final Context ctx, final View rowView) {
        try {
            // 先清理上一次可能残留的覆盖层并恢复列表可见性（幂等），
            // 否则第二次打开滚轮时新覆盖层会加在已 GONE 的列表下方，整块不可见
            removeInlineWheel();
            // 从点击行视图向上定位面板容器：行父（ListView/RecyclerView）的父即面板内容容器，
            // 覆盖层只盖列表区域，面板标题/背景保持可见，实现"融合"
            View lv = rowView != null ? (View) rowView.getParent() : null;
            View rootV = lv != null ? (View) lv.getParent() : null;
            if (!(rootV instanceof ViewGroup)) {
                XposedBridge.log("DNDCustom: inline wheel root miss lv=" + lv + " root=" + rootV);
                return;
            }
            final ViewGroup root = (ViewGroup) rootV;
            lastDetailRoot = root;
            inlineWheelActive = true;
            StringBuilder chain = new StringBuilder("inline root class=").append(root.getClass().getName());
            View walk = root;
            for (int d = 0; d < 5 && walk != null; d++) {
                View p = (View) walk.getParent();
                if (p == null) break;
                chain.append(" > ").append(p.getClass().getName());
                walk = p;
            }
            XposedBridge.log("DNDCustom: " + chain);
            // 列表容器临时隐藏：在 LinearLayout 中让出空间，滚轮覆盖层才能占满面板内容区
            lastListView = lv;
            if (lastListView != null) lastListView.setVisibility(View.GONE);
            View old = root.findViewWithTag(WHEEL_OVERLAY_TAG);
            if (old != null) root.removeView(old);

            LinearLayout overlay = new LinearLayout(ctx);
            overlay.setTag(WHEEL_OVERLAY_TAG);
            overlay.setOrientation(LinearLayout.VERTICAL);
            overlay.setGravity(Gravity.CENTER_HORIZONTAL);
            overlay.setBackgroundColor(Color.TRANSPARENT);
            int pad = dp(ctx, 22);
            overlay.setPadding(pad, 0, pad, 0);

            // 内容顶部对齐紧凑布局（不设弹性占位）：固定内容总高 650px 远小于
            // 容器 921px，确认/取消按钮保持完整高度（此前弹性占位导致内容溢出、
            // 按钮被 LinearLayout 压缩到 2~37px）
            TextView title = new TextView(ctx);
            title.setText("新增预设时长");
            title.setTextColor(0xFFFFFFFF);
            title.setTextSize(17);
            title.setTypeface(title.getTypeface(), Typeface.BOLD);
            title.setGravity(Gravity.CENTER);
            // 标题贴近面板内容区顶部，标题/滚轮/按钮之间的空隙由等权弹性段均分
            overlay.addView(new View(ctx), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 4)));
            overlay.addView(title, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            overlay.addView(new View(ctx), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            // 自绘滚轮（与系统 OPlus 滚轮一致；标题与滚轮之间不再放分割线，
            // 分割线仅由滚轮自身的选中行上下缘线体现，保持面板简洁）
            final RollerView hourRoller = new RollerView(ctx, 0, 23, 1);
            final RollerView minuteRoller = new RollerView(ctx, 0, 59, 30);
            LinearLayout pickerRow = new LinearLayout(ctx);
            pickerRow.setOrientation(LinearLayout.HORIZONTAL);
            pickerRow.setGravity(Gravity.CENTER_VERTICAL);
            // 滚轮行固定高度 110dp：行距（rowH=h/3）从 105px 增大到 128px，
            // 数字行距更宽松；下方确认/取消按钮保持完整高度（提示行压缩留出余量）
            pickerRow.addView(hourRoller, new LinearLayout.LayoutParams(0, dp(ctx, 110), 1f));
            pickerRow.addView(minuteRoller, new LinearLayout.LayoutParams(0, dp(ctx, 110), 1f));
            overlay.addView(pickerRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 110)));

            // 查重/上限/0 时长提示行：固定高度 + INVISIBLE 占位，
            // 提示出现时布局总高不变，确认/取消按钮不会被挤出容器（此前 WRAP_CONTENT+GONE 会把按钮挤掉一半）
            final TextView summary = new TextView(ctx);
            summary.setGravity(Gravity.CENTER);
            summary.setTextColor(0xFFF87171);
            summary.setTextSize(12);
            summary.setVisibility(View.INVISIBLE);
            overlay.addView(summary, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 18)));

            // 滚轮与按钮之间不再放分割线（由滚轮自身选中线体现，保持面板简洁）
            LinearLayout btnRow = new LinearLayout(ctx);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.CENTER);
            btnRow.setPadding(0, dp(ctx, 6), 0, 0);
            // 按钮行固定高度 46dp：避免被容器压缩（此前 WRAP_CONTENT 在内容溢出时按钮被压到 2px）
            int m = dp(ctx, 8);
            btnRow.setMinimumHeight(dp(ctx, 46));

            final TextView confirm = panelButton(ctx, "添加", 0xFF3370FF);
            // 实时校验：与应用内"新增档位"一致 —— 重复/为 0/超上限时按钮置灰并提示
            final Runnable validate = new Runnable() {
                @Override
                public void run() {
                    int minutes = hourRoller.getValue() * 60 + minuteRoller.getValue();
                    String err = null;
                    if (minutes <= 0) {
                        err = "时长不能为 0";
                    } else if (presetsList(ctx).contains(minutes)) {
                        err = "该时长已存在";
                    } else if (presetsList(ctx).size() >= presetMax(ctx)) {
                        err = "档位数量已到上限（" + presetMax(ctx) + "）";
                    }
                    setPanelButtonEnabled(confirm, err == null);
                    if (err != null) {
                        summary.setText(err);
                        summary.setVisibility(View.VISIBLE);
                        summary.setAlpha(1f);
                    } else {
                        summary.setVisibility(View.INVISIBLE);
                    }
                }
            };
            hourRoller.onChanged = validate;
            minuteRoller.onChanged = validate;
            validate.run();

            confirm.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    try {
                        int minutes = hourRoller.getValue() * 60 + minuteRoller.getValue();
                        if (minutes <= 0) {
                            popSummary(summary, "时长不能为 0");
                            return;
                        }
                        List<Integer> presets = presetsList(ctx);
                        if (presets.contains(minutes)) {
                            popSummary(summary, "该时长已存在");
                            return;
                        }
                        if (presets.size() >= presetMax(ctx)) {
                            popSummary(summary, "档位数量已到上限（" + presetMax(ctx) + "）");
                            return;
                        }
                        presets.add(minutes);
                        Collections.sort(presets);
                        savePresets(ctx, presets);
                        currentPresetMin = minutes;
                        sPickedMinutes = minutes;
                        sPickAtMs = System.currentTimeMillis();
                        XposedBridge.log("DNDCustom: inline wheel confirm -> " + minutes + "min");
                        // 顺序很重要：先收起覆盖层并恢复列表可见，再重建档位数组。
                        // 若在列表 GONE 状态下改 itemCount，RecyclerView 会留下错误布局状态，
                        // 表现为滚不动、新行延迟出现、下次打开面板整块空白。
                        removeInlineWheel();
                        applyDurationsNewArch(tile);
                        applyCountdown(tile, minutes);
                        // 记账要连系统键一起写：否则 zen_mode_duration_selected 还停在上一次的
                        // 下标上，之后删除这个档位时会按旧下标做迁移，圆点会落到错的档位。
                        writeSelectedIndex(ctx, tile, minutes);
                    } catch (Throwable t) {
                        XposedBridge.log("DNDCustom: inline wheel confirm err " + t);
                    } finally {
                        // 无论成功失败都收拾干净，避免覆盖层残留挡住列表
                        removeInlineWheel();
                    }
                }
            });
            TextView cancel = panelButton(ctx, "取消", 0x33FFFFFF);
            cancel.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    try {
                        removeInlineWheel();
                    } catch (Throwable ignored) {
                    }
                }
            });
            btnRow.addView(confirm, new LinearLayout.LayoutParams(0, dp(ctx, 40), 1f));
            ((LinearLayout.LayoutParams) confirm.getLayoutParams()).setMargins(0, 0, m, 0);
            btnRow.addView(cancel, new LinearLayout.LayoutParams(0, dp(ctx, 40), 1f));
            ((LinearLayout.LayoutParams) cancel.getLayoutParams()).setMargins(m, 0, 0, 0);
            // 滚轮与按钮之间、按钮下方各一份等权弹性空白，与标题后那段同权；
            // summary 占位(18dp)与按钮行 padding(6dp)会把这段视觉间距撑大，用负 margin 抵消，
            // 保证“标题↔滚轮”与“滚轮↔按钮”看起来等距
            LinearLayout.LayoutParams gap2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            gap2.topMargin = -dp(ctx, 24);
            overlay.addView(new View(ctx), gap2);
            overlay.addView(btnRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            // 按钮下方只留一小段固定空白，量级与标题上方（内容区顶到标题）一致；
            // 余下空间全部让给上面两段等权间距，按钮因此下移、不再悬在半空
            overlay.addView(new View(ctx), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 3)));

            root.addView(overlay, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            XposedBridge.log("DNDCustom: inline wheel shown");
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: showInlineWheel err " + t);
        }
    }

    private static void removeInlineWheel() {
        try {
            inlineWheelActive = false;
            if (lastDetailRoot != null) {
                View old = lastDetailRoot.findViewWithTag(WHEEL_OVERLAY_TAG);
                while (old != null) {
                    lastDetailRoot.removeView(old);
                    old = lastDetailRoot.findViewWithTag(WHEEL_OVERLAY_TAG);
                }
            }
            // 恢复时长列表可见，并强制重新布局（GONE -> VISIBLE 后不 requestLayout
            // 会留下错误的滚动/测量状态，导致列表滚不回顶部）
            if (lastListView != null) {
                lastListView.setVisibility(View.VISIBLE);
                lastListView.requestLayout();
                lastListView.invalidate();
                lastListView = null;
            }
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: removeInlineWheel err " + t);
        }
    }

    /**
     * 查重/上限/0 时长提示弹出：淡入 + 轻微上移（180ms）。
     * 提示行本身是固定高度 INVISIBLE 占位，动画只作用于自身的 alpha/translation，
     * 不改变布局，确认/取消按钮始终完整、不被挤压。
     */
    private static void popSummary(TextView v, String text) {
        try {
            v.setText(text);
            v.setVisibility(View.VISIBLE);
            v.setAlpha(0f);
            v.setTranslationY(dp(v.getContext(), 4));
            v.animate().alpha(1f).translationY(0f).setDuration(180).start();
        } catch (Throwable ignored) {
        }
    }

    private static void showDurationDialog(final Object tile, final Context ctx, final android.os.IBinder winToken) {
        XposedBridge.log("DNDCustom: showDurationDialog entered (wheel)");
        try {
            // 深色半透明圆角内容卡片（视觉对齐磁贴 QS 面板：半透明深色 + 圆角 + 细分割线）
            LinearLayout content = new LinearLayout(ctx);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setGravity(Gravity.CENTER_HORIZONTAL);
            int pad = dp(ctx, 22);
            content.setPadding(pad, dp(ctx, 16), pad, dp(ctx, 14));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF223262E);
            bg.setCornerRadius(dp(ctx, 24));
            content.setBackground(bg);

            TextView title = new TextView(ctx);
            title.setText("新增预设时长");
            title.setTextColor(0xFFFFFFFF);
            title.setTextSize(17);
            title.setTypeface(title.getTypeface(), Typeface.BOLD);
            title.setGravity(Gravity.CENTER);
            content.addView(title, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 标题与滚轮之间细分割线（完全复刻档位面板分割线：不透明深灰 1dp）
            View div1 = new View(ctx);
            div1.setBackgroundColor(0xFF3A3A3F);
            LinearLayout.LayoutParams divLp1 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1));
            divLp1.topMargin = dp(ctx, 12);
            divLp1.bottomMargin = dp(ctx, 10);
            content.addView(div1, divLp1);

            // 时间滚轮：左侧 00-23 小时，右侧 00-59 分钟——自绘 RollerView（与系统
            // OPlus 滚轮一致：选中行 32sp 白粗、上下 25% 白细线夹住、循环滚动、平滑渐变）
            final RollerView hourRoller = new RollerView(ctx, 0, 23, 1);
            final RollerView minuteRoller = new RollerView(ctx, 0, 59, 30);

            LinearLayout pickerRow = new LinearLayout(ctx);
            pickerRow.setOrientation(LinearLayout.HORIZONTAL);
            pickerRow.setGravity(Gravity.CENTER_VERTICAL);
            pickerRow.addView(hourRoller, new LinearLayout.LayoutParams(0, dp(ctx, 132), 1f));
            pickerRow.addView(minuteRoller, new LinearLayout.LayoutParams(0, dp(ctx, 132), 1f));
            content.addView(pickerRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 查重/上限/0 时长提示行（默认隐藏；校验失败时红字显示，面板不关闭）
            final TextView summary = new TextView(ctx);
            summary.setGravity(Gravity.CENTER);
            summary.setTextColor(0xFFF87171);
            summary.setTextSize(12);
            summary.setVisibility(View.GONE);
            content.addView(summary, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 滚轮与按钮之间细分割线（完全复刻档位面板分割线：不透明深灰 1dp）
            View div2 = new View(ctx);
            div2.setBackgroundColor(0xFF3A3A3F);
            LinearLayout.LayoutParams divLp2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1));
            divLp2.topMargin = dp(ctx, 8);
            content.addView(div2, divLp2);

            // 按钮行
            LinearLayout btnRow = new LinearLayout(ctx);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.CENTER);
            btnRow.setPadding(0, dp(ctx, 8), 0, 0);
            int m = dp(ctx, 8);

            // Dialog 先创建（供确认/取消按钮引用），最后统一 show
            final AlertDialog dlg = new AlertDialog.Builder(ctx).create();
            dlg.setView(content, 0, 0, 0, 0);
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            // 第三轮改动⑥：面板宽度与磁贴 QS 面板一致（屏宽 - 左右各 24dp 边距），避免过窄突兀
            int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
            dlg.getWindow().setLayout(screenW - dp(ctx, 48), ViewGroup.LayoutParams.WRAP_CONTENT);
            attachToken(dlg, winToken);
            setOverlay(dlg);

            TextView confirm = panelButton(ctx, "确认", 0xFF3370FF);
            confirm.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    try {
                        int minutes = hourRoller.getValue() * 60 + minuteRoller.getValue();
                        if (minutes <= 0) {
                            summary.setText("时长不能为 0");
                            summary.setVisibility(View.VISIBLE);
                            return;
                        }
                        // 与已有选项查重：系统档位（小时单位转分钟比较）+ 用户预设
                        // （第三轮改动④：系统档位纳入查重；单位必须转分钟，原实现用 contains(分钟) 失效）
                        ensureDurations();
                        boolean sysDup = false;
                        synchronized (currentDurations) {
                            for (Integer h : currentDurations) {
                                if (h * 60 == minutes) {
                                    sysDup = true;
                                    break;
                                }
                            }
                        }
                        if (sysDup) {
                            summary.setText("该时长已存在预设（" + formatPreset(minutes) + "）");
                            summary.setVisibility(View.VISIBLE);
                            return;
                        }
                        List<Integer> presets = presetsList(ctx);
                        if (presets.contains(minutes)) {
                            summary.setText("该时长已存在预设（" + formatPreset(minutes) + "）");
                            summary.setVisibility(View.VISIBLE);
                            return;
                        }
                        // 数量上限（可配置 1~20，默认 10；系统档位一并计入）
                        if (presets.size() + currentDurations.size() >= presetMax(ctx)) {
                            summary.setText("自定义选项数量已到最大值（" + presetMax(ctx) + "）");
                            summary.setVisibility(View.VISIBLE);
                            return;
                        }
                        // 保存为预设档位（可复用、可删除）+ 直接应用
                        presets.add(minutes);
                        Collections.sort(presets);
                        savePresets(ctx, presets);
                        XposedBridge.log("DNDCustom: preset saved " + minutes);
                        currentPresetMin = minutes;
                        applyCountdown(tile, minutes);
                        refreshList(tile);
                        XposedBridge.log("DNDCustom: wheel confirm -> " + minutes + "min");
                        dlg.dismiss();
                    } catch (Throwable t) {
                        XposedBridge.log("DNDCustom: wheel confirm err " + t);
                    }
                }
            });
            TextView cancel = panelButton(ctx, "取消", 0x33FFFFFF);
            cancel.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    try {
                        dlg.dismiss();
                    } catch (Throwable ignored) {
                    }
                }
            });

            btnRow.addView(confirm, new LinearLayout.LayoutParams(0, dp(ctx, 44), 1f));
            ((LinearLayout.LayoutParams) confirm.getLayoutParams()).setMargins(0, 0, m, 0);
            btnRow.addView(cancel, new LinearLayout.LayoutParams(0, dp(ctx, 44), 1f));
            ((LinearLayout.LayoutParams) cancel.getLayoutParams()).setMargins(m, 0, 0, 0);
            content.addView(btnRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            dlg.show();
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: showDurationDialog err " + t);
        }
    }

    /** 自绘滚轮（参考仓库 RollerView）：循环滚动、选中行 32sp 白粗、上下 25% 白细线、
     *  远离选中行字号/透明度渐变淡出——与系统 OPlus 滚轮视觉一致 */
    private static class RollerView extends View {
        private final int minValue, maxValue;
        private int value;
        private float offset;      // 滚动偏移（单位：行高）
        private float startY, startOffset;
        private float rowH;
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private ValueAnimator anim;
        private final float density;
        // 值变化回调：用于新增档位时实时查重、置灰确认按钮
        Runnable onChanged;

        // 性能缓存：两位补零文本 00~99 与粗/常规字型（避免 onDraw 每帧 String.format/Typeface.create）
        private static final String[] PAD_TEXTS = new String[100];
        private static final Typeface TF_BOLD = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
        private static final Typeface TF_NORMAL = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL);
        static {
            for (int i = 0; i < 100; i++) PAD_TEXTS[i] = String.format(Locale.US, "%02d", i);
        }

        RollerView(Context c, int min, int max, int init) {
            super(c);
            minValue = min;
            maxValue = max;
            value = init;
            density = c.getResources().getDisplayMetrics().density;
            linePaint.setColor(0x1FFFFFFF);
        }

        /** 循环取模：把任意整数映射回 [min,max]（到达顶部后继续向上就是底部） */
        private int wrap(int v) {
            int range = maxValue - minValue + 1;
            return ((v - minValue) % range + range) % range + minValue;
        }

        int getValue() {
            return wrap(value);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (anim != null) {
                        anim.cancel();
                        anim = null;
                    }
                    startY = ev.getY();
                    startOffset = offset;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (rowH <= 0) rowH = getHeight() / 3f;
                    offset = startOffset - (ev.getY() - startY) / rowH;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    // 点击步进兜底：若 QS 面板拦截了垂直拖动（滑动被面板消费），
                    // 纯点击（DOWN->UP 无位移）仍可步进：上半区 +1，下半区 -1
                    if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                        float th = getHeight() / 3f;
                        if (Math.abs(ev.getY() - startY) < th * 0.15f) {
                            if (ev.getY() < getHeight() / 2f) {
                                value = wrap(value + 1);
                            } else {
                                value = wrap(value - 1);
                            }
                            offset = 0f;
                            invalidate();
                            notifyChanged();
                        }
                    }
                    snapBack();
                    return true;
            }
            return super.onTouchEvent(ev);
        }

        /** 松手回弹到最近整数行，并提交 value（循环滚动允许跨边界回弹） */
        private void snapBack() {
            int target = Math.round(value + offset);
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(offset, target - value);
            anim.setDuration(240);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                offset = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    value = wrap(target);
                    offset = 0f;
                    invalidate();
                    notifyChanged();
                }
            });
            anim.start();
        }

        private void notifyChanged() {
            try {
                if (onChanged != null) onChanged.run();
            } catch (Throwable ignored) {
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            if (rowH <= 0) rowH = h / 3f;
            float cy = h / 2f;
            float baseF = value + offset;
            int base = (int) Math.floor(baseF);
            float frac = baseF - base;
            // 3 行：中间选中行 + 上下各 1 行（上下行淡出，循环滚动）
            // 绘制范围 cy±rowH 始终在视图内，不再溢出遮挡下方按钮（此前 5 行绘制溢出把按钮挤出面板）
            for (int i = -1; i <= 1; i++) {
                int v = wrap(base + i);
                float y = cy + (i - frac) * rowH;
                if (y < -rowH || y > h + rowH) continue;
                float dist = Math.abs(i - frac);
                // 中间大、上下小：中心 30sp -> 边缘 12sp 线性衰减
                float sp = 30f - 9f * Math.min(dist, 2f);
                float textSize = sp * density;
                textPaint.setTextSize(textSize);
                // 中间粗、上下细：中心行（含过渡带）粗体，其余常规
                textPaint.setTypeface(dist <= 0.7f ? TF_BOLD : TF_NORMAL);
                textPaint.setColor(0xFFFFFFFF);
                // 上下淡出：中心全亮，1.8 行外完全淡出（比原来更快收敛）
                float fade = Math.max(0f, 1f - dist / 1.8f);
                textPaint.setAlpha((int) (255f * fade));
                textPaint.setTextAlign(Paint.Align.CENTER);
                // 性能：预缓存 00~99 文本，避免每帧 String.format 分配
                String text = PAD_TEXTS[v];
                float textY = y - (textPaint.ascent() + textPaint.descent()) / 2f;
                canvas.drawText(text, w / 2f, textY, textPaint);
            }
            // 滚轮分割线：选中行上下缘，最细（0.5dp 物理下限 1px）、12% 白，隐约分割
            float lw = Math.max(1f, 0.5f * density);
            float lineY1 = cy - rowH / 2f;
            float lineY2 = cy + rowH / 2f;
            linePaint.setColor(0x1FFFFFFF);
            canvas.drawRect(0f, lineY1, w, lineY1 + lw, linePaint);
            canvas.drawRect(0f, lineY2, w, lineY2 + lw, linePaint);
        }
    }

    /** 面板风格按钮（圆角实色块） */
    private static TextView panelButton(Context ctx, String text, int color) {
        TextView b = new TextView(ctx);
        b.setText(text);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(15);
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(ctx, 22));
        b.setBackground(bg);
        return b;
    }

    /** 面板按钮的可用/置灰态：颜色与透明度一起变，贴着应用内"添加"按钮的禁用观感 */
    private static void setPanelButtonEnabled(TextView b, boolean enabled) {
        b.setEnabled(enabled);
        b.setAlpha(enabled ? 1f : 0.45f);
        try {
            Drawable d = b.getBackground();
            if (d instanceof GradientDrawable) {
                ((GradientDrawable) d).setColor(enabled ? 0xFF3370FF : 0x33FFFFFF);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------- 改进4：预设档位（Settings.Global 存储 + 长按删除确认） ----------

    /** 精细模式的档位表；键从未写过（null）时返回默认 1/2/5/8 小时，写过空串（用户全删）时返回空表 */
    public static List<Integer> presetsList(Context ctx) {
        return readMinutesList(ctx, KEY_PRESETS);
    }

    /** 系统模式的档位表；默认值与精细模式相同（1/2/5/8 小时），两套数据互不影响 */
    public static List<Integer> systemPresetsList(Context ctx) {
        return readMinutesList(ctx, KEY_SYSTEM_PRESETS);
    }

    private static List<Integer> readMinutesList(Context ctx, String key) {
        List<Integer> list = new ArrayList<>();
        if (ctx == null) return list;
        try {
            String raw = Settings.Global.getString(ctx.getContentResolver(), key);
            if (raw == null) {
                for (int m : DEFAULT_PRESET_MINUTES) list.add(m);
                return list;
            }
            if (!raw.isEmpty()) {
                for (String s : raw.split(",")) {
                    try {
                        int v = Integer.parseInt(s.trim());
                        if (v > 0 && v <= 1440) list.add(v);
                    } catch (Exception ignored) {
                    }
                }
            }
            Collections.sort(list);
        } catch (Throwable t) {
            android.util.Log.e("DNDCustom", "readMinutesList err " + key + " " + t);
        }
        return list;
    }

    /** 写系统模式档位表（SystemUI 进程内直接写；失败由调用方的代理通道兜底） */
    public static void saveSystemPresets(Context ctx, List<Integer> list) {
        if (ctx == null) return;
        try {
            Settings.Global.putString(ctx.getContentResolver(), KEY_SYSTEM_PRESETS, joinMinutes(list));
        } catch (Throwable t) {
            android.util.Log.e("DNDCustom", "saveSystemPresets err " + t);
        }
    }

    private static String joinMinutes(List<Integer> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    /** 模块被 LSPosed 加载时写入激活标志（管理面板据此显示"已激活/未激活"）。
     *  hook framework 层 Application.onCreate（不依赖 SystemUI 内部类名，ColorOS 16 上 SystemUIApplication 类名可能变了）。
     *  hook() 只在 com.android.systemui 进程里被调用，所以这个 hook 只影响 SystemUI 进程。 */
    private static void hookModuleActiveMarker(final LoadPackageParam lpp) {
        if (!"com.android.systemui".equals(lpp.packageName)) return;
        try {
            XposedHelpers.findAndHookMethod(android.app.Application.class, "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            try {
                                android.content.Context ctx = (android.content.Context) param.thisObject;
                                if (ctx != null) {
                                    Settings.Global.putInt(ctx.getContentResolver(),
                                            "dnd_custom_module_active", 1);
                                    // 记录 hook 加载时间戳（秒），管理面板据此与 SystemUI 进程启动时间对比，
                                    // 真实判断模块是否在当前 SystemUI 生命周期内被 LSPosed 加载。
                                    try {
                                        Settings.Global.putLong(ctx.getContentResolver(),
                                                "dnd_custom_hook_ts",
                                                System.currentTimeMillis() / 1000L);
                                    } catch (Throwable ignore) {
                                    }
                                    // Root 检测：SystemUI 进程（system_app 域）可访问 su 文件
                                    try {
                                        boolean suExists = new java.io.File("/system/bin/su").exists()
                                                || new java.io.File("/sbin/su").exists()
                                                || new java.io.File("/system/xbin/su").exists()
                                                || new java.io.File("/data/adb/ksu").exists()
                                                || new java.io.File("/data/adb/ksud").exists()
                                                || new java.io.File("/data/adb/magisk").exists();
                                        Settings.Global.putInt(ctx.getContentResolver(),
                                                "dnd_custom_has_root", suExists ? 1 : 0);
                                    } catch (Throwable ignore) {
                                    }
                                }
                            } catch (Throwable ignore) {
                            }
                        }
                    });
        } catch (Throwable t) {
            android.util.Log.e("DNDCustom", "activeMarker hook err " + t);
        }
    }

    /** 预设数量上限（默认 10，管理面板可调 1~20）：读 Settings.Global dnd_custom_preset_max */
    public static int presetMax(Context ctx) {
        try {
            int v = Settings.Global.getInt(ctx.getContentResolver(), "dnd_custom_preset_max", 10);
            if (v >= 1 && v <= 20) return v;
        } catch (Throwable t) {
            android.util.Log.e("DNDCustom", "presetMax err " + t);
        }
        return 10;
    }

    public static void savePresets(Context ctx, List<Integer> list) {        if (ctx == null) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(list.get(i));
        }
        String val = sb.toString();
        try {
            // 通道1：直接写（SystemUI 等系统进程有写 Settings.Global 权限）
            Settings.Global.putString(ctx.getContentResolver(), KEY_PRESETS, val);
        } catch (Throwable t) {
            // 通道2：普通进程（管理 Activity）无 WRITE_SETTINGS，交由 SystemUI 进程代理写（广播）
            boolean proxied = false;
            try {
                Intent i = new Intent(ACTION_PROXY_SAVE);
                i.setPackage("com.android.systemui");
                i.putExtra(EXTRA_PRESETS, val);
                ctx.sendBroadcast(i);
                proxied = true;
            } catch (Throwable t2) {
                android.util.Log.e("DNDCustom", "savePresets proxy send err " + t2);
            }
            // 通道3：代理不可达时再尝试 root(su)（需要 KernelSU 对应用授权）
            try {
                Process p = Runtime.getRuntime().exec(new String[]{"su", "-c",
                        "settings put global " + KEY_PRESETS + " " + val});
                p.waitFor();
                if (!proxied) android.util.Log.e("DNDCustom", "savePresets via su");
            } catch (Throwable t3) {
                android.util.Log.e("DNDCustom", "savePresets err " + t + " su " + t3);
            }
        }
    }

    /** 清除系统档位选中态（点击用户预设档位时调用，保证单选互斥） */
    private static void clearSysSelection(Context ctx) {
        try {
            Settings.Secure.putInt(ctx.getContentResolver(), "zen_mode_duration_selected", 0);
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: clearSysSelection err " + t);
        }
    }

    /**
     * 选中态与真实免打扰状态同步（修复：使用某档位后关闭，再打开磁贴时默认标识
     * 错误沿用上次档位，而实际功能已是"直到下次关闭"）：
     * - 有激活 countdown 且剩余分钟（向上取整）匹配用户预设 -> 选中该预设
     * - 有激活 countdown 且剩余分钟匹配系统档位（小时*60）-> 选中该系统档位
     * - 无 countdown（手动"直到下次关闭"）-> systemSelectedMin=0 且 currentPresetMin=-1
     */
    /** 视图树中是否包含目标视图 */
    private static boolean containsView(View root, View target) {
        if (root == target) return true;
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsView(vg.getChildAt(i), target)) return true;
            }
        }
        return false;
    }

    /** 强制免打扰开启（setZen 为异步生效，入口/面板创建时提前调用；zen 已开启则跳过） */
    private static void forceZenOn(Object tile) {
        try {
            Object ctrl = XposedHelpers.getObjectField(tile, "mController");
            Context c = (Context) XposedHelpers.getObjectField(tile, "mContext");
            int zen = android.provider.Settings.Global.getInt(c.getContentResolver(), "zen_mode", 0);
            if (zen == 0) {
                XposedHelpers.callMethod(ctrl, "setZen", "zen_mode_manual_duration", (Object) null, 1);
                XposedBridge.log("DNDCustom: force zen on");
            }
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: forceZenOn err " + t);
        }
    }

    private static void syncSelectionWithReality(Object tile) {
        try {
            Context ctx = (Context) XposedHelpers.getObjectField(tile, "mContext");
            Object ctrl = XposedHelpers.getObjectField(tile, "mController");
            Object config = XposedHelpers.callMethod(ctrl, "getConfig");
            long end = countdownEndMillis(config);
            if (end > System.currentTimeMillis()) {
                // 剩余分钟向上取整：倒计时开始后的一整分钟内保持档位值不变
                int minutes = (int) ((end - System.currentTimeMillis() + 59_999L) / 60_000L);
                if (minutes <= 0) {
                    currentPresetMin = -1;
                    systemSelectedMin = 0;
                    return;
                }
                // 优先匹配用户预设档位
                List<Integer> presets = presetsList(ctx);
                if (presets.contains(minutes)) {
                    currentPresetMin = minutes;
                    systemSelectedMin = 0;
                    return;
                }
                // 再匹配系统档位（小时*60）
                ensureDurations();
                synchronized (currentDurations) {
                    for (Integer h : currentDurations) {
                        if (h * 60 == minutes) {
                            currentPresetMin = -1;
                            systemSelectedMin = minutes;
                            return;
                        }
                    }
                }
                // 不匹配任何档位（兜底）：按"直到下次关闭"处理
                currentPresetMin = -1;
                systemSelectedMin = 0;
            } else {
                // 无倒计时：默认"直到下次关闭"
                currentPresetMin = -1;
                systemSelectedMin = 0;
            }
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: syncSelection err " + t);
        }
    }

    /** 分钟 -> "X 小时 Y 分钟" / "X 分钟" */
    public static String formatPreset(int minutes) {
        int h = minutes / 60, m = minutes % 60;
        if (h == 0) return m + " 分钟";
        if (m == 0) return h + " 小时";
        return h + " 小时 " + m + " 分钟";
    }

    /** 系统档位分钟列表（默认 [1,2,5,8] 小时 * 60；管理 Activity 查重/上限用）。
     *  注：SystemUI 内存态删除不跨进程同步，管理界面按默认档位计算，与重启后状态一致。 */
    public static List<Integer> systemMinutesList() {
        List<Integer> out = new ArrayList<>();
        for (int h : new int[]{1, 2, 5, 8}) out.add(h * 60);
        return out;
    }

    private static void confirmDeletePreset(final Object tile, final Context ctx, final int minutes,
                                            final android.os.IBinder winToken) {
        try {
            // 自绘深色确认面板（与滚轮选择器同风格，按钮必定可见）
            LinearLayout content = new LinearLayout(ctx);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setGravity(Gravity.CENTER);
            content.setPadding(dp(ctx, 20), dp(ctx, 20), dp(ctx, 20), dp(ctx, 16));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFF23262E);
            bg.setCornerRadius(dp(ctx, 20));
            content.setBackground(bg);

            TextView dlgTitle = new TextView(ctx);
            dlgTitle.setText("删除预设");
            dlgTitle.setTextColor(0xFFE8EBF0);
            dlgTitle.setTextSize(18);
            dlgTitle.setGravity(Gravity.CENTER);
            content.addView(dlgTitle, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView msg = new TextView(ctx);
            msg.setText("删除预设时长「" + formatPreset(minutes) + "」？");
            msg.setTextColor(0xFFB0B7C3);
            msg.setTextSize(14);
            msg.setGravity(Gravity.CENTER);
            msg.setPadding(0, dp(ctx, 10), 0, dp(ctx, 16));
            content.addView(msg, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // Dialog 先创建（供按钮引用），最后统一 show
            final AlertDialog dlg = new AlertDialog.Builder(ctx).create();
            dlg.setView(content, 0, 0, 0, 0);
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            attachToken(dlg, winToken);
            setOverlay(dlg);

            LinearLayout btnRow = new LinearLayout(ctx);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.CENTER);
            int m = dp(ctx, 8);
            TextView delBtn = panelButton(ctx, "删除", 0xFFE5484D);
            delBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    try {
                        List<Integer> presets = presetsList(ctx);
                        presets.remove(Integer.valueOf(minutes));
                        savePresets(ctx, presets);
                        if (currentPresetMin == minutes) currentPresetMin = -1;
                        refreshList(tile);
                        XposedBridge.log("DNDCustom: preset deleted " + minutes);
                        try { dlg.dismiss(); } catch (Throwable ignored) {
                        }
                    } catch (Throwable t) {
                        XposedBridge.log("DNDCustom: delete err " + t);
                    }
                }
            });
            TextView cancelBtn = panelButton(ctx, "取消", 0x33FFFFFF);
            cancelBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    try { dlg.dismiss(); } catch (Throwable ignored) {
                    }
                }
            });
            btnRow.addView(delBtn, new LinearLayout.LayoutParams(0, dp(ctx, 44), 1f));
            ((LinearLayout.LayoutParams) delBtn.getLayoutParams()).setMargins(0, 0, m, 0);
            btnRow.addView(cancelBtn, new LinearLayout.LayoutParams(0, dp(ctx, 44), 1f));
            ((LinearLayout.LayoutParams) cancelBtn.getLayoutParams()).setMargins(m, 0, 0, 0);
            content.addView(btnRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            dlg.show();
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: confirmDelete err " + t);
        }
    }

    // ---------- 通用 ----------

    private static int dp(Context ctx, int v) {
        return (int) (ctx.getResources().getDisplayMetrics().density * v + 0.5f);
    }

    /**
     * header"将于…关闭"文本完全接管：
     * countdown 激活 -> "将于 HH:mm:ss 关闭"；更晚的激活自动规则 -> "将于 EEE HH:mm:ss 关闭"；否则空占位
     */
    private static String computeCloseText(Object tile) {
        try {
            Object ctrl = XposedHelpers.getObjectField(tile, "mController");
            Object config = XposedHelpers.callMethod(ctrl, "getConfig");
            Context ctx = (Context) XposedHelpers.getObjectField(tile, "mContext");
            long maxEnd = countdownEndMillis(config);
            boolean isAuto = false;
            if (config != null) {
                Object rules = XposedHelpers.getObjectField(config, "automaticRules");
                if (rules instanceof java.util.Map) {
                    for (Object rule : ((java.util.Map<?, ?>) rules).values()) {
                        try {
                            Uri cond = (Uri) XposedHelpers.getObjectField(rule, "conditionId");
                            boolean active = ((Boolean) XposedHelpers.callMethod(rule, "isActive"));
                            if (active && cond != null) {
                                long e = parseAutoRuleEnd(ctx, cond);
                                if (e > maxEnd) {
                                    maxEnd = e;
                                    isAuto = true;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            if (maxEnd <= 0) return "";
            if (isAuto) {
                return "将于 " + new SimpleDateFormat("EEE HH:mm:ss", Locale.getDefault()).format(maxEnd) + " 关闭";
            }
            return "将于 " + new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(maxEnd) + " 关闭";
        } catch (Throwable t) {
            return "";
        }
    }

    /** 从 ZenModeConfig 解析 countdown 结束毫秒（<=0 表示无倒计时） */
    private static long countdownEndMillis(Object config) {
        try {
            if (config == null) return -1L;
            Object rule = XposedHelpers.getObjectField(config, "manualRule");
            if (rule == null) return -1L;
            Uri uri = null;
            try {
                Object cid = XposedHelpers.getObjectField(rule, "conditionId");
                if (cid instanceof Uri) uri = (Uri) cid;
            } catch (Throwable ignored) {
            }
            if (uri == null) {
                // 有些快照里 conditionId 为空，真正的 id 只挂在 condition 上
                try {
                    Object cond = XposedHelpers.getObjectField(rule, "condition");
                    if (cond != null) {
                        Object id = XposedHelpers.getObjectField(cond, "id");
                        if (id instanceof Uri) uri = (Uri) id;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (uri == null) return -1L;
            try {
                Class<?> zmc = Class.forName("android.service.notification.ZenModeConfig");
                Method m = zmc.getMethod("tryParseCountdownConditionId", Uri.class);
                long v = (Long) m.invoke(null, uri);
                if (v > 0) return v;
            } catch (Throwable ignored) {
            }
            // 兜底：直接读 URI 里的毫秒数（.../countdown/<end>/alarm/false）
            String s = uri.toString();
            int i = s.indexOf("/countdown/");
            if (i < 0) return -1L;
            String rest = s.substring(i + "/countdown/".length());
            int slash = rest.indexOf('/');
            if (slash > 0) rest = rest.substring(0, slash);
            try {
                return Long.parseLong(rest);
            } catch (Throwable ignored) {
                return -1L;
            }
        } catch (Throwable t) {
            return -1L;
        }
    }

    /** 解析自动规则下一次变化时间（毫秒） */
    private static long parseAutoRuleEnd(Context ctx, Uri uri) {
        try {
            Class<?> zmc = Class.forName("android.service.notification.ZenModeConfig");
            Method valid = zmc.getMethod("isValidScheduleConditionId", Uri.class);
            if (!((Boolean) valid.invoke(null, uri))) return -1L;
            Method sc = zmc.getMethod("toScheduleCalendar", Uri.class);
            Object cal = sc.invoke(null, uri);
            Method nct = cal.getClass().getMethod("getNextChangeTime", long.class);
            return (Long) nct.invoke(cal, System.currentTimeMillis());
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static void applyCountdown(Object tile, int minutes) {
        try {
            Object controller = XposedHelpers.getObjectField(tile, "mController");
            Uri uri = null;
            // 优先走系统 ZenModeConfig.toTimeCondition（与新架构点击链路一致）；
            // 取不到条件时回退旧的 countdown URI 拼接
            try {
                Context ctx = (Context) XposedHelpers.getObjectField(tile, "mContext");
                Object sui = XposedHelpers.getObjectField(tile, "mSelectedUserInteractor");
                int userId = (Integer) XposedHelpers.callMethod(sui, "getSelectedUserId");
                Class<?> zmc = Class.forName("android.service.notification.ZenModeConfig",
                        false, ctx.getClassLoader());
                Object cond = XposedHelpers.callStaticMethod(zmc, "toTimeCondition",
                        ctx, minutes, userId);
                uri = (Uri) XposedHelpers.getObjectField(cond, "id");
            } catch (Throwable ignored) {
            }
            if (uri == null) {
                long end = System.currentTimeMillis() + minutes * 60000L;
                uri = Uri.parse("condition://android/countdown/" + end + "/alarm/false");
            }
            XposedHelpers.callMethod(controller, "setZen", "zen_mode_manual_duration", uri, 1);
            XposedBridge.log("DNDCustom: custom countdown " + minutes + "min -> " + uri);
        } catch (Throwable t) {
            XposedBridge.log("DNDCustom: applyCountdown err " + t);
        }
    }

    /** 把"当前选中"同步到系统键（1 基下标，0 = 无档位），供后续删除迁移使用。 */
    private static void writeSelectedIndex(Context ctx, Object tile, int minutes) {
        try {
            List<Integer> all = sortedAllMinutes(ctx);
            int idx = all.indexOf(minutes);
            if (idx < 0) return;
            int userId = 0;
            try {
                Object sui = XposedHelpers.getObjectField(tile, "mSelectedUserInteractor");
                userId = (Integer) XposedHelpers.callMethod(sui, "getSelectedUserId");
            } catch (Throwable ignored) {
            }
            XposedHelpers.callStaticMethod(Settings.Secure.class, "putIntForUser",
                    ctx.getContentResolver(), "zen_mode_duration_selected", idx + 1, userId);
        } catch (Throwable t) {
            XposedBridge.log("DND17: writeSelectedIndex err " + t);
        }
    }

    // SystemUI 非 Activity 上下文无法直接弹 Dialog，需使用系统浮窗类型窗口；
    // QS 面板窗口层级较高（status bar panel），依次尝试更高/同级类型直到可用
    private static void attachToken(Dialog d, android.os.IBinder token) {
        try {
            if (token != null) {
                android.view.WindowManager.LayoutParams lp = d.getWindow().getAttributes();
                lp.token = token;
                d.getWindow().setAttributes(lp);
                XposedBridge.log("DNDCustom: dialog token attached");
            }
        } catch (Throwable th) {
            XposedBridge.log("DNDCustom: attachToken err " + th);
        }
    }

    private static void setOverlay(Dialog d) {
        // 依次尝试更高/同级窗口类型（QS 面板为 status bar panel 级别）
        int[] types = {1000 /*TYPE_STATUS_BAR_PANEL*/, 2003 /*TYPE_SYSTEM_ALERT*/, 2038 /*TYPE_APPLICATION_OVERLAY*/};
        for (int t : types) {
            try {
                d.getWindow().setType(t);
                XposedBridge.log("DNDCustom: setOverlay type " + t + " OK");
                return;
            } catch (Throwable th) {
                XposedBridge.log("DNDCustom: setOverlay type " + t + " err " + th);
            }
        }
    }
}
