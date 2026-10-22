package com.piggyhand.fish;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * v1.3.0 首页功能矩阵（RhUiMatrix）：
 * 把全部功能归纳到首页，小米澎湃 4.0 风格（大圆角玻璃卡 + 紧凑网格 + 右侧实时数量）。
 *
 * 分区：
 *  - 🐟 钓闲鱼币：闲鱼币任务全自动 / 鱼塘任务(赚饲料) / 地图寻宝 / 会员签到
 *  - 📦 收菜鸟：找裹酱领裹酱 / 赚裹酱任务 / 裹酱积分夺宝 / 裹酱商城+秒杀
 *  - 🎁 商店抢购：每晚八点抢兑 / 每日一分兑 / 鱼塘礼品店 / 勋章商店 / 包裹星球兑换 / 金豆兑换
 *  - 🧰 道具任务：包裹道具全用 / 包裹星球任务/开包裹/瓜分卡 / 天天领红包攒金豆
 *
 * 每个磁贴 = 图标 + 标题 + 副标题 + 右侧实时数量（勋章/碎片/金豆/闲鱼币）。
 */
public final class RhUiMatrix {

    private RhUiMatrix() {}

    /** 磁贴点击动作 */
    public interface Action {
        void run();
    }

    /** 实时数量提供者（返回 null = 不显示数量角标） */
    public interface CountProvider {
        String get();
    }

    public static class Tile {
        public String icon;
        public String title;
        public String sub;
        public int tint;          // 图标底色
        public Action action;
        public CountProvider count;
        public String swKey;      // v1.3.1 功能开关持久化键（null = 无开关）

        public Tile(String icon, String title, String sub, int tint, Action action, CountProvider count) {
            this(icon, title, sub, tint, action, count, null);
        }

        public Tile(String icon, String title, String sub, int tint, Action action, CountProvider count, String swKey) {
            this.icon = icon;
            this.title = title;
            this.sub = sub;
            this.tint = tint;
            this.action = action;
            this.count = count;
            this.swKey = swKey;
        }
    }

    /* ---------- 澎湃 4.0 配色（浅色玻璃） ---------- */
    private static final int C_BLUE = 0xFF3B7CFF;
    private static final int C_GREEN = 0xFF22C55E;
    private static final int C_ORANGE = 0xFFFF8A00;
    private static final int C_PURPLE = 0xFF8B5CF6;
    private static final int C_PINK = 0xFFEC4899;
    private static final int C_TEAL = 0xFF14B8A6;
    private static final int C_RED = 0xFFEF4444;

    /** 构建功能矩阵并挂进容器 */
    public static void build(Activity act, LinearLayout container) {
        container.removeAllViews();
        int pad = dp(act, 12);
        container.setPadding(pad, dp(act, 4), pad, dp(act, 8));

        List<Object[]> sections = new ArrayList<>();
        sections.add(new Object[]{"🐟 钓闲鱼币", fishSection(act)});
        sections.add(new Object[]{"📦 收菜鸟", cainiaoSection(act)});
        sections.add(new Object[]{"🎁 商店抢购", shopSection(act)});
        sections.add(new Object[]{"🧰 道具任务", taskSection(act)});

        for (Object[] sec : sections) {
            container.addView(sectionHeader(act, (String) sec[0]));
            @SuppressWarnings("unchecked")
            List<Tile> tiles = (List<Tile>) sec[1];
            container.addView(tileGrid(act, tiles));
        }
    }

    /* ==================== 分区定义 ==================== */

    private static List<Tile> fishSection(final Activity act) {
        List<Tile> l = new ArrayList<>();
        l.add(new Tile("🎣", "闲鱼币任务", "全自动签到/触发/领奖", C_ORANGE,
                () -> socketRun(act, "RUN"), null, "swCoinTask"));
        l.add(new Tile("🐟", "鱼塘任务", "赚饲料任务+触发+领奖", C_GREEN,
                () -> socketRun(act, "POND"), null, "swPond"));
        l.add(new Tile("🗺️", "地图寻宝", "体力任务+摇色子前进", C_BLUE,
                () -> runBg(act, "地图寻宝", ctx -> callEngine("RhTreasure", "runDailyTasks", ctx)), null, "swTreasure"));
        l.add(new Tile("👑", "会员签到", "每日一次（需手动学会）", C_PURPLE,
                () -> socketRun(act, "MEMBER"), null, "swMember"));
        l.add(new Tile("✨", "每日擦亮", "在售宝贝全部擦亮", C_PINK,
                () -> socketRun(act, "RUN"), null, "swPolishTile"));
        return l;
    }

