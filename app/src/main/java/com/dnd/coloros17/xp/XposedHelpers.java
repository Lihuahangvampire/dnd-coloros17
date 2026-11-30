package com.dnd.coloros17.xp;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** 旧版 XposedHelpers 的最小实现（只覆盖本模块真正用到的能力）。 */
public final class XposedHelpers {

    private XposedHelpers() {
    }

    // ---------------- 类 ----------------

    public static Class<?> findClass(String name, ClassLoader cl) throws ClassNotFoundException {
        if (cl == null) cl = XposedHelpers.class.getClassLoader();
        return Class.forName(name, false, cl);
    }

    public static Class<?> findClassIfExists(String name, ClassLoader cl) {
        try {
            return findClass(name, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- 字段 ----------------

    private static Field field(Class<?> clazz, String name) {
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static Object getObjectField(Object obj, String name) {
        if (obj == null) return null;
        try {
            Field f = field(obj.getClass(), name);
            return f == null ? null : f.get(obj);
        } catch (Throwable t) {
            return null;
        }
    }

    public static int getIntField(Object obj, String name) {
        Object v = getObjectField(obj, name);
        return v instanceof Integer ? (Integer) v : 0;
    }

    public static boolean getBooleanField(Object obj, String name) {
        Object v = getObjectField(obj, name);
        return v instanceof Boolean && (Boolean) v;
    }

    public static void setObjectField(Object obj, String name, Object value) {
        if (obj == null) return;
        try {
            Field f = field(obj.getClass(), name);
            if (f != null) f.set(obj, value);
        } catch (Throwable t) {
            XposedBridge.log("setObjectField " + name + " err " + t);
        }
    }

    public static void setIntField(Object obj, String name, int value) {
        setObjectField(obj, name, value);
    }

    public static void setBooleanField(Object obj, String name, boolean value) {
        setObjectField(obj, name, value);
    }

    // ---------------- 方法调用 ----------------

    private static boolean matches(Class<?>[] types, Object[] args) {
        if (types.length != args.length) return false;
        for (int i = 0; i < types.length; i++) {
            Class<?> t = wrap(types[i]);
            Object a = args[i];
            if (a == null) {
                if (types[i].isPrimitive()) return false;
                continue;
            }
            if (!t.isAssignableFrom(a.getClass())) return false;
        }
        return true;
    }

    private static Class<?> wrap(Class<?> c) {
        if (!c.isPrimitive()) return c;
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == boolean.class) return Boolean.class;
        if (c == float.class) return Float.class;
        if (c == double.class) return Double.class;
        if (c == short.class) return Short.class;
        if (c == byte.class) return Byte.class;
        if (c == char.class) return Character.class;
        return c;
    }

    private static Method method(Class<?> clazz, String name, Object[] args) {
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name)) continue;
                if (!matches(m.getParameterTypes(), args)) continue;
                m.setAccessible(true);
                return m;
            }
        }
        // 兜底：同名同参数个数
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    public static Object callMethod(Object obj, String name, Object... args) {
        if (obj == null) return null;
        Method m = method(obj.getClass(), name, args == null ? new Object[0] : args);
        if (m == null) {
            XposedBridge.log("callMethod miss " + obj.getClass().getName() + "#" + name);
            return null;
        }
        try {
            return m.invoke(obj, args);
        } catch (InvocationTargetException e) {
            XposedBridge.log("callMethod threw " + obj.getClass().getName() + "#" + name + " : " + e.getCause());
            return null;
        } catch (Throwable t) {
            XposedBridge.log("callMethod err " + name + " : " + t);
            return null;
        }
    }

    public static Object callStaticMethod(Class<?> clazz, String name, Object... args) {
        if (clazz == null) return null;
        Method m = method(clazz, name, args == null ? new Object[0] : args);
        if (m == null) {
            XposedBridge.log("callStaticMethod miss " + clazz.getName() + "#" + name);
            return null;
        }
        try {
            return m.invoke(null, args);
        } catch (InvocationTargetException e) {
            XposedBridge.log("callStaticMethod threw " + clazz.getName() + "#" + name + " : " + e.getCause());
            return null;
        } catch (Throwable t) {
            XposedBridge.log("callStaticMethod err " + name + " : " + t);
            return null;
        }
    }

    // ---------------- hook 安装 ----------------

    private static ExecutableArgs split(Object[] paramsAndCallback) {
        List<Class<?>> types = new ArrayList<>();
        XC_MethodHook callback = null;
        if (paramsAndCallback != null) {
            for (Object o : paramsAndCallback) {
                if (o instanceof XC_MethodHook) callback = (XC_MethodHook) o;
                else if (o instanceof Class<?>) types.add((Class<?>) o);
            }
        }
        if (callback == null) return null;
        ExecutableArgs r = new ExecutableArgs();
        r.types = types.toArray(new Class<?>[0]);
        r.callback = callback;
        return r;
    }

    private static final class ExecutableArgs {
        Class<?>[] types;
        XC_MethodHook callback;
    }

    private static void hookMethod(Class<?> clazz, String name, Class<?>[] types, XC_MethodHook cb) {
        Method target = null;
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                target = c.getDeclaredMethod(name, types);
                break;
            } catch (Throwable ignored) {
            }
        }
        if (target == null) {
            XposedBridge.log("hook miss " + clazz.getName() + "#" + name + " with " + java.util.Arrays.toString(types));
            return;
        }
        XposedBridge.install(target, cb);
    }

    public static Object findAndHookMethod(Class<?> clazz, String name, Object... paramsAndCallback) {
        ExecutableArgs a = split(paramsAndCallback);
        if (a == null || clazz == null) return null;
        hookMethod(clazz, name, a.types, a.callback);
        return null;
    }

    public static Object findAndHookMethod(String className, ClassLoader cl, String name,
                                          Object... paramsAndCallback) {
        Class<?> c = findClassIfExists(className, cl);
        if (c == null) {
            XposedBridge.log("hook miss class " + className);
            return null;
        }
        return findAndHookMethod(c, name, paramsAndCallback);
    }

    public static Object findAndHookMethod(String className, ClassLoader cl, String name,
                                          Class<?>[] types, XC_MethodHook cb) {
        Class<?> c = findClassIfExists(className, cl);
        if (c == null) {
            XposedBridge.log("hook miss class " + className);
            return null;
        }
        hookMethod(c, name, types, cb);
        return null;
    }

    public static Object findAndHookConstructor(Class<?> clazz, Object... paramsAndCallback) {
        ExecutableArgs a = split(paramsAndCallback);
        if (a == null || clazz == null) return null;
        try {
            Constructor<?> ctor = clazz.getDeclaredConstructor(a.types);
            XposedBridge.install(ctor, a.callback);
        } catch (Throwable t) {
            XposedBridge.log("hook ctor miss " + clazz.getName() + " : " + t);
        }
        return null;
    }

    public static Object findAndHookConstructor(String className, ClassLoader cl, Object... paramsAndCallback) {
        Class<?> c = findClassIfExists(className, cl);
        if (c == null) {
            XposedBridge.log("hook miss class " + className);
            return null;
        }
        return findAndHookConstructor(c, paramsAndCallback);
    }

    public static Object newInstance(Class<?> clazz, Object... args) {
        try {
            for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
                if (!matches(ctor.getParameterTypes(), args)) continue;
                ctor.setAccessible(true);
                return ctor.newInstance(args);
            }
        } catch (Throwable t) {
            XposedBridge.log("newInstance err " + clazz.getName() + " : " + t);
        }
        return null;
    }
}
