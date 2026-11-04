package caiyu.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * v1.1.9 会员任务引擎（RhOlivertask）：
 * 「我的 → 闲鱼会员 → 做任务涨经验值」四条任务的纯协议实现。
 *
 * 链路（2026-10-25 实测，activityId=102178）：
 *   1. mtop.taobao.idle.oliver.show                     v2.0  拉任务列表 + activityDO.asac
 *   2. mtop.taobao.idle.cube.task.trigger               v1.0  上报完成（ACCEPTED → AWARD）
 *      {"activityId":"102178","idempotentKey":<毫秒戳>,"taskInstanceId":<id>}
 *   3. mtop.taobao.idle.joy.community.activity.task.award v1.0 领经验（AWARD → COMPLETE）
 *      {"activityId":"102178","asac":"<show下发>","awardIndexList":"1","taskId":<同 taskInstanceId>}
 *
 * 服务端不校验 visit_task / click_task 的真实访问行为，trigger 只认 activityId + taskInstanceId，
 * 因此四个任务可全自动拿下（实测 +900 经验 = 300+200+200+200）。
 * 每日 0 点重置（NATURAL_DAY / refreshCycleType=3）。
 *
 * 幂等：重复 trigger 返回 SUCCESS 但不改状态；重复 award 返回
 * FAIL_BIZ_ACTIVITY_TASK_CANNOT_AWARD（服务端拦重复领取）。
 */
public final class RhOlivertask {

    /** 闲鱼会员经验值活动 ID（2026-10-25 抓包值；活动换 ID 时改这里） */
    public static final String ACTIVITY_ID = "102178";

    /* ---------- 每日 500 经验（会员页顶部气泡） ----------
     * 与下面 4 个任务是**两套体系**：H5 点气泡实测落到的接口是
     *   mtop.idle.user.level.exp.fetch v1.0  body = {"expId":1,"expType":2}
     * 领完气泡文案变「明天来」，通关进度 +500（实测 133850 → 134350）。
     * 它走 user.level，不吃 oliver 的 activityId/asac —— 所以 4 个任务全 COMPLETE、
     * isDoneToday=true 的时候，这一项**照样还能领**，闸门必须独立，不能挂在任务链里。
     */
    static final String API_DAILY_EXP = "mtop.idle.user.level.exp.fetch";
    static final String DAILY_EXP_BODY = "{\"expId\":1,\"expType\":2}";
    /** 每日经验领取标记（毫秒失效时刻），与 DONE_FILE 分开存 */
    static final String EXP_FILE = "rh_oliver_exp.txt";

    private RhOlivertask() {}

