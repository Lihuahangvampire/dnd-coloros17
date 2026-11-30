package com.dnd.coloros17;

import android.util.Log;

import androidx.annotation.NonNull;

import com.dnd.coloros17.xp.LoadPackageParam;
import com.dnd.coloros17.xp.XposedBridge;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * libxposed API 102 入口。只在 SystemUI 进程里安装 hook，其余进程直接返回。
 */
public class ModuleEntry extends XposedModule {

    private static final String TARGET = "com.android.systemui";

    @Override
    public void onModuleLoaded(@NonNull XposedModuleInterface.ModuleLoadedParam param) {
        XposedBridge.bind(this);
        XposedBridge.log("module loaded (" + getFrameworkName() + " " + getFrameworkVersion()
                + ", api " + getApiVersion() + ")");
    }

    @Override
    public void onPackageReady(@NonNull XposedModuleInterface.PackageReadyParam param) {
        XposedBridge.bind(this);
        String pkg = param.getPackageName();
        if (!TARGET.equals(pkg)) return;
        try {
            Dnd17Hooks.install(new LoadPackageParam(param.getClassLoader(), pkg));
        } catch (Throwable t) {
            Log.e(XposedBridge.TAG, "install failed", t);
            XposedBridge.log("install failed: " + t);
        }
    }
}
