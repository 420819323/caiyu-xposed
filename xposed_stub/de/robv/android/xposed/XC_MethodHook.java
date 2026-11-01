package de.robv.android.xposed;

/** 编译期 stub */
public abstract class XC_MethodHook {
    protected XC_MethodHook() { }

    /** 回调参数 */
    public static class MethodHookParam {
        public Object thisObject;
        public Object[] args;
        public MethodHookParam() { this.args = new Object[0]; }
        public Object getResult() { return null; }
        public void setResult(Object result) { }
        public Throwable getThrowable() { return null; }
        public void setThrowable(Throwable throwable) { }
        public boolean isFirstResult() { return true; }
        public boolean hasThrowable() { return false; }
        public Object getExtra() { return null; }
    }

    public interface UnhookCallback {
        void unhook();
    }

    protected void beforeHookedMethod(MethodHookParam param) { }
    protected void beforeHookedMethod(MethodHookParam param, Throwable throwable) { }
    protected void afterHookedMethod(MethodHookParam param) { }
    protected void afterHookedMethod(MethodHookParam param, Throwable throwable) { }
}
