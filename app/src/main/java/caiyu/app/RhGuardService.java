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
    /** 同一场抢购只蹲一次(避免每轮重复拉起) */
    private volatile long lastWarmKey = 0L;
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
                    "引擎自动保活闲鱼/菜鸟（后台定时，不弹前台），可隐藏此通知", NOTI_ID);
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
        // v1.3.9 AlarmManager 定时回调: 直接跑一轮守护
        try {
            String act = intent == null ? null : intent.getAction();
            if ("caiyu.GUARD_TICK".equals(act)) {
                runGuardRound();
                return START_STICKY;
            }
        } catch (Throwable ignored) {
        }
        startLoop();
        armAlarm();
        return START_STICKY;
    }



    private static String readFileSafe(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.exists() || f.length() < 8) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(b);
            in.close();
            return n > 0 ? new String(b, 0, n, "UTF-8") : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /* ==================== v1.3.7 风控自愈 ==================== */

    private long lastHealAt = 0L;
    private int healCount = 0;
    private static final long HEAL_COOLDOWN = 10 * 60_000L;

    /**
     * 风控自愈：闲鱼进程活着但连续无原生 mtop 请求 → 判定被风控("访问被拒绝")
     * → 依次重启进程 / 切换网络 → 再重启。最多连续 3 次, 冷却 10 分钟。
     */
    /** v1.3.8 抢购自检: 广播给闲鱼进程, 让它检查今天是否已触发(错过也能补抢) */
    private void broadcastGrabSelfCheck() {
        try {
            android.content.Intent i = new android.content.Intent("caiyu.MTOP_CALL");
            i.setPackage("com.taobao.idlefish");
            i.putExtra("api", "__GRAB_CHECK__");
            getApplicationContext().sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    private void healRiskBlock() {
        try {
            if (!pingFish()) return;                 // 进程都没, 交给保活逻辑
            long now = System.currentTimeMillis();
            long last = lastMtopReqAt;
            if (last <= 0) return;                    // 还没有请求样本, 不判定
            long idle = now - last;
            if (idle < 8 * 60_000L) { healCount = 0; return; }   // 8 分钟内有请求 -> 正常
            if (now - lastHealAt < HEAL_COOLDOWN) return;         // 冷却中
            if (healCount >= 3) return;                            // 不超过 3 次
            lastHealAt = now;
            healCount++;
            updateNoti("检测到闲鱼无原生请求(疑似风控)，自愈中(" + healCount + "/3)");
            // ① 唤起闲鱼引擎(只用广播, 不拉前台窗口)
            //    v1.3.9: 原先用 startActivity 拉 HomeActivity, MIUI 会弹"闲鱼"权限管理页
            //             把菜鱼面板整个挡住 -> 改为广播, 由闲鱼进程内部自处理, 无后台窗口
            try {
                android.content.Intent i = new android.content.Intent("caiyu.MTOP_CALL");
                i.setPackage("com.taobao.idlefish");
                i.putExtra("api", "__ENGINE_ON__");
                getApplicationContext().sendBroadcast(i);
            } catch (Throwable ignored) {
            }
            // v1.3.9 不再拉前台: 闲鱼进程不在时只提示用户手动打开
            // (拉前台会触发 MIUI"后台弹出界面"权限页, 并反制限制本 App 窗口)
            try {
                if (!pingFish()) {
                    updateNoti("闲鱼进程不在 · 请手动打开闲鱼以恢复引擎");
                }
            } catch (Throwable ignored) {
            }
            try { Thread.sleep(8000); } catch (InterruptedException ignored) { return; }
            // ② 切换一次网络(流量/无线交替), 再重启一次
            try {
                boolean useData = (healCount % 2 == 1);
                if (useData) {
                    exec("svc wifi disable");
                    exec("svc data enable");
                } else {
                    exec("svc data disable");
                    exec("svc wifi enable");
                }
            } catch (Throwable ignored) {
            }
            try { Thread.sleep(6000); } catch (InterruptedException ignored) { return; }
            // v1.3.9 切网后不再拉前台(同上文)
        } catch (Throwable ignored) {
        }
    }

    /** 最近一次原生 mtop 请求时间(由 FishMtopHook 更新) */
    private static volatile long lastMtopReqAt = 0L;

    public static void noteMtopRequest() {
        lastMtopReqAt = System.currentTimeMillis();
    }

    /** 执行 shell 命令(root) */
    private void exec(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            p.waitFor();
        } catch (Throwable ignored) {
        }
    }

    /**
     * v1.3.9 后台定时保活: 改用 AlarmManager 单次调度(无常驻线程, 省内存省电)
     * 每轮执行完再排下一次; 开关关闭则不再排程。
     */
    private synchronized void startLoop() {
        if (running) return;
        running = true;
        scheduleNext(60_000L);   // 启动 1 分钟后再跑第一轮
    }

    /** 排下一次定时唤醒 */
    /** v1.3.11 每轮守护重注册闹钟(防被系统/重启清除) */
    private void rearmAlarm() {
        try {
            scheduleNext(15 * 60 * 1000L);
        } catch (Throwable ignored) { }
    }

    private void scheduleNext(long delayMs) {
        try {
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(
                    this, 7701, new android.content.Intent(this, RhGuardService.class)
                            .setAction("caiyu.GUARD_TICK"),
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT
                            | (android.os.Build.VERSION.SDK_INT >= 23
                            ? android.app.PendingIntent.FLAG_IMMUTABLE : 0));            android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(
                    android.content.Context.ALARM_SERVICE);
            if (am == null) return;
            long intervalMs = 2 * 60_000L;
            try {
                ConfigManager cfg = ConfigManager.load();
                if (cfg != null) intervalMs = Math.max(3, cfg.guardIntervalMin) * 60_000L;
            } catch (Throwable ignored) {
            }
            if (android.os.Build.VERSION.SDK_INT >= 19) {
                am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP,
                        System.currentTimeMillis() + delayMs, pi);
            } else {
                am.set(android.app.AlarmManager.RTC_WAKEUP,
                        System.currentTimeMillis() + delayMs, pi);
            }
        } catch (Throwable ignored) {
        }
    }

    /** AlarmManager 回调: 执行一轮守护(后台线程) */
    private void runGuardRound() {
        new Thread(() -> {
            try {
                ConfigManager cfg = ConfigManager.load();
                if (cfg != null && !cfg.guard) {
                    running = false;
                    RhGuardService.this.stopSelf();
                    return;
                }
                // v1.3.5 每轮同时保活菜鸟引擎（进程内直调任务+商城货架）
                try { wakeCainiao(); } catch (Throwable ignored) { }
                // 到点抢购预热: 提前 90 秒拉起引擎所在进程(不依赖 App 在前台)
                try { wakeForSchedule(); } catch (Throwable ignored) { }
                // 上下文保温: 进程在但上下文冷 → 每轮补一次预热
                try { warmIfCold(); } catch (Throwable ignored) { }
                // v1.3.7 风控自愈: 进程活着但长时间无原生请求 → 判定被限流, 自动重启/换网
                try { healRiskBlock(); } catch (Throwable ignored) { }
                // v1.3.8 抢购自检
                try { broadcastGrabSelfCheck(); } catch (Throwable ignored) { }
                // v1.3.11 上新预刷新+变更通知(场次前 10 分钟窗口内生效)
                try { RhExchange.preRefreshShelves(this); } catch (Throwable ignored) { }
                // v1.3.11 每轮重注册闹钟(保活加固)
                try { rearmAlarm(); } catch (Throwable ignored) { }
                boolean alive = pingFish();
                if (alive) {
                    updateNoti("闲鱼+菜鸟在线 · 引擎自动运行中");
                } else {
                    // v1.3.9 不再把闲鱼拉到前台(会触发 MIUI 后台弹窗权限, 并反制限制本 App 窗口)
                    // 只发广播唤起引擎; 进程确实不在时提示用户手动打开
                    wakeFish();
                    updateNoti("闲鱼进程不在 · 已唤醒引擎, 若仍无响应请手动打开闲鱼");
                }
            } catch (Throwable t) {
                // 忽略, 仍排下一次
            }
            // 本轮结束: 排下一次(无常驻线程)
            scheduleNext(0L);
        }, "rh-guard-round").start();
    }

    /** 上下文保温：给闲鱼/菜鸟各发一次预热广播（幂等、代价小） */
    private void warmIfCold() {
        try {
            execSu("am broadcast -a caiyu.MTOP_CALL --es api __WARM_UP__ -p com.taobao.idlefish");
            execSu("am broadcast -a caiyu.MTOP_CALL --es api __WARM_UP__ -p com.cainiao.wireless");
        } catch (Throwable ignored) {
        }
    }

    /**
     * v1.3.9 菜鸟引擎保活: 只发广播唤起引擎, 绝不把菜鸟 App 拉到前台
     * (拉前台会触发 MIUI"后台弹出界面"权限页, 且用户可见, 违背后台保活要求)
     */
    private boolean wakeCainiao() {
        try {
            boolean alive = pingCainiao();
            android.content.Intent i = new android.content.Intent("caiyu.MTOP_CALL");
            i.setPackage("com.cainiao.wireless");
            i.putExtra("api", "__ENGINE_ON__");
            getApplicationContext().sendBroadcast(i);
            de.robv.android.xposed.XposedBridge.log("[RewardHook] [guard] cainiao engine woken (alive=" + alive + ")");
            if (!alive) {
                // v1.3.9 静默拉起菜鸟(否则进程被杀 -> 菜鸟任务/商店不跑)
                try {
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try { execSu("am start -n com.cainiao.wireless/com.cainiao.wireless.thirdroute.OpenGuoGuoUrlActivity --activity-no-animation"); }
                            catch (Throwable ignored) { }
                            try { Thread.sleep(900L); } catch (InterruptedException ignored) { return; }
                            try { execSu("input keyevent KEYCODE_HOME"); } catch (Throwable ignored) { }
                        }
                    }, "rh-silent-cn").start();
                } catch (Throwable ignored) {
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 到点抢购预热：读取配置里的抢购时刻(到点前 90 秒内)，
     * 主动拉起目标 App —— 引擎随进程启动即可执行到点抢购(不再依赖 App 恰在前台)。
     */
    private void wakeForSchedule() {
        try {
            ConfigManager cfg = ConfigManager.load();
            if (cfg == null) return;
            long now = System.currentTimeMillis();
            String[] times = new String[]{cfg.rushTime, cfg.medalTime, cfg.parcelTime,
                    cfg.beanTime, cfg.oneCentTime};
            for (String hhmm : times) {
                if (hhmm == null || hhmm.trim().isEmpty()) continue;
                long at = todayAt(hhmm.trim());
                if (at <= 0) continue;
                long delta = at - now;
                // v1.3.7 提前 10 分钟蹲点(拉起+预热, 应用回后台, 引擎留在后台常驻)
                if (delta > 0 && delta <= 600_000L) {
                    long key = at / 60000L;
                    if (key == lastWarmKey) return;     // 同一场只蹲一次
                    lastWarmKey = key;
                    // 三段式：拉起进程 → 预热(把 mtopsdk 上下文热起来) → 到点执行
                    wakeFish();
                    wakeCainiao();
                    try { execSu("input keyevent KEYCODE_HOME"); } catch (Throwable ignored) { }
                    // 预热：给两个进程各发一次 __WARM_UP__（定向广播，进程在后台也能收到）
                    try { execSu("am broadcast -a caiyu.MTOP_CALL --es api __WARM_UP__ -p com.taobao.idlefish"); } catch (Throwable ignored) { }
                    try { execSu("am broadcast -a caiyu.MTOP_CALL --es api __WARM_UP__ -p com.cainiao.wireless"); } catch (Throwable ignored) { }
                    updateNoti("抢购蹲点 · 已拉起并预热 " + hhmm + "（应用在后台，引擎常驻）");
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 今天的 HH:mm 毫秒时间戳(北京时区), 非法返回 0 */
    private long todayAt(String hhmm) {
        try {
            String[] p = hhmm.split(":");
            if (p.length < 2) return 0;
            int h = Integer.parseInt(p[0].trim());
            int m = Integer.parseInt(p[1].trim());
            java.util.Calendar c = java.util.Calendar.getInstance(
                    java.util.TimeZone.getTimeZone("Asia/Shanghai"));
            c.set(java.util.Calendar.HOUR_OF_DAY, h);
            c.set(java.util.Calendar.MINUTE, m);
            c.set(java.util.Calendar.SECOND, 0);
            c.set(java.util.Calendar.MILLISECOND, 0);
            return c.getTimeInMillis();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** PING 报告服务（闲鱼活着即通） */
    /** 菜鸟进程是否在(轻量判断, 不发请求) */
    private boolean pingCainiao() {
        try {
            java.io.File d = new java.io.File("/proc");
            java.io.File[] fs = d.listFiles();
            if (fs == null) return false;
            for (java.io.File f : fs) {
                String n = f.getName();
                if (!n.matches("\\d+")) continue;
                try {
                    java.io.File c = new java.io.File(f, "cmdline");
                    if (!c.exists()) continue;
                    java.io.FileInputStream in = new java.io.FileInputStream(c);
                    byte[] b = new byte[256];
                    int k = in.read(b);
                    in.close();
                    if (k <= 0) continue;
                    String cl = new String(b, 0, k);
                    if (cl.contains("com.cainiao.wireless")) return true;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean pingFish() {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", RhUser.port()), 4000);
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
    /**
     * v1.3.9 闲鱼引擎保活: 只发广播唤起引擎, 不拉前台
     */
    private boolean wakeFish() {
        try {
            boolean alive = pingFish();
            android.content.Intent i = new android.content.Intent("caiyu.MTOP_CALL");
            i.setPackage("com.taobao.idlefish");
            i.putExtra("api", "__ENGINE_ON__");
            getApplicationContext().sendBroadcast(i);
            de.robv.android.xposed.XposedBridge.log("[RewardHook] [guard] idlefish engine woken (alive=" + alive + ")");
            // v1.3.9 进程不在时: 静默拉起(拉起后 0.8s 回桌面), 保证引擎进程活着
            //   完全不拉前台 -> 进程会被 MIUI 杀掉 -> 引擎不在 -> 任务/抢购都不跑
            if (!alive) {
                silentBringUp("com.taobao.idlefish", "com.taobao.idlefish.appbase.HomeActivity");
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 静默拉起目标 App 的首页: root am start --activity-no-animation, 之后立即回桌面 */
    private void silentBringUp(final String pkg, final String cls) {
        try {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        execSu("am start -n " + pkg + "/" + cls + " --activity-no-animation");
                    } catch (Throwable ignored) {
                    }
                    try { Thread.sleep(900L); } catch (InterruptedException ignored) { return; }
                    try { execSu("input keyevent KEYCODE_HOME"); } catch (Throwable ignored) { }
                }
            }, "rh-silent-up").start();
        } catch (Throwable ignored) {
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
