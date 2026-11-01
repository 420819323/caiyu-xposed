package de.robv.android.xposed;

import java.lang.reflect.Member;
import java.util.Set;

/** 编译期 stub：仅供 javac 解析签名，运行时由 LSPosed 提供真类 */
public final class XposedBridge {
    private XposedBridge() {}

    public static void log(String text) { }
    public static void log(String text, Throwable t) { }

    public static XC_MethodHook.UnhookCallback hookMethod(Member hookTarget, XC_MethodHook callback) { return null; }
    public static Object hookMethod(Class<?> clazz, String methodName, Object... args) { return null; }
    public static Set<XC_MethodHook.UnhookCallback> hookAllMethods(Class<?> hookClass, String methodName, XC_MethodHook callback) { return null; }
    public static Set<XC_MethodHook.UnhookCallback> hookAllConstructors(Class<?> hookClass, XC_MethodHook callback) { return null; }
    public static XC_MethodHook.UnhookCallback findAndHookMethod(String className, ClassLoader classLoader, String methodName, XC_MethodHook callback) { return null; }
    public static XC_MethodHook.UnhookCallback findAndHookMethod(Class<?> clazz, String methodName, XC_MethodHook callback) { return null; }
    public static Class<?> findClass(String className, ClassLoader classLoader) { return null; }
    public static Class<?> findClassIfExists(String className, ClassLoader classLoader) { return null; }
    public static void deoptimize(Class<?> cls) { }
    public static Object getPreferenceField(Object obj) { return null; }
    public static void setPreferenceField(Object obj, String fieldName) { }
}
