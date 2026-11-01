package de.robv.android.xposed.callbacks;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;

/** 编译期 stub */
public class XC_LoadPackage {
    public String packageName;
    public String processName;
    public ClassLoader classLoader;
    public ApplicationInfo appInfo;
    public PackageInfo packageInfo;
    public boolean firstApplication;

    public XC_LoadPackage() { }

    public XC_LoadPackage(XC_LoadPackage base) {
        this.packageName = base.packageName;
        this.processName = base.processName;
        this.classLoader = base.classLoader;
        this.appInfo = base.appInfo;
        this.packageInfo = base.packageInfo;
        this.firstApplication = base.firstApplication;
    }

    /** API 82 风格的负载参数 */
    public static class LoadPackageParam {
        public String packageName;
        public String processName;
        public ClassLoader classLoader;
        public ApplicationInfo appInfo;
        public PackageInfo packageInfo;
        public boolean firstApplication;

        public LoadPackageParam() { }

        public LoadPackageParam(LoadPackageParam base) {
            this.packageName = base.packageName;
            this.processName = base.processName;
            this.classLoader = base.classLoader;
            this.appInfo = base.appInfo;
            this.packageInfo = base.packageInfo;
            this.firstApplication = base.firstApplication;
        }
    }
}