    /**
     * 打开闲鱼自动跑一次：开关 oliverTask=true 且今日未完成时延迟 45s 触发。
     * 与鱼塘任务错开 5s，避免两套引擎同时抢 mtop 通道。
     *
     * 判定只看「完成标记」（isDoneToday），不再看 rh_oliver_date.txt ——
     * 旧的日期标记是在线程里无条件写的，请求失败也会把当天记成已跑，
     * 结果 date 挡着不进引擎、done 又永远写不出来，当天彻底死锁（MIX 3 实测）。
     */
    public static void autoRunDaily(final Context ctx) {
        step("daily entry ctx=" + (ctx == null ? "null" : "ok"));
        try {
            // 仅主进程（分身/插件进程不参与）
            String proc = null;
            try {
                proc = (String) android.app.Application.class.getMethod("getProcessName").invoke(null);
            } catch (Throwable ignored) {
            }
            if (proc != null && proc.contains(":")) return;

            boolean on;
            try {
                ConfigManager cfg = ConfigManager.load();
                on = cfg == null || cfg.oliverTask;
            } catch (Throwable t) {
                on = true; // 配置读失败按默认开
            }
            if (!on) {
                step("daily disabled by config");
                return;
            }

            // 已完成标记还在有效期内：不用等 45s 白跑一趟
            if (isDoneToday(ctx)) {
                step("daily already done today");
                return;
            }

            // 熔断：同一天自动尝试 N 次还没成就不再自动跑，避免每进一次 App 打一轮接口
            final int tries = bumpTry(ctx);
            if (tries > MAX_AUTO_TRY) {
                step("daily give up tries=" + tries
                        + " (手动点击仍可执行)");
                return;
            }

            step("daily scheduled in 45s try=" + tries);
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(45000);
                        String rep = RhOlivertask.run(ctx);
                        step("daily run returned try=" + tries); RhFileLog.write("[oliver] auto-run done(try " + tries + "): "
                                + (rep == null ? "null" : rep.replace('\n', ' ')));
                        // 只有真跑完（done 标记落了）才算数；没完成就留给下次进 App 重试，
                        // 不写任何「今日已跑」的记账文件 —— 那正是之前死锁的来源
                        if (isDoneToday(ctx)) {
                            RhFileLog.write("[oliver] auto-run completed, done mark valid");
                        } else {
                            RhFileLog.write("[oliver] auto-run incomplete, will retry on next launch");
                        }
                    } catch (Throwable t) {
                        RhFileLog.write("[oliver] auto-run fail: " + t);
                    }
                }
            }, "rh-oliver-auto").start();
        } catch (Throwable t) {
            RhFileLog.write("[oliver] autoRunDaily err: " + t);
        }
    }

    /** 自动尝试计数字（格式：yyyyMMdd 次数），跨天自动归零 */
    /** v1.3.14 逐步打点(定位卡点) */
    private static void step(String msg) {
        try { de.robv.android.xposed.XposedBridge.log("[RewardHook] [oliver-step] " + msg); } catch (Throwable ignored) { }
        try { RhFileLog.write("[oliver-step] " + msg); } catch (Throwable ignored) { }
    }

    private static final String TRY_FILE = "rh_oliver_try.txt";
    /** 同一天最多自动尝试次数，超过转人工 */
    private static final int MAX_AUTO_TRY = 8;

    private static int bumpTry(Context ctx) {
        java.io.File f = new java.io.File(rhDir(ctx), TRY_FILE);
        String today = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
                .format(new java.util.Date());
        int n = 0;
        try {
            if (f.exists()) {
                String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8").trim();
                int sp = s.indexOf(' ');
                // 只有同一日期才沿用计数，跨天从 0 起
                if (sp > 0 && today.equals(s.substring(0, sp))) {
                    n = Integer.parseInt(s.substring(sp + 1).trim());
                }
            }
        } catch (Throwable ignored) {
        }
        n++;
        try {
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(today + " " + n);
            w.close();
        } catch (Throwable t) {
            RhFileLog.write("[oliver] bumpTry write fail: " + t);
        }
        return n;
    }

    /** 运行时状态目录：优先 filesDir，取不到退回硬编码路径 */
    private static java.io.File rhDir(Context ctx) {
        java.io.File dir = null;
        try {
            dir = ctx.getFilesDir();
        } catch (Throwable ignored) {
        }
        return dir != null ? dir : new java.io.File("/data/data/com.taobao.idlefish/files");
    }

    /**
     * 每日经验自动领取入口：与 autoRunDaily 平行，**不受 4 个任务完成状态影响**。
     * 延迟 20s（任务链 45s 才启动，中间留空档，避免两路同时抢 mtop 通道）。
     */
    public static void autoRunDailyExp(final Context ctx) {
        // OLIVER_ENTRY_LOG: 入口先留痕, 便于确认是否被调度
        try { RhFileLog.write("[oliver-exp] autoRunDailyExp entry"); } catch (Throwable ignored) { }
        try {
            // 仅主进程
            String proc = null;
            try {
                proc = (String) android.app.Application.class.getMethod("getProcessName").invoke(null);
            } catch (Throwable ignored) {
            }
            if (proc != null && proc.contains(":")) return;

            // 开关沿用 oliverTask（同一个「会员任务」功能，不额外加 UI）
            boolean on = true;
            try {
                ConfigManager cfg = ConfigManager.load();
                if (cfg != null) on = cfg.oliverTask;
            } catch (Throwable ignored) {
            }
            if (!on) {
                step("exp disabled by config");
                return;
            }
            if (isExpDoneToday(ctx)) {
                step("exp already claimed today");
                return;
            }

            RhFileLog.write("[oliver-exp] scheduled in 20s");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(20000);
                        RhFileLog.write("[oliver-exp] " + claimDailyExp(ctx));
                    } catch (Throwable t) {
                        RhFileLog.write("[oliver-exp] fail: " + t);
                    }
                }
            }, "rh-oliver-exp").start();
        } catch (Throwable t) {
            RhFileLog.write("[oliver-exp] autoRunDailyExp err: " + t);
        }
    }

    /**
     * 真领一次，返回一行结果文本（写进运行日志 + 报告）。
     *
     * 回包现状（2026-10-26 实测）：这条链的回包不走 mtopsdk 的 MtopFinishEvent，
     * 我们的响应捕获（FishMtopHook 的 finish 事件 hook）管不到，callAndWait 大概率拿 null。
     * 所以按「已发出即记账」处理 —— 接口本身幂等，已领再打只会返回已领错误，一天一次不会重复加经验。
     * 万一哪天拿到回包且 ret 不含 SUCCESS，则不落标记，下次进 App 再试。
     */
    static String claimDailyExp(Context ctx) {
        String body;
        try {
            body = RhPondTask.callAndWait(ctx, API_DAILY_EXP, "1.0", DAILY_EXP_BODY, "expfetch", 3500);
        } catch (Throwable t) {
            return "callAndWait 异常，不记账：" + t;
        }
        if (body != null && body.length() > 0) {
            if (body.indexOf("SUCCESS") < 0) {
                return "回包未成功，不记账，下次再试 -> " + head(body, 180);
            }
            markExpDone(ctx);
            return "领取成功 +500 经验 -> " + head(body, 180);
        }
        // 无回包：请求已由 direct 通道发出（日志 [direct] sent 可查），按已领记账
        markExpDone(ctx);
        return "已发送 " + API_DAILY_EXP + " " + DAILY_EXP_BODY
                + "（该接口回包不在捕获通道内，按已领取记账）";
    }

    private static String head(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    private static java.io.File expFile(Context ctx) {
        return new java.io.File(rhDir(ctx), EXP_FILE);
    }

    /** 每日经验今日是否已领（标记过期或读坏一律当未领，最多多打一次幂等接口） */
    static boolean isExpDoneToday(Context ctx) {
        try {
            java.io.File f = expFile(ctx);
            if (!f.exists() || f.length() == 0) return false;
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f));
            String line = br.readLine();
            br.close();
            if (line == null) return false;
            long until = Long.parseLong(line.trim());
            return System.currentTimeMillis() < until;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void markExpDone(Context ctx) {
        try {
            java.io.File f = expFile(ctx);
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(String.valueOf(nextMidnight()));
            w.close();
        } catch (Throwable t) {
            RhFileLog.write("[oliver-exp] mark write fail: " + t);
        }
    }

    /**
     * 并发闸门：oliver.show 被并发调用时服务端会回 208B 非 JSON（限流页），
     * 一次连点就能把整轮跑废。同一时刻只放行一轮。
     */
    private static final java.util.concurrent.atomic.AtomicBoolean RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 完成标记文件名：内容为「失效时刻」毫秒戳（次日 0 点），过点即自动失效 */
    private static final String DONE_FILE = "rh_oliver_done.txt";

    private static java.io.File doneFile(Context ctx) {
        return new java.io.File(rhDir(ctx), DONE_FILE);
    }

    /** 次日 0 点的毫秒戳：这就是「今晚 12 点」这条线的精确位置 */
    private static long nextMidnight() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.add(java.util.Calendar.DAY_OF_MONTH, 1);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /**
     * 今日是否已全部完成。标记读坏/读不到一律当「未完成」——
     * 宁可多跑一次（服务端会拦重复领取），也不能把没做完的当成做完了。
     */
    public static boolean isDoneToday(Context ctx) {
        try {
            java.io.File f = doneFile(ctx);
            if (!f.exists()) return false;
            String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8").trim();
            long deadline = Long.parseLong(s);
            return System.currentTimeMillis() < deadline;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 打完成标记：先写 .tmp 再 rename，避免写一半掉电留下坏文件 */
    private static void markDoneToday(Context ctx) {
        try {
            long deadline = nextMidnight();
            java.io.File f = doneFile(ctx);
            java.io.File tmp = new java.io.File(f.getParentFile(), DONE_FILE + ".tmp");
            java.io.FileWriter w = new java.io.FileWriter(tmp, false);
            w.write(String.valueOf(deadline));
            w.flush();
            w.close();
            if (f.exists()) f.delete();
            if (!tmp.renameTo(f)) {
                java.io.FileWriter w2 = new java.io.FileWriter(f, false);
                w2.write(String.valueOf(deadline));
                w2.flush();
                w2.close();
            }
            RhFileLog.write("[oliver] DONE mark set, valid until "
                    + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                            java.util.Locale.CHINA).format(new java.util.Date(deadline)));
        } catch (Throwable t) {
            RhFileLog.write("[oliver] markDone fail: " + t);
        }
    }

    /** 供 OLIVER_STATE 指令查询：DONE <失效毫秒> / TODO */
    public static String stateText(Context ctx) {
        try {
            java.io.File f = doneFile(ctx);
            if (isDoneToday(ctx)) {
                String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8").trim();
                return "DONE " + s;
            }
            return "TODO";
        } catch (Throwable t) {
            return "TODO";
        }
    }

    /** 后台线程调用；返回报告全文（同时写 rh_tasks_oliver.txt） */
    /** OLIVER_LOCK_TTL: 上一轮开始时间(用于锁超时释放) */
    private static volatile long runStartedAt = 0L;
    private static final long RUN_TTL_MS = 5 * 60 * 1000L;

    /** OLIVER_TITLE_FALLBACK: 服务端返回"无结果"的任务数 */
    private static volatile int noResult = 0;


    /** OLIVER_OPEN_PAGE: 借壳打开闲鱼会员页(让 App 自己跑会员任务, 带真签名) */
    private static void openMemberPage(android.content.Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent();
            i.setComponent(new android.content.ComponentName("com.taobao.idlefish",
                    "com.taobao.idlefish.maincontainer.activity.MainActivity"));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
            ctx.startActivity(i);
        } catch (Throwable t) {
            step("open member page fail: " + t);
        }
    }


    /** v1.3.14 逐条定位: 只跑指定 taskInstanceId 的一条会员任务, 返回单行结果 */
    public static String runSingleTask(Context ctx, String taskId) {
        try {
            String body = ApiDirect.sendWaitDirect(ctx.getClassLoader(), "mtop.taobao.idle.oliver.show", "2.0",
                    "{\"activityId\":\"102178\",\"needBenefits\":true,\"needHadWin\":false,"
                            + "\"showEmptyInventory\":false,\"withInventoryDetail\":false}", 15000L);
            org.json.JSONObject o = parse(body);
            if (o == null) return "列表无响应";
            org.json.JSONArray tl = o.getJSONObject("data").optJSONArray("taskList");
            if (tl == null) return "列表无 taskList";
            for (int i = 0; i < tl.length(); i++) {
                org.json.JSONObject it = tl.optJSONObject(i);
                if (it == null) continue;
                String tid = it.optString("taskInstanceId", "");
                if (!tid.equals(taskId)) continue;
                String title = "";
                try { title = it.getJSONObject("materialDTO").optString("title", ""); } catch (Throwable ignored) { }
                String st = it.optString("idleTaskStatus", "");
                int exp = it.optJSONObject("extend") == null ? 0
                        : it.getJSONObject("extend").optInt("expNumber", 0);
                org.json.JSONObject d = new org.json.JSONObject();
                d.put("activityId", "102178");
                d.put("idempotentKey", System.currentTimeMillis());
                d.put("taskInstanceId", Long.parseLong(tid));
                String xs = ApiDirect.sendViaXmcSync(ctx.getClassLoader(),
                        "mtop.taobao.idle.cube.task.trigger", "1.0", d.toString(), 15000L);
                if (xs == null) {
                    xs = ApiDirect.sendWaitDirect(ctx.getClassLoader(),
                            "mtop.taobao.idle.cube.task.trigger", "1.0", d.toString(), 12000L);
                }
                return "[" + tid + "|" + title + "|st=" + st + "|exp=" + exp + "] 上报->"
                        + (xs == null ? "无响应" : (xs.length() > 180 ? xs.substring(0, 180) : xs));
            }
            return "未找到 taskInstanceId=" + taskId;
        } catch (Throwable t) {
            return "异常: " + t;
        }
    }

    public static String run(Context ctx) {
        noResult = 0;   // OLIVER_TITLE_FALLBACK: 服务端返回"无结果"的任务数
        // OLIVER_LOCK_TTL: 上一轮超过 5 分钟视为卡死, 强制接管(否则手动触发永远被挡)
        boolean locked = !RUNNING.compareAndSet(false, true);
        if (locked) {
            long st = runStartedAt;
            if (st > 0 && System.currentTimeMillis() - st > RUN_TTL_MS) {
                RUNNING.set(false);
                locked = !RUNNING.compareAndSet(false, true);
                step("lock timeout, take over");
            }
        }
        if (locked) {
            // OLIVER_WAIT_LOCK: 手动触发时等上一轮跑完(最多 120s), 而不是直接跳过
            long waitEnd = System.currentTimeMillis() + 120000L;
            while (RUNNING.get() && System.currentTimeMillis() < waitEnd) {
                try { Thread.sleep(1500L); } catch (Throwable ignored) { }
            }
            if (RUNNING.get()) {
                RhFileLog.write("[oliver] skipped: previous run still in progress");
                return "🏅 会员任务报告 " + now()
                        + "\n[!] 上一轮仍在执行，等待超时后跳过（避免并发触发接口限流）\n";
            }
            locked = !RUNNING.compareAndSet(false, true);
            if (locked) {
                RhFileLog.write("[oliver] skipped: previous run still in progress");
                return "🏅 会员任务报告 " + now()
                        + "\n[!] 上一轮仍在执行，本次跳过（避免并发触发接口限流）\n";
            }
        }
        try {
            runStartedAt = System.currentTimeMillis();
            return runInner(ctx);
        } finally {
            RUNNING.set(false);
            runStartedAt = 0L;
        }
    }

    /** 引擎主体：串行执行，外部不得并发调用 */
    private static String runInner(Context ctx) {
        long t0 = System.currentTimeMillis();
        RhReport sb = new RhReport();
        sb.append("🏅 会员任务报告 ").append(now()).append('\n');

        // 每日经验与 4 个任务是两套体系：任务全做完也要领，所以必须放在 isDoneToday 闸门之前
        try {
            if (!isExpDoneToday(ctx)) {
                sb.append("[0] 每日经验 ").append(claimDailyExp(ctx)).append('\n');
            }
        } catch (Throwable t) {
            sb.append("[0] 每日经验异常：").append(t).append('\n');
        }

        // 进引擎前的第一道闸：本地已完成标记还在有效期内，连 show 都不用打
        if (isDoneToday(ctx)) {
            sb.append("[0] 今日任务已完成，跳过（次日 0 点重置）\n");
            RhFileLog.write("[oliver] run skipped: done mark still valid");
            finish(ctx, sb, t0);
            return sb.toString();
        }

        /* ---------- 1. 任务列表 + asac ---------- */
        step("run enter");
        JSONObject showJson = parse(show(ctx));
        step("show len=" + (showJson == null ? -1 : showJson.toString().length()));
        JSONArray tasks = null;
        String asac = "";
        int nAward = 0, nAcc = 0, nComp = 0;
        if (showJson != null) {
            try {
                JSONObject data = showJson.getJSONObject("data");
                tasks = data.optJSONArray("taskList");
                JSONObject act = data.optJSONObject("activityDO");
                if (act != null) asac = act.optString("asac", "");
                if (tasks != null) {
                    for (int i = 0; i < tasks.length(); i++) {
                        String st = tasks.getJSONObject(i).optString("idleTaskStatus");
                        if ("AWARD".equals(st)) nAward++;
                        else if ("ACCEPTED".equals(st)) nAcc++;
                        else if ("COMPLETE".equals(st)) nComp++;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (tasks == null) {
            sb.append("[1] 任务列表拉取失败（响应非 JSON / 活动未下发；并发或限流时常见，隔 1 分钟再点一次）\n");
            finish(ctx, sb, t0);
            return sb.toString();
        }
        sb.append("[1] 任务 ").append(tasks.length()).append(" 个（未完成=").append(nAcc)
                .append(" 待领=").append(nAward).append(" 已完成=").append(nComp)
                .append("）asac=").append(asac.length() > 0 ? asac : "(缺失)").append('\n');

        // 服务端口径已经是「全部 COMPLETE」：今天没活可干，直接落标记，后面 12 点前都不再进来
        if (tasks.length() > 0 && nComp == tasks.length()) {
            markDoneToday(ctx);
            sb.append("[1] 服务端显示全部完成 → 打完成标记，今晚 12 点前不再执行\n");
            finish(ctx, sb, t0);
            return sb.toString();
        }

        if (asac.length() == 0) {
            sb.append("  ! 没取到 asac，领奖会失败，本轮终止\n");
            finish(ctx, sb, t0);
            return sb.toString();
        }

        /* ---------- 1b. 用 queryolivertasklist 按标题补齐 deliveryId/groupId ----------
         * 官方链路(小黄鱼源码 API_TRIGGER=uploadolivertasktrigger)需要 deliveryId/groupId,
         * oliver.show 的 taskList 里没有 -> 从场景任务列表(sceneId=496)按标题对齐补齐 */
        java.util.HashMap<String, String[]> sceneMap = new java.util.HashMap<>();
        try {
            // SHARED_CALLER: 用已验证可通的调用器
            JSONObject so = FishTaskAuto.callApiShared("mtop.taobao.idle.task.queryolivertasklist",
                    "1.0", "{\"sceneId\":496}", "sceneList");
            if (so != null) {
                JSONArray stl = so.getJSONObject("data").optJSONArray("taskList");
                if (stl != null) {
                    for (int i = 0; i < stl.length(); i++) {
                        JSONObject it = stl.getJSONObject(i);
                        // OLIVER_TITLE_FALLBACK: 标题可能不在 materialDTO.title, 多字段兜底
                        String tt = "";
                        try {
                            org.json.JSONObject md = it.optJSONObject("materialDTO");
                            if (md != null) {
                                tt = md.optString("title", "");
                                if (tt.length() == 0) tt = md.optString("name", "");
                                if (tt.length() == 0) tt = md.optString("desc", "");
                                if (tt.length() == 0) tt = md.optString("materialName", "");
                            }
                        } catch (Throwable ignored) { }
                        if (tt.length() == 0) tt = it.optString("title", "");
                        if (tt.length() == 0) tt = it.optString("taskName", "");
                        if (tt.length() == 0) continue;
                        sceneMap.put(tt, new String[]{
                                it.optString("deliveryId", ""), it.optString("groupId", ""),
                                it.optString("sceneId", "496")});
                    }
                }
            }
            step("sceneMap size=" + sceneMap.size());
        } catch (Throwable ignored) {
        }
        if (tasks != null && sceneMap.size() > 0) {
            for (int i = 0; i < tasks.length(); i++) {
                try {
                    JSONObject it = tasks.getJSONObject(i);
                    String tt = "";
                    try { tt = it.getJSONObject("materialDTO").optString("title", ""); } catch (Throwable ignored) { }
                    String[] sc = sceneMap.get(tt);
                    if (sc == null) {
                        // 模糊匹配: 标题互相包含(官方两端标题可能不同)
                        java.util.Iterator<String> kit = sceneMap.keySet().iterator();
                        while (kit.hasNext()) {
                            String k2 = kit.next();
                            if (tt.length() > 0 && k2.length() > 0
                                    && (tt.contains(k2) || k2.contains(tt))) {
                                sc = sceneMap.get(k2);
                                step("fuzzy match '" + tt + "' -> '" + k2 + "'");
                                break;
                            }
                        }
                    }
                    if (sc == null) continue;
                    if (it.optString("deliveryId", "").length() == 0 && sc[0].length() > 0) {
                        it.put("deliveryId", sc[0]);
                    }
                    if (it.optString("groupId", "").length() == 0 && sc[1].length() > 0) {
                        it.put("groupId", sc[1]);
                    }
                    if (it.optString("sceneId", "").length() == 0 && sc[2].length() > 0) {
                        it.put("sceneId", sc[2]);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        /* ---------- 2. 逐个任务：trigger（如需）→ award ---------- */
        int okTrigger = 0, failTrigger = 0, okAward = 0, failAward = 0, expGain = 0;
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t;
            try {
                t = tasks.getJSONObject(i);
            } catch (Throwable e) {
                continue;
            }
            String st = t.optString("idleTaskStatus");
            if ("COMPLETE".equals(st)) continue;

            String tid = t.optString("taskInstanceId");
            String title = "";
            int exp = 0;
            try {
                title = t.getJSONObject("materialDTO").optString("title", "");
            } catch (Throwable ignored) {
            }
            try {
                exp = Integer.parseInt(t.getJSONObject("extend").optString("expNumber", "0"));
            } catch (Throwable ignored) {
            }
            step("task " + tid + " " + title + " st=" + st);
            sb.append("领取奖励 🌾 获取[").append(title).append("] +").append(exp)
                    .append("g ").append(st).append('\n');

            /* 2a. ACCEPTED → trigger 上报 */
            if ("ACCEPTED".equals(st)) {
                try {
                    JSONObject d = new JSONObject();
                    d.put("activityId", ACTIVITY_ID);
                    // idempotentKey：客户端毫秒戳，服务端不校验；按任务序号 +i 保证互不相同
                    // OLIVER_DIRECT_FIRST: 幂等键用纯毫秒戳(官方口径), 保证每次都不同
                    d.put("idempotentKey", System.currentTimeMillis());
                    d.put("taskInstanceId", Long.parseLong(tid));
                    JSONObject rj = null;
                    boolean ok = false;
                    boolean upOk = false;
                    // OLIVER_TRIGGER_ORDER: 先走 uploadolivertasktrigger(官方链路, 已验证可通)
                    try {
                        String did0 = t.optString("deliveryId", "");
                        String gid0 = t.optString("groupId", "");
                        if (did0.length() > 0 && gid0.length() > 0) {
                            JSONObject ud0 = new JSONObject();
                            ud0.put("deliveryId", did0);
                            ud0.put("groupId", gid0);
                            ud0.put("idleTaskStatus", "0");
                            ud0.put("sceneId", t.optString("sceneId", "496"));
                            for (int tn0 = 0; tn0 < 2 && !ok; tn0++) {
                                if (tn0 > 0) sleep(1500);
                                // BORROW_UPLOAD: 直调拿不到响应 -> 借壳(宿主 App 带真签名)
                                JSONObject r0 = null;
                                try {
                                    String bb = FishMtopHook.borrowCall(ctx,
                                            "mtop.taobao.idle.task.uploadolivertasktrigger", "1.0",
                                            ud0.toString(), 10000L);
                                    if (bb != null && bb.length() > 8) r0 = parse(bb);
                                } catch (Throwable ignored) {
                                }
                                if (r0 == null || !hasSuccess(r0)) {
                                    r0 = FishTaskAuto.callApiShared(
                                            "mtop.taobao.idle.task.uploadolivertasktrigger", "1.0",
                                            ud0.toString(), "uploadtrigger");
                                }
                                if (r0 != null && hasSuccess(r0)) { ok = true; rj = r0; upOk = true; }
                            }
                            step("uploadtrigger ok=" + ok + " tid=" + tid);
                        }
                    } catch (Throwable ignored) {
                    }
                    // v1.3.13 串行重试: 4 条会员任务连发会被服务端限流(回非 JSON 限流页),
                    //   每次间隔 2s 最多 3 次; 只有拿到 SUCCESS 才算上报成功(不拿旧响应冒充)
                    // OLIVER_OPEN_PAGE: 直调不被服务端接受(签名源不同),
                    //   改为借壳打开闲鱼会员页, 让 App 自己发这些任务(带真签名), 我们只收结果
                    if (!ok) {
                        try { openMemberPage(ctx); } catch (Throwable ignored) { }
                        try { Thread.sleep(9000L); } catch (Throwable ignored) { }
                        // App 自己跑完后, 从官方捕获的响应里看状态变化
                        try {
                            String cap = FishMtopHook.readOfficialResp("mtop.taobao.idle.oliver.show");
                            if (cap != null && cap.length() > 100) {
                                int done2 = 0;
                                org.json.JSONObject co = new org.json.JSONObject(cap);
                                org.json.JSONObject cd = co.optJSONObject("data");
                                org.json.JSONArray ct = cd == null ? null : cd.optJSONArray("taskList");
                                if (ct != null) {
                                    for (int q = 0; q < ct.length(); q++) {
                                        org.json.JSONObject it = ct.optJSONObject(q);
                                        if (it != null && "COMPLETE".equals(it.optString("idleTaskStatus"))) done2++;
                                    }
                                }
                                sb.append("     [借壳] 打开会员页后官方已完成 ").append(done2)
                                        .append(" 个任务\n");
                            }
                        } catch (Throwable ignored) { }
                    }
                    for (int tryN = 0; tryN < 3 && !ok; tryN++) {
                        if (tryN > 0) {
                            sleep(2000);
                        }
                        // BORROW_TRIGGER: 该接口直调拿不到响应(宿主签名), 改借壳:
                        //   让宿主 App 自己的请求被改写成 cube.task.trigger(带真签名)
                        // OLIVER_USE_XMC_SYNC: 照抄 小黄鱼 v1.2.6 的高层协议栈同步通道
                        //   (getParam->putAll->paramMap + asac 头 + send(payload, Cb) 回调取响应)
                        String xs = null;
                        try {
                            xs = ApiDirect.sendViaXmcSync(ctx.getClassLoader(),
                                    "mtop.taobao.idle.cube.task.trigger", "1.0", d.toString(), 15000L);
                        } catch (Throwable ignored) {
                        }
                        if (xs != null && xs.length() > 8) {
                            rj = parse(xs);
                        } else {
                            // OLIVER_DIRECT_FIRST: 回退 直调(响应落在 rh_direct_<api>.json)
                            rj = FishTaskAuto.callApiShared("mtop.taobao.idle.cube.task.trigger",
                                    "1.0", d.toString(), "trigger");
                        }
                        if (rj == null || rj.length() < 8) {
                            // 直调无响应 -> 再借壳(让宿主带真签名发一次)
                            try {
                                String bodyT = FishMtopHook.borrowCall(ctx,
                                        "mtop.taobao.idle.cube.task.trigger", "1.0", d.toString(), 10000L);
                                if (bodyT != null && bodyT.length() > 8) rj = parse(bodyT);
                            } catch (Throwable ignored) {
                            }
                        }
                        ok = rj != null && hasSuccess(rj);
                    }
                    step("cube trigger ok=" + ok + " noResult=" + noResult + " tid=" + tid);
                    if (!ok) {
                        // OLIVER_UPLOAD_TRIGGER: cube.task.trigger 无响应时改用
                        //   uploadolivertasktrigger(与闲鱼币任务同一条已验证可通的链路)
                        //   参数: {deliveryId, groupId, idleTaskStatus:"0", sceneId:"496"}
                        try {
                            String did = t.optString("deliveryId", "");
                            String gid = t.optString("groupId", "");
                            String sid = t.optString("sceneId", "496");
                            if (did.length() > 0 && gid.length() > 0) {
                                JSONObject ud = new JSONObject();
                                ud.put("deliveryId", did);
                                ud.put("groupId", gid);
                                ud.put("idleTaskStatus", "0");
                                ud.put("sceneId", sid.length() > 0 ? sid : "496");
                                for (int tryN2 = 0; tryN2 < 2 && !ok; tryN2++) {
                                    if (tryN2 > 0) sleep(1500);
                                    JSONObject rj2 = parse(RhPondTask.callAndWait(ctx,
                                            "mtop.taobao.idle.task.uploadolivertasktrigger", "1.0",
                                            ud.toString(), "uploadtrigger", 6000));
                                    if (rj2 != null && hasSuccess(rj2)) {
                                        ok = true;
                                        rj = rj2;
                                    }
                                }
                                if (ok) {
                                    sb.append("     记录 🌾 上报[").append(title).append("] 已完成\n");
                                    upOk = true;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    if (ok) {
                        okTrigger++;
                        if (!upOk) {
                            sb.append("     记录 🌾 上报[").append(title).append("] 已完成\n");
                        }
                    } else {
                        failTrigger++;
                        sb.append("     ✗ 上报失败 ").append(briefRet(rj)).append('\n');
                        sleep(1200);
                        continue; // 没到 AWARD 就不领奖
                    }
                } catch (Throwable e) {
                    failTrigger++;
                    sb.append("     ! 上报异常 ").append(e).append('\n');
                    continue;
                }
                sleep(900);
            }

            /* 2b. AWARD → 领经验: 先 getolivertaskbenefit(已验证可通), 再 joy award */
            try {
                String didB = t.optString("deliveryId", "");
                if (didB.length() > 0) {
                    JSONObject bd = new JSONObject();
                    bd.put("deliveryId", didB);
                    bd.put("sceneId", t.optString("sceneId", "496"));
                    JSONObject bj = null;
                    try {
                        String bb2 = FishMtopHook.borrowCall(ctx,
                                "mtop.taobao.idle.task.getolivertaskbenefit", "1.0",
                                bd.toString(), 9000L);
                        if (bb2 != null && bb2.length() > 8) bj = parse(bb2);
                    } catch (Throwable ignored) {
                    }
                    if (bj == null || !hasSuccess(bj)) {
                        bj = FishTaskAuto.callApiShared(
                                "mtop.taobao.idle.task.getolivertaskbenefit", "1.0",
                                bd.toString(), "benefit");
                    }
                    if (bj != null && hasSuccess(bj)) {
                        okAward++;
                        int gotB = exp;
                        try {
                            org.json.JSONObject td = bj.getJSONObject("data").optJSONObject("taskDTO");
                            if (td != null && td.optJSONObject("extend") != null) {
                                gotB = Integer.parseInt(td.getJSONObject("extend")
                                        .optString("expNumber", String.valueOf(exp)));
                            }
                        } catch (Throwable ignored) {
                        }
                        expGain += gotB;
                        step("benefit ok tid=" + tid + " +" + gotB);
                        sb.append("     领取奖励 🌾 获取[").append(title).append("] +")
                                .append(gotB).append("g\n");
                        sleep(600);
                        continue;
                    }
                    step("benefit fail tid=" + tid);
                }
            } catch (Throwable ignored) {
            }
            try {
                JSONObject d = new JSONObject();
                d.put("activityId", ACTIVITY_ID);
                d.put("asac", asac);
                d.put("awardIndexList", "1"); // 字符串 "1"，实测数字会被判非法
                d.put("taskId", Long.parseLong(tid));
                JSONObject rj = parse(RhPondTask.callAndWait(ctx,
                        "mtop.taobao.idle.joy.community.activity.task.award", "1.0",
                        d.toString(), "award", 6000));
                boolean ok = rj != null && hasSuccess(rj)
                        && rj.optJSONObject("data") != null
                        && rj.optJSONObject("data").optBoolean("success", false);
                if (ok) {
                    okAward++;
                    int got = exp;
                    try {
                        got = Integer.parseInt(rj.getJSONObject("data")
                                .getJSONObject("idleJoyTaskDTO")
                                .getJSONObject("awardInfoDTOMap")
                                .getJSONObject("1")
                                .getJSONObject("extend").optString("expNumber", String.valueOf(exp)));
                    } catch (Throwable ignored) {
                    }
                    expGain += got;
                    sb.append("     ✓ 领取成功 +").append(got).append(" 经验\n");
                } else {
                    failAward++;
                    sb.append("     ✗ 领取失败 ").append(briefRet(rj)).append('\n');
                }
            } catch (Throwable e) {
                failAward++;
                sb.append("     ! 领取异常 ").append(e).append('\n');
            }
            sleep(1000); // 防频控
        }
        sb.append("[2] 小计: 上报 成功").append(okTrigger).append("/失败").append(failTrigger)
                .append(" · 领取 成功").append(okAward).append("/失败").append(failAward)
                .append(" · 共 +").append(expGain).append(" 经验\n");

        step("awards done ok=" + okAward + " fail=" + failAward);
        /* ---------- 3. 复核：以服务端为准，全 COMPLETE 才落标记 ---------- */
        step("verify show start");
        JSONObject sj2 = parse(show(ctx));
        step("verify show done");
        int leftCount = -1;   // -1 = 复核没查成，这种就不能打标记
        if (sj2 != null) {
            try {
                JSONArray tl2 = sj2.getJSONObject("data").getJSONArray("taskList");
                int c = 0;
                for (int i = 0; i < tl2.length(); i++) {
                    if (!"COMPLETE".equals(tl2.getJSONObject(i).optString("idleTaskStatus"))) c++;
                }
                leftCount = c;
            } catch (Throwable ignored) {
            }
        }
        if (leftCount == 0) {
            markDoneToday(ctx);
            sb.append("[3] 复核: 0 个未完成 → 打完成标记，今晚 12 点前不再执行\n");
        } else if (leftCount > 0) {
            sb.append("[3] 复核: ").append(leftCount).append(" 个未完成（每日 0 点重置，可再点一次重试）\n");
        } else {
            sb.append("[3] 复核: 查询失败，未打标记（下次仍会重试）\n");
        }
        finish(ctx, sb, t0);
        return sb.toString();
    }

    /* ---------------- 内部 ---------------- */

    /** 节流休眠：吞掉 InterruptedException（引擎线程不参与中断语义） */
    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static String show(Context ctx) {
        try {
            JSONObject d = new JSONObject();
            d.put("activityId", ACTIVITY_ID);
            d.put("extend", new JSONObject());
            d.put("needBenefits", true);
            d.put("needDetails", false);
            d.put("needHadWin", false);
            d.put("showEmptyInventory", false);
            d.put("withInventoryDetail", false);
            String body = null;
            // OLIVER_CAPTURED_LIST: 直调常回"响应非 JSON"(并发/限流),
            //   先用【官方 App 捕获的 oliver.show 响应】兜底(与鱼塘任务同一套路)
            try {
                String cap = FishMtopHook.readOfficialResp("mtop.taobao.idle.oliver.show");
                if (cap != null && cap.length() > 200 && cap.contains("taskList")) body = cap;
            } catch (Throwable ignored) { }
            if (body == null) {
                body = RhPondTask.callAndWait(ctx, "mtop.taobao.idle.oliver.show", "2.0",
                    d.toString(), "show", 6000);
            // 非 JSON 时留前 160 字符：限流/风控页只在这行能看出来
            if (body != null && body.length() > 0 && parse(body) == null) {
                RhFileLog.write("[oliver] show non-json(" + body.length() + "): "
                        + body.substring(0, Math.min(160, body.length())));
            }
            }
            return body;
        } catch (Throwable t) {
            RhFileLog.write("[oliver] show err: " + t);
            return null;
        }
    }

    private static String now() {
        try {
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                    java.util.Locale.CHINA).format(new java.util.Date());
        } catch (Throwable t) {
            return "";
        }
    }

    private static void finish(Context ctx, RhReport sb, long t0) {
        sb.append("耗时 ").append((System.currentTimeMillis() - t0) / 1000).append("s\n");
        try {
            java.io.File f = new java.io.File(ctx.getExternalCacheDir(), "rh_tasks_oliver.txt");
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(sb.toString());
            w.close();
        } catch (Throwable t) {
            RhFileLog.write("[oliver] write report fail: " + t);
        }
        RhFileLog.write(sb.toString());
    }

    private static JSONObject parse(String body) {
        if (body == null || body.length() == 0) return null;
        try {
            return new JSONObject(body);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean hasSuccess(JSONObject j) {
        try {
            JSONArray ret = j.getJSONArray("ret");
            for (int i = 0; i < ret.length(); i++) {
                if (ret.getString(i).contains("SUCCESS")) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String briefRet(JSONObject j) {
        if (j == null) return "无响应";
        try {
            return j.getJSONArray("ret").getString(0);
        } catch (Throwable t) {
            return "ret解析失败";
        }
    }
}
