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
                // v1.3.9 开机只启动守护服务 + 广播唤起引擎, 不再把闲鱼/菜鸟拉到前台
                // (拉前台会触发 MIUI"后台弹出界面"权限页, 且开机时弹窗很打扰)
                try {
                    Intent b = new Intent("caiyu.MTOP_CALL");
                    b.setPackage("com.taobao.idlefish");
                    b.putExtra("api", "__ENGINE_ON__");
                    context.getApplicationContext().sendBroadcast(b);
                } catch (Throwable ignored) { }
                try {
                    Intent b2 = new Intent("caiyu.MTOP_CALL");
                    b2.setPackage("com.cainiao.wireless");
                    b2.putExtra("api", "__ENGINE_ON__");
                    context.getApplicationContext().sendBroadcast(b2);
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) {
        }
    }
}
