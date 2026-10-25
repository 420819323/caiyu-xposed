package caiyu.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * v1.2.1 后台守护服务（模块自身进程前台服务）：
 * - 每 guardIntervalMin 分钟 PING 一次闲鱼报告服务（127.0.0.1:27715）
 * - 失活 → su 静默拉起闲鱼（am start 拉起后立即回 HOME，闲鱼转入后台）
 * - 引擎随闲鱼进程启动自动加载（autoRunDaily + RhExchange.startScheduler）
 * - 开关 guard 同时控制闲鱼进程内 WakeLock 心跳（FishTaskAuto.startKeepAlive）
 * 免 root 无法拉活其他应用；本服务自身由前台通知 + AlarmManager 重启兜底。
 */
public class RhGuardService extends Service {

    private static final String CHANNEL = "reward_hook";
    private static final int NOTI_ID = 1003;
    private static final String FISH_PKG = "com.taobao.idlefish";
    private static volatile boolean running = false;
    private static Thread loop;
    private static PowerManager.WakeLock wl;

    public static void setGuard(Context ctx, boolean on) {
        Intent i = new Intent(ctx, RhGuardService.class);
        try {
            if (on) {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
                else ctx.startService(i);
            } else {
                ctx.stopService(i);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            Notification n = RhExchange.notifyChannel(this, "后台守护运行中",
                    "引擎自动拉活闲鱼，可隐藏此通知", NOTI_ID);
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTI_ID, n,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTI_ID, n);
            }
        } catch (Throwable t) {
            try { startForeground(NOTI_ID, RhExchange.notifyChannel(this, "后台守护", "运行中", NOTI_ID)); }
            catch (Throwable ignored) { }
        }
        startLoop();
        armAlarm();
        return START_STICKY;
    }

    private synchronized void startLoop() {
        if (running) return;
        running = true;
        loop = new Thread(() -> {
            int fail = 0;
            while (running) {
                try {
                    ConfigManager cfg = ConfigManager.load();
                    long interval = cfg == null ? 15 : Math.max(5, cfg.guardIntervalMin);
                    if (cfg != null && !cfg.guard) {
                        // 开关关闭：停止守护
                        running = false;
                        RhGuardService.this.stopSelf();
                        return;
                    }
                    Thread.sleep(interval * 60_000L);
                    // v1.3.5 每轮同时保活菜鸟引擎（进程内直调任务+商城货架）
                    try { wakeCainiao(); } catch (Throwable ignored) { }
                    boolean alive = pingFish();
                    if (alive) {
                        fail = 0;
                        updateNoti("闲鱼+菜鸟在线 · 引擎自动运行中");
                        continue;
                    }
                    fail++;
                    updateNoti("闲鱼失活，正在拉起…(" + fail + ")");
                    if (fail >= 2 && wakeFish()) {
                        fail = 0;
                        updateNoti("已后台拉起闲鱼 · 引擎将自动开始");
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable t) {
                    try { Thread.sleep(60_000L); } catch (InterruptedException ignored) { return; }
                }
            }
        }, "rh-guard");
        loop.setDaemon(false);
        loop.start();
    }

    /** v1.3.5 拉起菜鸟引擎进程 */
    private boolean wakeCainiao() {
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            if (pm == null) return false;
            Intent i = pm.getLaunchIntentForPackage("com.cainiao.wireless");
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            de.robv.android.xposed.XposedBridge.log("[RewardHook] [guard] cainiao woken");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** PING 报告服务（闲鱼活着即通） */
    private boolean pingFish() {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", 27715), 4000);
            s.setSoTimeout(2000);
            s.getOutputStream().write("PING\n".getBytes("UTF-8"));
            s.getOutputStream().flush();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { if (s != null) s.close(); } catch (Throwable ignored) { }
        }
    }

    /** 失活自动拉起闲鱼（后台保活，不弹前台）。root：su monkey 拉起 → 立即 HOME 回桌面，闲鱼留后台 */
    private boolean wakeFish() {
        if (!hasSu()) {
            updateNoti("闲鱼失活 · 无 root 请手动打开闲鱼");
            return false;
        }
        try {
            execSu("monkey -p " + FISH_PKG + " -c android.intent.category.LAUNCHER 1");
            backHome();
            updateNoti("已后台拉起闲鱼 · 引擎将随进程开始");
            return true;
        } catch (Throwable t) {
            try {
                execSu("am start -n " + FISH_PKG + "/com.taobao.idlefish.MainActivity");
                backHome();
                updateNoti("已后台拉起闲鱼 · 引擎将随进程开始");
                return true;
            } catch (Throwable ignored) {
                updateNoti("闲鱼失活 · 自动拉起失败，请手动打开");
                return false;
            }
        }
    }

    /** 拉起后立即回桌面：引擎进程继续跑，界面不弹到前台（10-21 用户要求后台保活） */
    private void backHome() {
        try {
            Thread.sleep(1200); // 等 idlefish 完成冷启动到首个 Activity
            execSu("input keyevent KEYCODE_HOME");
        } catch (Throwable ignored) {
        }
    }

    private boolean hasSu() {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id"});
            return p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS)
                    && p.getInputStream().available() >= 0;
        } catch (Throwable t) {
            return false;
        } finally {
            try { if (p != null) p.destroy(); } catch (Throwable ignored) { }
        }
    }

    private static void execSu(String cmd) throws Throwable {
        Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
        p.waitFor(12, java.util.concurrent.TimeUnit.SECONDS);
        try { p.destroy(); } catch (Throwable ignored) { }
    }

    private void updateNoti(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NOTI_ID, RhExchange.notifyChannel(this, text, "后台守护 · 引擎自动拉活", NOTI_ID));
        } catch (Throwable ignored) {
        }
    }

    /** AlarmManager 兜底：15 分钟后若进程被杀，alarm 重新拉起本服务 */
    private void armAlarm() {
        try {
            long at = System.currentTimeMillis() + 15 * 60_000L;
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            PendingIntent pi = PendingIntent.getService(this, 2001, new Intent(this, RhGuardService.class),
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            else am.set(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        try { if (loop != null) loop.interrupt(); } catch (Throwable ignored) { }
        armAlarm(); // 被杀后由 alarm 复活
        super.onDestroy();
    }
}
