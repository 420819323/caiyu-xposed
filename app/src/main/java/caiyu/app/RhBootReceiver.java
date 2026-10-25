package caiyu.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** v1.2.1 开机自启：启动后台守护服务（服务内部读 guard 开关决定去留） */
public class RhBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String a = intent == null ? null : intent.getAction();
            if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
                android.util.Log.i("RhBoot", "boot -> guard service");
                Intent i = new Intent(context, RhGuardService.class);
                if (android.os.Build.VERSION.SDK_INT >= 26) context.startForegroundService(i);
                else context.startService(i);
                // v1.3.5 开机同时拉起两个引擎进程（不依赖用户手动打开）
                try {
                    Intent f = context.getPackageManager().getLaunchIntentForPackage("com.taobao.idlefish");
                    if (f != null) { f.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); context.startActivity(f); }
                } catch (Throwable ignored) { }
                try {
                    Intent c = context.getPackageManager().getLaunchIntentForPackage("com.cainiao.wireless");
                    if (c != null) { c.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); context.startActivity(c); }
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) {
        }
    }
}