    private static List<Tile> cainiaoSection(final Activity act) {
        List<Tile> l = new ArrayList<>();
        l.add(new Tile("🥬", "找裹酱领裹酱", "逛页面收益一键领取", C_GREEN,
                () -> runBg(act, "找裹酱", ctx -> callEngine("RhCainiao", "findAndClaim", ctx)), null, "swCnFind"));
        l.add(new Tile("📋", "赚裹酱任务", "任务自动完成+领取", C_TEAL,
                () -> runBg(act, "赚裹酱任务", ctx -> callEngine("RhCainiao", "runTasks", ctx)), null, "swCnTask"));
        l.add(new Tile("🎰", "积分夺宝", "列表勾选+定时投注", C_PURPLE,
                () -> showList(act, "积分夺宝", ctx -> callEngine("RhCainiao", "lotteryList", ctx)), null, "swLottery"));
        l.add(new Tile("🛒", "裹酱商城", "商品列表+多选定时抢", C_BLUE,
                () -> showList(act, "裹酱商城", ctx -> callEngine("RhCainiao", "mallList", ctx)), null, "swMall"));
        l.add(new Tile("⚡", "今日秒杀", "秒杀列表+多选抢购", C_RED,
                () -> showList(act, "菜鸟秒杀", ctx -> callEngine("RhCainiao", "seckillList", ctx)), null, "swSeckill"));
        return l;
    }

    private static List<Tile> shopSection(final Activity act) {
        List<Tile> l = new ArrayList<>();
        l.add(new Tile("🕗", "每晚八点抢兑", "20:00 多线程连发", C_ORANGE,
                () -> showList(act, "每晚八点抢兑", ctx -> callEngine("RhExchange", "rushListRush", ctx)), null, "swRush"));
        l.add(new Tile("💰", "每日一分兑", "公示场次到点抢", C_GREEN,
                () -> showList(act, "每日一分兑", ctx -> callEngine("RhExchange", "rushListOnecent", ctx)), null, "swOneCent"));
        l.add(new Tile("🎁", "鱼塘礼品店", "礼品列表+定时兑换", C_PINK,
                () -> showList(act, "鱼塘礼品店", ctx -> callEngine("RhExchange", "shopListNow", ctx)), null, "swShop"));
        l.add(new Tile("🏅", "勋章商店", "实时勋章数+定时抢", C_BLUE,
                () -> showList(act, "勋章商店", ctx -> callEngine("RhMedal", "shopList", ctx)),
                () -> countOf("RhMedal", "medalCount"), "swMedal"));
        l.add(new Tile("📦", "包裹星球兑换", "等级/下单/普通三类", C_TEAL,
                () -> showList(act, "包裹星球兑换", ctx -> callEngine("RhParcel", "exchangeList", ctx, "normal")),
                () -> countOf("RhParcel", "fragmentCount"), "swParcel"));
        l.add(new Tile("🫘", "金豆兑换", "红包/实物两类多选", C_ORANGE,
                () -> showList(act, "金豆兑换", ctx -> callEngine("RhRedPacket", "exchangeList", ctx, "redpacket")),
                () -> countOf("RhRedPacket", "beanCount"), "swBean"));
        return l;
    }

    private static List<Tile> taskSection(final Activity act) {
        List<Tile> l = new ArrayList<>();
        l.add(new Tile("🎒", "包裹道具", "骰子/刮刮卡全部用光", C_PURPLE,
                () -> socketRun(act, "RUN"), null, "swBagAll"));
        l.add(new Tile("🧩", "星球任务", "做任务得碎片+领", C_GREEN,
                () -> runBg(act, "星球任务", ctx -> callEngine("RhParcel", "runTasks", ctx)), null, "swPlanetTask"));
        l.add(new Tile("📮", "开包裹", "自动开包裹+瓜分卡", C_PINK,
                () -> runBg(act, "开包裹", ctx -> {
                    String a = callEngine("RhParcel", "openParcel", ctx);
                    String b = callEngine("RhParcel", "openShareCard", ctx);
                    return a + "\n" + b;
                }), null, "swOpenParcel"));
        l.add(new Tile("🧧", "天天领红包", "攒金豆每日任务", C_RED,
                () -> runBg(act, "攒金豆", ctx -> callEngine("RhRedPacket", "runTasks", ctx)), null, "swRedPacket"));
        return l;
    }

