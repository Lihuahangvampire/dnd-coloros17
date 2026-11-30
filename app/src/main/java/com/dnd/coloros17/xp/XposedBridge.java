package com.dnd.coloros17.xp;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.util.List;

import io.github.libxposed.api.XposedInterface;

/**
 * libxposed API 102 的极薄适配层：把"hook 方法 + before/after 回调"翻译成
 * {@code module.hook(executable).intercept(chain -> ...)}。
 */
public final class XposedBridge {

    public static final String TAG = "DND17";

    private static volatile XposedInterface sModule;

    private XposedBridge() {
    }

    public static void bind(XposedInterface module) {
        sModule = module;
    }

    public static void log(String message) {
        Log.i(TAG, message);
        try {
            XposedInterface m = sModule;
            if (m != null) m.log(Log.INFO, TAG, message);
        } catch (Throwable ignored) {
        }
    }

    public static void log(Throwable t) {
        Log.e(TAG, "hook error", t);
        try {
            XposedInterface m = sModule;
            if (m != null) m.log(Log.ERROR, TAG, "hook error: " + t);
        } catch (Throwable ignored) {
        }
    }

    /** 安装一个 hook；失败只记录，不打断后续安装。 */
    public static void install(Executable executable, XC_MethodHook callback) {
        XposedInterface module = sModule;
        if (module == null || executable == null) return;
        try {
            module.hook(executable)
                    .setPriority(callback.getPriority())
                    .intercept(chain -> dispatch(chain, callback));
        } catch (Throwable t) {
            log("hook miss " + describe(executable) + " : " + t);
        }
    }

    private static Object dispatch(XposedInterface.Chain chain, XC_MethodHook callback) throws Throwable {
        XC_MethodHook.MethodHookParam param = new XC_MethodHook.MethodHookParam();
        Executable ex = chain.getExecutable();
        param.method = ex instanceof Method ? (Method) ex : null;
        param.thisObject = chain.getThisObject();
        List<Object> args = chain.getArgs();
        param.args = args.toArray(new Object[0]);

        try {
            callback.beforeHookedMethod(param);
        } catch (Throwable t) {
            log("before error " + describe(ex) + " : " + t);
        }

        if (param.consumed()) {
            return param.finalResult();
        }

        Object original = null;
        Throwable error = null;
        try {
            original = chain.proceed(param.args);
        } catch (Throwable t) {
            error = t;
            param.setThrowable(t);
        }
        if (error == null) {
            param.markResultFromOriginal(original);
        }

        try {
            callback.afterHookedMethod(param);
        } catch (Throwable t) {
            log("after error " + describe(ex) + " : " + t);
        }

        if (param.getThrowable() != null) throw param.getThrowable();
        return param.finalResult();
    }

    private static String describe(Executable ex) {
        if (ex == null) return "null";
        String owner = ex.getDeclaringClass() == null ? "?" : ex.getDeclaringClass().getName();
        return owner + "#" + ex.getName();
    }

    /** 兼容旧写法：hookAllMethods */
    public static void hookAllMethods(Class<?> clazz, String methodName, XC_MethodHook callback) {
        if (clazz == null) return;
        for (Method m : clazz.getDeclaredMethods()) {
            if (m.getName().equals(methodName)) install(m, callback);
        }
    }

    public static void hookAllConstructors(Class<?> clazz, XC_MethodHook callback) {
        if (clazz == null) return;
        for (Constructor<?> c : clazz.getDeclaredConstructors()) install(c, callback);
    }
}
