package de.robv.android.xposed;

/** 编译期 stub */
public abstract class XC_MethodReplacement extends XC_MethodHook {
    protected XC_MethodReplacement() { }

    protected abstract Object replaceHookedMethod(MethodHookParam param);
}
