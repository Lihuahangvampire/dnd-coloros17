package com.dnd.coloros17.xp;

/** 旧版 LoadPackageParam 的最小替身：业务代码只用到 classLoader / packageName。 */
public class LoadPackageParam {
    public ClassLoader classLoader;
    public String packageName;
    public String processName;
    public boolean isFirstApplication = true;

    public LoadPackageParam(ClassLoader classLoader, String packageName) {
        this.classLoader = classLoader;
        this.packageName = packageName;
        this.processName = packageName;
    }
}
