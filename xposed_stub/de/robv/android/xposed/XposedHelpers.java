package de.robv.android.xposed;

import java.lang.reflect.Field;

/** 编译期 stub */
public final class XposedHelpers {
    private XposedHelpers() {}

    public static Class<?> findClass(String className, ClassLoader classLoader) { return null; }
    public static Class<?> findClassIfExists(String className, ClassLoader classLoader) { return null; }
    public static Class<?> findClassExact(String className, ClassLoader classLoader) { return null; }

    public static Object getObjectField(Object obj, String fieldName) { return null; }
    public static Object getObjectField(Object obj, Class<?> clazz, String fieldName) { return null; }
    public static void setObjectField(Object obj, String fieldName, Object value) { }
    public static void setObjectField(Object obj, Class<?> clazz, String fieldName, Object value) { }
    public static Object getStaticObjectField(Class<?> clazz, String fieldName) { return null; }
    public static void setStaticObjectField(Class<?> clazz, String fieldName, Object value) { }

    public static Object callMethod(Object obj, String methodName, Object... args) { return null; }
    public static Object callStaticMethod(Class<?> clazz, String methodName, Object... args) { return null; }
    public static Object newInstance(Class<?> clazz, Object... args) { return null; }

    public static Field findField(Class<?> clazz, String fieldName) { return null; }
    public static Field findFieldExact(Class<?> clazz, String fieldName) { return null; }
    public static Object findAndHookMethod(String className, ClassLoader classLoader, String methodName, de.robv.android.xposed.XC_MethodHook callback) { return null; }
    public static Object findAndHookMethod(Class<?> clazz, String methodName, de.robv.android.xposed.XC_MethodHook callback) { return null; }
}
