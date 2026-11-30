package com.dnd.coloros17.xp;

import java.lang.reflect.Method;

/**
 * 极简的旧版 Xposed 回调模型，仅作为逻辑层与 libxposed 102 之间的适配层。
 * 保留 {@code beforeHookedMethod / afterHookedMethod / param.setResult()} 的语义，
 * 使移植过来的业务逻辑无需改写。
 */
public class XC_MethodHook {

    public static final int PRIORITY_DEFAULT = io.github.libxposed.api.XposedInterface.PRIORITY_DEFAULT;
    public static final int PRIORITY_HIGHEST = io.github.libxposed.api.XposedInterface.PRIORITY_HIGHEST;
    public static final int PRIORITY_LOWEST = io.github.libxposed.api.XposedInterface.PRIORITY_LOWEST;

    private final int priority;

    public XC_MethodHook() {
        this(PRIORITY_DEFAULT);
    }

    public XC_MethodHook(int priority) {
        this.priority = priority;
    }

    public int getPriority() {
        return priority;
    }

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
    }

    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    public static class MethodHookParam {
        public Method method;
        public Object thisObject;
        public Object[] args = new Object[0];

        private Object result;
        private boolean returnEarly;
        private boolean resultSet;
        private Throwable throwable;

        public Object getResult() {
            return result;
        }

        public void setResult(Object result) {
            this.result = result;
            this.resultSet = true;
            this.returnEarly = true;
        }

        public void setResult(Object result, boolean returnEarly) {
            setResult(result);
            if (!returnEarly) this.returnEarly = false;
        }

        public Throwable getThrowable() {
            return throwable;
        }

        public boolean hasThrowable() {
            return throwable != null;
        }

        public void setThrowable(Throwable throwable) {
            this.throwable = throwable;
        }

        public Object getObjectExtra(String key) {
            return null;
        }

        public void setObjectExtra(String key, Object value) {
        }

        boolean consumed() {
            return returnEarly;
        }

        void offerResult(Object value) {
            if (!resultSet) result = value;
        }

        void markResultFromOriginal(Object value) {
            if (!resultSet) result = value;
        }

        Object finalResult() {
            return result;
        }
    }
}