    /* ==================== 视图构建 ==================== */

    private static View sectionHeader(Activity act, String text) {
        TextView tv = new TextView(act);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(act, 12);
        lp.bottomMargin = dp(act, 6);
        tv.setLayoutParams(lp);
        tv.setText(text);
        tv.setTextColor(0xFF17181C);
        tv.setTextSize(13.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(act, 2), 0, 0, 0);
        return tv;
    }

    /** 两列网格（手动分行，避免 GridLayout 兼容问题） */
    private static View tileGrid(final Activity act, List<Tile> tiles) {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < tiles.size(); i += 2) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            int n = Math.min(2, tiles.size() - i);
            for (int j = 0; j < n; j++) {
                row.addView(tile(act, tiles.get(i + j)));
            }
            if (n == 1) {
                View spacer = new View(act);
                spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
                row.addView(spacer);
            }
            root.addView(row);
        }
        return root;
    }

    private static View tile(final Activity act, final Tile t) {
        final LinearLayout card = new LinearLayout(act);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        int m = dp(act, 4);
        lp.setMargins(m, m, m, m);
        card.setLayoutParams(lp);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(roundBg(0xFFFFFFFF, dp(act, 18)));
        card.setPadding(dp(act, 10), dp(act, 10), dp(act, 10), dp(act, 10));
        card.setClickable(true);
        card.setFocusable(true);

        // 图标圆底
        TextView icon = new TextView(act);
        int sz = dp(act, 34);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(sz, sz);
        icon.setLayoutParams(ilp);
        icon.setGravity(Gravity.CENTER);
        icon.setText(t.icon);
        icon.setTextSize(15f);
        icon.setBackground(roundBg(tintAlpha(t.tint, 0.14f), dp(act, 12)));

        // 文案列
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        clp.setMarginStart(dp(act, 9));
        col.setLayoutParams(clp);

        TextView title = new TextView(act);
        title.setText(t.title);
        title.setTextColor(0xFF17181C);
        title.setTextSize(12f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setMaxLines(1);

        TextView sub = new TextView(act);
        sub.setText(t.sub);
        sub.setTextColor(0xFF8A8B92);
        sub.setTextSize(9f);
        sub.setMaxLines(1);

        col.addView(title);
        col.addView(sub);
        card.addView(icon);
        card.addView(col);

        // 实时数量角标
        if (t.count != null) {
            final TextView cnt = new TextView(act);
            cnt.setTextColor(t.tint);
            cnt.setTextSize(9.5f);
            cnt.setTypeface(Typeface.DEFAULT_BOLD);
            cnt.setPadding(dp(act, 2), 0, 0, 0);
            card.addView(cnt);
            // 异步取数（接口调用可能慢，避免卡 UI）
            new Thread(() -> {
                final String v;
                try {
                    v = t.count.get();
                } catch (Throwable ignored) {
                    return;
                }
                if (v == null || v.isEmpty()) return;
                act.runOnUiThread(() -> cnt.setText(v));
            }, "rh-cnt").start();
        }

        // v1.3.1 功能开关（cfg 持久化；关闭=磁贴置灰不可点；开关区点击不触发动作）
        if (t.swKey != null) {
            final android.widget.Switch sw = new android.widget.Switch(act);
            sw.setPadding(dp(act, 6), 0, 0, 0);
            final boolean on = spRead(act, t.swKey, true);
            sw.setChecked(on);
            applyTileAlpha(card, on);
            sw.setOnClickListener(v -> {
                boolean now = sw.isChecked();
                act.getSharedPreferences("config", Context.MODE_PRIVATE)
                        .edit().putBoolean(t.swKey, now).apply();
                applyTileAlpha(card, now);
                Toast.makeText(act, t.title + (now ? " 已开启" : " 已关闭"), Toast.LENGTH_SHORT).show();
            });
            card.addView(sw);
        }

        card.setOnClickListener(v -> {
            if (t.swKey != null && !spRead(act, t.swKey, true)) {
                Toast.makeText(act, t.title + " 已关闭，先打开开关", Toast.LENGTH_SHORT).show();
                return;
            }
            if (t.action != null) {
                Toast.makeText(act, t.title + "：执行中…", Toast.LENGTH_SHORT).show();
                t.action.run();
            }
        });
        return card;
    }

    /** 开关关闭时磁贴置灰（图标+文案半透明） */
    private static void applyTileAlpha(LinearLayout card, boolean on) {
        card.setAlpha(on ? 1f : 0.42f);
    }

    /** 磁贴开关 SP 读取（引擎侧 ConfigManager.load 读同一 config.xml，跨进程生效） */
    private static boolean spRead(Context act, String key, boolean def) {
        try {
            return act.getSharedPreferences("config", Context.MODE_PRIVATE).getBoolean(key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /* ==================== 动作 helpers ==================== */

    /** socket 指令触发（闲鱼进程内引擎） */
    private static void socketRun(final Activity act, final String cmd) {
        new Thread(() -> {
            final String r = MainActivity.socketCmd(cmd);
            act.runOnUiThread(() -> Toast.makeText(act,
                    r == null ? "触发失败：闲鱼未运行" : cmd + " 已触发", Toast.LENGTH_SHORT).show());
        }, "rh-mx-run").start();
    }

    private interface Fn {
        String apply(Context ctx);
    }

    /** 后台跑一个返回报告文本的引擎方法（v1.3.0：改走 socket 指令在闲鱼进程内执行，避免模块进程无 Xposed 环境） */
    private static void runBg(final Activity act, final String label, final Fn fn) {
        final String cmd = socketCmdFor(label);
        if (cmd != null) {
            new Thread(() -> {
                final String r = MainActivity.socketCmd(cmd);
                if (r == null || !r.contains("OK")) {
                    // socket 不通：回落进程内直调（模块 App 自身进程也能跑 ApiDirect）
                    Context ctx = FishMtopHook.appCtx;
                    String rep = ctx != null ? fn.apply(ctx) : "闲鱼未运行，先打开闲鱼";
                    act.runOnUiThread(() -> MainActivity.showTextDialog(act, label, rep));
                    return;
                }
                // 等引擎落盘后读报告
                String rep = waitReport(reportFileFor(label), 90);
                act.runOnUiThread(() -> MainActivity.showTextDialog(act, label, rep));
            }, "rh-mx-" + label).start();
            return;
        }
        // 无对应 socket 指令：进程内直调
        new Thread(() -> {
            Context ctx = FishMtopHook.appCtx;
            if (ctx == null) {
                act.runOnUiThread(() -> Toast.makeText(act,
                        "闲鱼未运行，先打开闲鱼", Toast.LENGTH_LONG).show());
                return;
            }
            String r = fn.apply(ctx);
            act.runOnUiThread(() -> MainActivity.showTextDialog(act, label, r));
        }, "rh-mx-" + label).start();
    }

    /** 等待报告文件出现并读取（最长 waitSec 秒） */
    private static String waitReport(String fileName, int waitSec) {
        if (fileName == null) return "（无报告文件）";
        try {
            Context ctx = FishMtopHook.appCtx;
            if (ctx == null) return "闲鱼未运行";
            java.io.File dir = ctx.getExternalCacheDir();
            if (dir == null) return "无缓存目录";
            java.io.File f = new java.io.File(dir, fileName);
            long deadline = System.currentTimeMillis() + waitSec * 1000L;
            while (System.currentTimeMillis() < deadline) {
                if (f.exists() && f.length() > 0) {
                    byte[] b = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    in.read(b);
                    in.close();
                    return new String(b, "UTF-8");
                }
                Thread.sleep(1000);
            }
            return "引擎执行中（超过 " + waitSec + "s 未出报告，稍后到日志页查看）";
        } catch (Throwable t) {
            return "读报告失败: " + t;
        }
    }

    /** label → socket 指令（无则返回 null，走进程内直调） */
    private static String socketCmdFor(String label) {
        if (label == null) return null;
        if (label.contains("地图寻宝")) return "TREASURE";
        if (label.contains("找裹酱")) return "CAINIAO find";
        if (label.contains("赚裹酱")) return "CAINIAO task";
        if (label.contains("夺宝")) return "CAINIAO lottery";
        if (label.contains("星球任务")) return "PARCEL task";
        if (label.contains("开包裹")) return "PARCEL open";
        if (label.contains("攒金豆")) return "REDPACKET task";
        return null;
    }

    /** label → 报告文件名 */
    private static String reportFileFor(String label) {
        if (label == null) return null;
        if (label.contains("地图寻宝")) return "rh_treasure_report.txt";
        if (label.contains("找裹酱") || label.contains("赚裹酱") || label.contains("夺宝"))
            return "rh_cainiao_run.txt";
        if (label.contains("星球任务") || label.contains("开包裹")) return "rh_parcel_run.txt";
        if (label.contains("攒金豆")) return "rh_redpacket_run.txt";
        return null;
    }

    /** 反射调引擎静态方法（返回 String）；类/方法缺失返回提示文本，绝不崩 */
    private static String callEngine(String cls, String method, Context ctx) {
        return callEngine(cls, method, ctx, null);
    }

    /** 带一个 String 参数的反射调用（如 exchangeList(ctx, "normal")） */
    private static String callEngine(String cls, String method, Context ctx, String arg) {
        try {
            Class<?> c = Class.forName("com.piggyhand.fish." + cls);
            Object v;
            if (arg == null) {
                v = c.getMethod(method, Context.class).invoke(null, ctx);
            } else {
                v = c.getMethod(method, Context.class, String.class).invoke(null, ctx, arg);
            }
            return v == null ? "无返回" : String.valueOf(v);
        } catch (Throwable t) {
            return "功能模块加载中或接口未就绪（" + cls + "." + method + "）";
        }
    }

    /** 拉列表并弹出勾选对话框（多选后到点抢购）。
     *  v1.3.0：优先 socket 拉列表（闲鱼进程内直调，模块进程无 Xposed 环境也能用），回落进程内反射 */
    private static void showList(final Activity act, final String label, final Fn fn) {
        new Thread(() -> {
            String json = null;
            String cmd = listCmdFor(label);
            if (cmd != null) {
                // 列表类指令同步返回（SHOP_LIST/RUSH_LIST 形态）或需先触发再读缓存
                String r = MainActivity.socketCmd(cmd);
                if (r != null && r.trim().startsWith("{")) json = r;
            }
            if (json == null) {
                Context ctx = FishMtopHook.appCtx;
                if (ctx == null) {
                    act.runOnUiThread(() -> Toast.makeText(act,
                            "闲鱼未运行，先打开闲鱼", Toast.LENGTH_LONG).show());
                    return;
                }
                json = fn.apply(ctx);
            }
            final String j = json;
            act.runOnUiThread(() -> MainActivity.showGrabDialog(act, label, j));
        }, "rh-mx-list-" + label).start();
    }

    /** label → 同步列表 socket 指令（无则返回 null） */
    private static String listCmdFor(String label) {
        if (label == null) return null;
        if (label.contains("每晚八点抢兑")) return "RUSH_LIST rush";
        if (label.contains("一分兑")) return "RUSH_LIST onecent";
        if (label.contains("鱼塘礼品店")) return "SHOP_LIST";
        if (label.contains("勋章")) return "EXCHANGE_LIST medal";
        if (label.contains("包裹星球")) return "EXCHANGE_LIST parcel";
        if (label.contains("金豆")) return "EXCHANGE_LIST redpacket";
        if (label.contains("裹酱商城")) return "EXCHANGE_LIST mall";
        if (label.contains("秒杀")) return "EXCHANGE_LIST seckill";
        if (label.contains("夺宝")) return "EXCHANGE_LIST lottery";
        return null;
    }

    /* ==================== 实时数量（反射兜底，引擎未实现该方法时返回 null） ==================== */

    /** 调引擎类的静态方法拿数量文本（优先无参 medalCountSync 形态，回落 medalCount(Context)）；不存在返回 null */
    private static String countOf(String cls, String method) {
        try {
            Class<?> c = Class.forName("com.piggyhand.fish." + cls);
            Object v = null;
            try {
                v = c.getMethod(method).invoke(null);
            } catch (NoSuchMethodException nsme) {
                // 回落：引擎提供的是 xxxCount(Context) 形态
                Context ctx = FishMtopHook.appCtx;
                if (ctx != null) v = c.getMethod(method, Context.class).invoke(null, ctx);
            }
            return v == null ? null : String.valueOf(v);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int tintAlpha(int color, float alpha) {
        int a = Math.round(Color.alpha(color) * alpha);
        return (a << 24) | (color & 0x00FFFFFF);
    }

    private static android.graphics.drawable.GradientDrawable roundBg(int color, int radius) {
        android.graphics.drawable.GradientDrawable d =
                new android.graphics.drawable.GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }
}
