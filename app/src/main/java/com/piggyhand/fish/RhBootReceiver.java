package com.piggyhand.fish;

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
            }
        } catch (Throwable ignored) {
        }
    }
}
