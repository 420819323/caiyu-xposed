package caiyu.app;

import android.app.Activity;
import android.content.Intent;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v1.3.0 / v1.3.1 首页功能矩阵（RhUiMatrix）：
 * 国际化大厂风格 —— 玻璃拟态（Glassmorphism）：半透明白色卡面 + 发丝描边 + 偏移/模糊投影，
 * 置于彩色 bg_blobs 背景之上。主 CTA（开始钓鱼 / 开始收菜）为实心填充按钮（见 activity_main.xml），
 * 玻璃只用于表面/卡片/面板，保证正文对比度 ≥ 4.5:1。
 *
 * 分区：
 *  - 🐟 钓闲鱼币（GROUP_FISH）：闲鱼币任务 / 鱼塘任务 / 地图寻宝 / 会员签到 / 每日擦亮
 *  - 📦 收菜鸟（GROUP_CAINIAO）：找裹酱 / 赚裹酱 / 积分夺宝 / 裹酱商城 / 今日秒杀
 *  - 🎁 商店抢购（GROUP_FISH）：每晚八点抢兑 / 每日一分兑 / 鱼塘礼品店 / 勋章商店 / 包裹星球兑换 / 金豆兑换
 *  - 🧰 道具任务（GROUP_FISH）：包裹道具 / 星球任务 / 开包裹 / 天天领红包
 *
 * 开始钓鱼 / 开始收菜：一键开启对应分组全部功能（写引擎开关）；已开启项立即重启触发。
 * 7 个命名磁贴下内联「实时商品列表」面板：刷新拉取、勾选、持久化，便于定时自动抢购。
 */
public final class RhUiMatrix {

    private RhUiMatrix() {}

    /** 分组常量（供 MainActivity 调用 runMaster） */
    public static final int GROUP_FISH = 1;
    public static final int GROUP_CAINIAO = 2;

    /** 磁贴点击动作 */
    public interface Action {
        void run();
    }

    /** 实时数量提供者（返回 null = 不显示数量角标） */
    public interface CountProvider {
        String get();
    }

    /** 列表拉取回调 */
    private interface ItemsCallback {
        void on(List<JSONObject> items);
    }

    public static class Tile {
        public String icon;
        public String title;
        public String sub;
        public int tint;          // 图标底色
        public Action action;
        public CountProvider count;
        public String swKey;      // 功能开关持久化键（null = 无开关）
        public String listLabel;  // 非空 = 该磁贴下挂实时商品列表（展开内联面板）
        public int group;         // 归属分组（GROUP_*）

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
            this.listLabel = null;
            this.group = GROUP_FISH;
        }
    }

    /* ---------- 配色（浅色玻璃 + 品牌主色） ---------- */
    private static final int C_BLUE = 0xFF3B7CFF;
    private static final int C_GREEN = 0xFF22C55E;
    private static final int C_ORANGE = 0xFFFF8A00;
    private static final int C_PURPLE = 0xFF8B5CF6;
    private static final int C_PINK = 0xFFEC4899;
    private static final int C_TEAL = 0xFF14B8A6;
    private static final int C_RED = 0xFFEF4444;

    private static final int TEXT_MAIN = 0xFF17181C;
    private static final int TEXT_SUB = 0xFF8A8B92;
    private static final int GLASS_FILL = 0x9EE8F0FA;   // 玻璃面（半透明白偏冷）
    private static final int GLASS_STROKE = 0xCFFFFFFF;  // 发丝描边

    /** v1.3.2 深色主题色板（RhTheme.isDark 时由 build/paint 切换） */
    private static final int TEXT_MAIN_DARK = 0xFFF2F3F5;
    private static final int TEXT_SUB_DARK = 0xFF9AA0A8;
    private static final int GLASS_FILL_DARK = 0xB21E2126;
    private static final int GLASS_STROKE_DARK = 0x33FFFFFF;

    /** 当前生效的色板（build 时按主题决定） */
    private static int sTextMain = TEXT_MAIN;
    private static int sTextSub = TEXT_SUB;
    private static int sGlassFill = GLASS_FILL;
    private static int sGlassStroke = GLASS_STROKE;

    private static boolean darkMode(Context c) {
        try {
            return RhTheme.isDark(c);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 构建时的容器引用（runMaster 后刷新开关态用） */
    private static LinearLayout sContainer;

    /** 构建功能矩阵并挂进容器 */
    public static void build(Activity act, LinearLayout container) {
        sContainer = container;
        // v1.3.2 主题色板：跟随时间/浅色/深色
        boolean dark = darkMode(act);
        boolean mecha = RhTheme.mechaOn(act);   // v1.3.5 机甲风格全局色板
        // v1.3.9 新拟物(soft UI): 卡片与背景同色(暖米白), 只靠阴影成形
        //   文字 主 #23201D / 次 #6E655E; 卡片 #F2E8E0; 无描边
        sTextMain = 0xFF23201D;
        sTextSub  = 0xFF6E655E;
        sGlassFill  = 0xFFF2E8E0;
        sGlassStroke = 0x00000000;
        container.removeAllViews();
        int pad = dp(act, 12);
        container.setPadding(pad, dp(act, 4), pad, dp(act, 8));

        List<Object[]> sections = new ArrayList<>();
        // v1.3.5 机甲 HUD 分区编号
        sections.add(new Object[]{"▣ SYS.01 战术任务 · 闲鱼", fishSection(act)});
        sections.add(new Object[]{"▣ SYS.02 菜鸟核心 · 菜鸟", cainiaoSection(act)});
        // v1.3.3 抢购聚合：全部 8 个商店入口集中一个分区（全部整行商品磁贴）
        sections.add(new Object[]{"▣ SYS.03 闲鱼补给 · 闲鱼", grabSection(act)});
        sections.add(new Object[]{"▣ SYS.04 菜鸟补给 · 菜鸟", cnShelfSection(act)});
        sections.add(new Object[]{"▣ SYS.05 菜鸟拓展 · 菜鸟", taskSection(act)});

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
        l.add(new Tile("👑", "会员签到", "每日一次（需手动学会）", C_PURPLE,
                () -> socketRun(act, "MEMBER"), null, "swMember"));
        l.add(new Tile("✨", "每日擦亮", "在售宝贝全部擦亮", C_PINK,
                () -> socketRun(act, "RUN"), null, "swPolishTile"));
        for (Tile t : l) t.group = GROUP_FISH;
        return l;
    }

    private static List<Tile> cainiaoSection(final Activity act) {
        List<Tile> l = new ArrayList<>();
        l.add(new Tile("🥬", "找裹酱领裹酱", "逛页面收益一键领取", C_GREEN,
                () -> runCainiaoBroadcast(act, "找裹酱", "__CAINIAO_FIND__"), null, "swCnFind"));
        l.add(new Tile("📋", "赚裹酱任务", "任务自动完成+领取", C_TEAL,
                () -> runCainiaoBroadcast(act, "赚裹酱任务", "__CAINIAO_TASK__"), null, "swCnTask"));
        l.add(new Tile("🎰", "积分夺宝", "列表勾选+定时投注 · 菜鸟", C_PURPLE,
                () -> showList(act, "积分夺宝", ctx -> callEngine("RhCainiao", "lotteryList", ctx)), null, "swLottery"));
        l.add(new Tile("🗺️", "地图寻宝", "体力任务+摇色子前进 · 菜鸟", C_BLUE,
                () -> runCainiaoTasks(act, "地图寻宝"), null, "swTreasure"));
        for (Tile t : l) t.group = GROUP_CAINIAO;
        // v1.3.13 至尊大转盘(默认关, 需同时开"背包道具全部用掉")
        l.add(new Tile("🎡", "至尊大转盘", "与背包道具一起用掉 · 需开背包全部用掉", C_PURPLE,
                () -> socketRun(act, "WHEEL_RUN"), null, "wheelUse"));
        // v1.3.13 闲鱼币天猫浏览+下单(linkedmall)
        l.add(new Tile("🛒", "天猫浏览下单", "闲鱼币页 linkedmall 浏览+下单", C_ORANGE,
                () -> socketRun(act, "TMALL_BROWSE"), null, "tmallBrowse"));
        return l;
    }

    /**
     * v1.3.3 抢购聚合分区：8 个商店（裹酱商城/每晚八点/每日一分兑/鱼塘礼品店/
     * 勋章商店/包裹星球/金豆兑换/菜鸟秒杀）全部整行商品磁贴，集中一处。
     */
    /** v1.3.5 闲鱼补给货架：一分兑 + 鱼塘礼品店（GROUP_FISH） */
    private static List<Tile> grabSection(final Activity act) {
        List<Tile> l = new ArrayList<>();
        l.add(new Tile("💰", "每日一分兑", "公示场次到点抢 · 闲鱼", C_GREEN,
                () -> showList(act, "每日一分兑", ctx -> callEngine("RhExchange", "rushListOnecent", ctx)), null, "swOneCent"));
        l.add(new Tile("🎁", "鱼塘礼品店", "礼品列表+定时兑换 · 闲鱼", C_PINK,
                () -> showList(act, "鱼塘礼品店", ctx -> callEngine("RhExchange", "shopListNow", ctx)), null, "swShop"));
        for (Tile t : l) {
            t.group = GROUP_FISH;
            if (t.swKey.equals("swOneCent")) t.listLabel = "每日一分兑";
            else if (t.swKey.equals("swShop")) t.listLabel = "鱼塘礼品店";
        }
        return l;
    }

    /** v1.3.5 菜鸟补给货架：勋章/包裹星球/金豆/裹酱商城/今日秒杀（GROUP_CAINIAO，菜鸟进程直调数据源） */
    private static List<Tile> cnShelfSection(final Activity act) {
        List<Tile> l = new ArrayList<>();
        l.add(new Tile("🏅", "勋章商店", "实时勋章数+定时抢 · 菜鸟", C_BLUE,
                () -> showList(act, "勋章商店", ctx -> callEngine("RhMedal", "shopList", ctx)),
                () -> countOf("RhMedal", "medalCount"), "swMedal"));
        l.add(new Tile("📦", "包裹星球兑换", "等级/下单/普通三类 · 菜鸟", C_TEAL,
                () -> showList(act, "包裹星球兑换", ctx -> callEngine("RhParcel", "exchangeList", ctx, "normal")),
                () -> countOf("RhParcel", "fragmentCount"), "swParcel"));
        l.add(new Tile("🫘", "金豆兑换", "红包/实物两类多选 · 菜鸟", C_ORANGE,
                () -> showList(act, "金豆兑换", ctx -> callEngine("RhRedPacket", "exchangeList", ctx, "redpacket")),
                () -> countOf("RhRedPacket", "beanCount"), "swBean"));
        l.add(new Tile("🛒", "裹酱商城", "商品列表+多选定时抢 · 菜鸟", C_BLUE,
                () -> showList(act, "裹酱商城", ctx -> callEngine("RhCainiao", "mallList", ctx)), null, "swMall"));
        l.add(new Tile("⚡", "今日秒杀", "秒杀列表+多选抢购 · 菜鸟", C_RED,
                () -> showList(act, "菜鸟秒杀", ctx -> callEngine("RhCainiao", "seckillList", ctx)), null, "swSeckill"));
        for (Tile t : l) {
            t.group = GROUP_CAINIAO;
            if (t.swKey.equals("swMedal")) t.listLabel = "勋章商店";
            else if (t.swKey.equals("swParcel")) t.listLabel = "包裹星球兑换";
            else if (t.swKey.equals("swBean")) t.listLabel = "金豆兑换";
            else if (t.swKey.equals("swMall")) t.listLabel = "裹酱商城";
            else if (t.swKey.equals("swSeckill")) t.listLabel = "菜鸟秒杀";
        }
        return l;
    }

    /** v1.3.3 商店入口已全部聚合到 grabSection（抢购商店分区），此分区保留占位防旧调用 */
    private static List<Tile> shopSection(final Activity act) {
        return new ArrayList<>();
    }

    private static List<Tile> taskSection(final Activity act) {
        List<Tile> l = new ArrayList<>();
        l.add(new Tile("🎒", "包裹道具", "骰子/刮刮卡全部用光", C_PURPLE,
                () -> socketRun(act, "RUN"), null, "swBagAll"));
        l.add(new Tile("🧩", "星球任务", "做任务得碎片+领", C_GREEN,
                () -> runCainiaoTasks(act, "星球任务"), null, "swPlanetTask"));
        l.add(new Tile("📮", "开包裹", "自动开包裹+瓜分卡", C_PINK,
                () -> runBg(act, "开包裹", ctx -> {
                    String a = callEngine("RhParcel", "openParcel", ctx);
                    String b = callEngine("RhParcel", "openShareCard", ctx);
                    return a + "\n" + b;
                }), null, "swOpenParcel"));
        l.add(new Tile("🧧", "天天领红包", "攒金豆每日任务", C_RED,
                () -> runCainiaoTasks(act, "攒金豆"), null, "swRedPacket"));
        // 归属定版(用户指正): 包裹道具/开包裹 = 闲鱼功能; 星球任务/天天领红包 = 菜鸟任务
        for (Tile t : l) {
            if ("swBagAll".equals(t.swKey) || "swOpenParcel".equals(t.swKey)) t.group = GROUP_FISH;
            else t.group = GROUP_CAINIAO;
        }
        return l;
    }

    /* ==================== 双主按钮总开关 ==================== */

    /**
     * 一键开启分组全部功能：写引擎开关（已开启的立即重启触发；未开启的先开启再触发）。
     * GROUP_CAINIAO 且全部已开启时，直接重启菜鸟应用（功能应用重新加载）。
     */
    public static void runMaster(final Activity act, final int group) {
        final List<Tile> grp = new ArrayList<>();
        List<Tile> all = new ArrayList<>();
        all.addAll(fishSection(act));
        all.addAll(cainiaoSection(act));
        all.addAll(shopSection(act));
        all.addAll(taskSection(act));
        for (Tile t : all) if (t.group == group) grp.add(t);

        // 菜鸟：全部已开启 → 重启应用
        boolean allOn = true;
        for (Tile t : grp) {
            boolean on = t.swKey == null ? true : switchInitial(act, t.swKey);
            if (!on) { allOn = false; break; }
        }
        if (group == GROUP_CAINIAO && allOn && !grp.isEmpty()) {
            relaunchApp(act, RhCainiao.CAINIAO_PKG);
            return;
        }

        int enabled = 0, triggered = 0;
        for (Tile t : grp) {
            boolean on = t.swKey == null ? true : switchInitial(act, t.swKey);
            if (!on && t.swKey != null) {
                act.getSharedPreferences("config", Context.MODE_PRIVATE)
                        .edit().putBoolean(t.swKey, true).apply();
                writeEngineSwitch(act, cfgKeyFor(t.swKey), true);
                enabled++;
            }
            if (t.action != null) {
                t.action.run();
                triggered++;
            }
        }
        final int fE = enabled, fR = triggered, fN = grp.size();
        act.runOnUiThread(() -> {
            String name = (group == GROUP_CAINIAO) ? "菜鸟" : "闲鱼";
            Toast.makeText(act, name + "相关 " + fN + " 项已处理（开启 " + fE + " / 触发 " + fR + "）",
                    Toast.LENGTH_LONG).show();
            if (sContainer != null) build(act, sContainer); // 刷新开关态
        });
    }

    /** su 强制停止并重新拉起目标应用（重启功能应用） */
    private static void relaunchApp(final Activity act, final String pkg) {
        new Thread(() -> {
            try {
                Runtime.getRuntime().exec(new String[]{"su", "-c", "am force-stop " + pkg});
                Thread.sleep(600);
                Runtime.getRuntime().exec(new String[]{"su", "-c",
                        "monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1"});
                Thread.sleep(900);
                Runtime.getRuntime().exec(new String[]{"su", "-c", "input keyevent KEYCODE_HOME"});
            } catch (Throwable ignored) {
            }
            act.runOnUiThread(() -> Toast.makeText(act,
                    "菜鸟已重启，功能应用重新加载", Toast.LENGTH_LONG).show());
        }, "rh-relaunch").start();
    }

    /* ==================== 视图构建 ==================== */

    private static View sectionHeader(Activity act, String text) {
        // v1.3.5 机甲 HUD 分区头：等宽大写 + 钢青色 + 左右延伸线
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(act, 18);
        lp.bottomMargin = dp(act, 10);
        row.setLayoutParams(lp);

        TextView tv = new TextView(act);
        tv.setText(text.toUpperCase());
        tv.setTextColor(0xFF2F4BD0);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setLetterSpacing(0.15f);
        tv.setPadding(dp(act, 2), 0, dp(act, 10), 0);
        row.addView(tv);

        // 右侧延伸线
        View line = new View(act);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                0, dp(act, 1));
        llp.weight = 1;
        line.setLayoutParams(llp);
        line.setBackgroundColor(0x332F4BD0);
        row.addView(line);
        return row;
    }

    /** 网格：普通磁贴两列；带 listLabel 的商品磁贴整行铺满 */
    private static View tileGrid(final Activity act, List<Tile> tiles) {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        List<Tile> regular = new ArrayList<>();
        for (Tile t : tiles) {
            if (t.listLabel != null) {
                root.addView(gridRows(act, regular));
                regular.clear();
                root.addView(productTile(act, t));
            } else {
                regular.add(t);
            }
        }
        root.addView(gridRows(act, regular));
        return root;
    }

    /** 两列行（普通磁贴） */
    private static View gridRows(final Activity act, List<Tile> tiles) {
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
        card.setPadding(dp(act, 10), dp(act, 10), dp(act, 10), dp(act, 10));
        glassify(act, card, 18, 8);
        // v1.3.9 新拟物: 磁贴与页面同色(暖米白) + 系统 elevation 柔和阴影
        //   纯色 + OutlineProvider 做圆角(不用 GradientDrawable, 实测其颜色在本机不生效)
        neuCard(card, act, 16);
        try { card.setElevation(3f * act.getResources().getDisplayMetrics().density); }
        catch (Throwable ignored) { }
        card.setClickable(true);
        card.setFocusable(true);

        card.addView(iconView(act, t.icon, t.tint));

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        clp.setMarginStart(dp(act, 9));
        col.setLayoutParams(clp);

        TextView title = new TextView(act);
        title.setText(t.title);
        title.setTextColor(sTextMain);
        title.setTextSize(12f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setMaxLines(1);

        TextView sub = new TextView(act);
        sub.setText(t.sub);
        sub.setTextColor(sTextSub);
        sub.setTextSize(9f);
        sub.setMaxLines(1);

        col.addView(title);
        col.addView(sub);
        // v1.3.11 已设置的抢购时间行(有预约才显示)
        String rt = reservedTimeOf(t.swKey);
        if (rt.length() > 0) {
            TextView rtv = new TextView(act);
            rtv.setText(rt);
            rtv.setTextSize(9.5f);
            rtv.setTypeface(Typeface.DEFAULT_BOLD);
            rtv.setTextColor(0xFF2F4BD0);
            rtv.setMaxLines(1);
            col.addView(rtv);
            synchronized (sTimeViews) { sTimeViews.put(t.swKey, rtv); }
        }
        card.addView(col);

        if (t.count != null) {
            final TextView cnt = new TextView(act);
            cnt.setTextColor(t.tint);
            cnt.setTextSize(9.5f);
            cnt.setTypeface(Typeface.DEFAULT_BOLD);
            cnt.setPadding(dp(act, 2), 0, 0, 0);
            card.addView(cnt);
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

        Switch sw = attachSwitch(act, t, card);
        if (sw != null) card.addView(sw);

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

    /** 商品磁贴：整行玻璃卡，头部可展开内联「实时商品列表」 */
    private static View productTile(final Activity act, final Tile t) {
        final LinearLayout card = new LinearLayout(act);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        int m = dp(act, 4);
        lp.setMargins(m, m, m, m);
        card.setLayoutParams(lp);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(act, 12), dp(act, 12), dp(act, 12), dp(act, 12));
        // v1.3.11 主题统一背板: 与磁贴同款 neuCard(纯色暖米白+OutlineProvider圆角)
        //   glassify 深色玻璃 + GradientDrawable 在本机不生效(实测), 导致补给区磁贴是黑背板
        neuCard(card, act, 16);
        try { card.setElevation(3f * act.getResources().getDisplayMetrics().density); }
        catch (Throwable ignored) { }

        // —— 头部（图标 + 文案 + 开关 + 展开箭头）——
        final LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        head.addView(iconView(act, t.icon, t.tint));

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        clp.setMarginStart(dp(act, 9));
        col.setLayoutParams(clp);
        TextView title = new TextView(act);
        title.setText(t.title);
        title.setTextColor(sTextMain);
        title.setTextSize(12.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setMaxLines(1);
        TextView sub = new TextView(act);
        sub.setText(t.sub);
        sub.setTextColor(sTextSub);
        sub.setTextSize(9f);
        sub.setMaxLines(1);
        col.addView(title);
        col.addView(sub);
        // v1.3.11 已设置的抢购时间行
        String rt = reservedTimeOf(t.swKey);
        if (rt.length() > 0) {
            TextView rtv = new TextView(act);
            rtv.setText(rt);
            rtv.setTextSize(9.5f);
            rtv.setTypeface(Typeface.DEFAULT_BOLD);
            rtv.setTextColor(0xFF2F4BD0);
            rtv.setMaxLines(1);
            col.addView(rtv);
            synchronized (sTimeViews) { sTimeViews.put(t.swKey, rtv); }
        }
        head.addView(col);

        Switch sw = attachSwitch(act, t, card);
        if (sw != null) head.addView(sw);

        TextView caret = new TextView(act);
        caret.setText("▸");
        caret.setTextColor(sTextSub);
        caret.setTextSize(16f);
        caret.setPadding(dp(act, 6), 0, 0, 0);
        head.addView(caret);

        card.addView(head);

        // —— 内联商品列表面板 ——
        final LinearLayout panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setVisibility(View.GONE);
        panel.setPadding(0, dp(act, 10), 0, 0);

        final TextView statusTv = new TextView(act);
        statusTv.setTextColor(sTextSub);
        statusTv.setTextSize(10f);
        statusTv.setPadding(0, 0, 0, dp(act, 6));
        statusTv.setClickable(true); // v1.3.2 点状态行调节列表高度
        panel.addView(statusTv);

        LinearLayout btnRow = new LinearLayout(act);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, 0, 0, dp(act, 8));
        Button btnRefresh = solidBtn(act, "刷新列表", 0xFF3B7CFF, 0xFF1E9BFF);
        Button btnNow = solidBtn(act, "立即抢购", 0xFFFF8A00, 0xFFE6780A);
        Button btnTimer = solidBtn(act, "到点定时抢购", 0xFF22C55E, 0xFF0FA94F);
        btnRow.addView(btnRefresh);
        btnRow.addView(btnNow);
        btnRow.addView(btnTimer);
        panel.addView(btnRow);

        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        // v1.3.2 修复「看不到后面隐藏商品」：高度提升 260dp + 常显滑块（fadeScrollbar=false）
        final ScrollView scroll = new ScrollView(act);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(act, 260)));
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setScrollbarFadingEnabled(false);
        // v1.3.3 修复"无法触屏滑动商品"：外层页面 ScrollView 抢走了触摸事件——
        // 内层列表触摸时请求父容器不要拦截（onInterceptTouchEvent 短路）
        scroll.setOnTouchListener((v, ev) -> {
            v.getParent().requestDisallowInterceptTouchEvent(true);
            return false;
        });
        scroll.addView(listBox);
        panel.addView(scroll);

        card.addView(panel);

        final List<JSONObject> itemsRef = new ArrayList<>();
        ItemsCallback render = (items) -> {
            itemsRef.clear();
            itemsRef.addAll(items);
            renderItems(act, t.listLabel, t.swKey, items, listBox, statusTv);
        };

        // v1.3.4 商品磁贴点击 → 独立列表页（GrabListActivity），不再首页内联展开
        head.setOnClickListener(v -> {
            try {
                android.content.Intent it = new android.content.Intent(act, GrabListActivity.class);
                it.putExtra("label", t.listLabel);
                it.putExtra("swKey", t.swKey);
                act.startActivity(it);
            } catch (Throwable e) {
                Toast.makeText(act, "打开列表页失败: " + e, Toast.LENGTH_SHORT).show();
            }
        });

        // v1.3.2 列表高度可调：点状态行循环 180dp → 260dp → 380dp（拖动不便时快速切换）
        final int[] heights = {dp(act, 180), dp(act, 260), dp(act, 380)};
        final int[] hIdx = {1};
        statusTv.setOnClickListener(v -> {
            hIdx[0] = (hIdx[0] + 1) % heights.length;
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, heights[hIdx[0]]);
            scroll.setLayoutParams(slp);
            Toast.makeText(act, "列表高度 " + (hIdx[0] == 0 ? "紧凑" : hIdx[0] == 1 ? "标准" : "最大"),
                    Toast.LENGTH_SHORT).show();
        });

        btnRefresh.setOnClickListener(v -> fetchItems(act, t.listLabel, buildListFn(t), render));
        btnNow.setOnClickListener(v -> grabSelected(act, t.listLabel, itemsRef, listBox, true, 0));
        // v1.3.2 到点定时抢购：弹自定义时间选择（默认商品自带 openTime）
        btnTimer.setOnClickListener(v -> grabSelectedTimed(act, t.listLabel, itemsRef, listBox));

        return card;
    }

    /** 构造该商品磁贴对应的列表拉取函数（与 showList 同源） */
    private static Fn buildListFn(final Tile t) {
        // 通过 label 走与 showList 完全一致的引擎反射路径
        if ("裹酱商城".equals(t.listLabel))
            return ctx -> callEngine("RhCainiao", "mallList", ctx);
        if ("菜鸟秒杀".equals(t.listLabel))
            return ctx -> callEngine("RhCainiao", "seckillList", ctx);
        if ("每晚八点抢兑".equals(t.listLabel))
            return ctx -> callEngine("RhExchange", "rushListRush", ctx);
        if ("每日一分兑".equals(t.listLabel))
            return ctx -> callEngine("RhExchange", "rushListOnecent", ctx);
        if ("鱼塘礼品店".equals(t.listLabel))
            return ctx -> callEngine("RhExchange", "shopListNow", ctx);
        if ("勋章商店".equals(t.listLabel))
            return ctx -> callEngine("RhMedal", "shopList", ctx);
        if ("包裹星球兑换".equals(t.listLabel))
            return ctx -> callEngine("RhParcel", "exchangeList", ctx, "normal");
        if ("金豆兑换".equals(t.listLabel))
            return ctx -> callEngine("RhRedPacket", "exchangeList", ctx, "redpacket");
        return ctx -> "";
    }

    /* ==================== 内联商品列表 ==================== */

    /**
     * v1.3.3 三级取列表：
     *   1) LIST_CACHE 指令秒回引擎常驻缓存（零等待，RhListCache 每 5 分钟后台自抓）
     *   2) 缓存空 → 现场拉（socketCmdLong 20s）
     *   3) 现场也空 → 进程内反射兜底
     * 缓存命中后仍后台静默刷新一次，保证界面数据持续最新。
     */
    private static void fetchItems(final Activity act, final String label, final Fn fn, final ItemsCallback cb) {
        new Thread(() -> {
            String json = null;
            // 1) 秒回缓存
            String cached = MainActivity.socketCmd("LIST_CACHE " + label);
            if (cached != null && cached.trim().startsWith("{") && cached.contains("\"items\"")) {
                json = cached;
            }
            final boolean fromCache = json != null;
            // 2) 缓存未命中 → 现场拉（长超时，首次学习场景）
            if (json == null) {
                String cmd = listCmdFor(label);
                if (cmd != null) {
                    String r = MainActivity.socketCmdLong(cmd, 20_000L);
                    if (r != null && r.trim().startsWith("{")) json = r;
                }
            }
            // 3) 进程内反射兜底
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
            act.runOnUiThread(() -> cb.on(parseItems(j)));
            // 缓存命中也触发一次引擎侧立即刷新（静默，用户无感；下轮 LIST_CACHE 即最新）
            if (fromCache) {
                String cmd = listCmdFor(label);
                if (cmd != null) MainActivity.socketCmd(cmd);
            }
        }, "rh-mx-plist-" + label).start();
    }

    /** 渲染勾选框（实时数量 + 已持久化勾选回显） */
    private static void renderItems(final Activity act, final String label, final String selKey,
                                    final List<JSONObject> items, final LinearLayout listBox,
                                    final TextView statusTv) {
        listBox.removeAllViews();
        String cnt = MainActivity.liveCountOf(label);
        if (cnt != null && !cnt.isEmpty()) {
            statusTv.setText(cnt + "  ·  共 " + items.size() + " 件");
        } else {
            statusTv.setText("共 " + items.size() + " 件");
        }
        if (items.isEmpty()) {
            statusTv.setText(statusTv.getText() + "（空，可点刷新重试）");
            return;
        }
        // v1.3.2 已有结果时提示可勾选（去掉"空"的误导）
        if (statusTv.getText().toString().contains("0 件")) {
            statusTv.setText(statusTv.getText().toString().replace("（空，可点刷新重试）", ""));
        }
        String sel = act.getSharedPreferences("config", Context.MODE_PRIVATE)
                .getString("sel_" + selKey, "");
        Set<String> selSet = new HashSet<>(Arrays.asList(sel.split(",")));

        for (final JSONObject it : items) {
            final String id = it.optString("id", "");
            String name = it.optString("name", "?");
            String price = it.optString("priceText", it.optString("price", ""));
            CheckBox cb = new CheckBox(act);
            cb.setText(name + (price.isEmpty() ? "" : "  " + price));
            cb.setTextColor(sTextMain);
            cb.setTextSize(11f);
            cb.setTag(id);
            cb.setChecked(!id.isEmpty() && selSet.contains(id));
            cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton v, boolean checked) {
                    persistSel(act, selKey, collectChecked(listBox));
                }
            });
            listBox.addView(cb);
        }
    }

    /** 收集勾选 id 并触发抢购（now=true 立即；now=false 到点多线程；atMs>0 自定义开抢时刻） */
    private static void grabSelected(final Activity act, final String label,
                                     final List<JSONObject> items, final LinearLayout listBox,
                                     boolean now, long atMs) {
        List<String> ids = collectChecked(listBox);
        if (ids.isEmpty()) {
            Toast.makeText(act, "请先勾选要抢购的商品", Toast.LENGTH_SHORT).show();
            return;
        }
        MainActivity.doGrab(act, label, items, ids, now, atMs);
    }

    /**
     * v1.3.2 到点定时抢购 + 自定义时间：弹 HH:mm 输入框。
     * 留空 → 按商品自带 openTime 到点抢；填 HH:mm → 按该时刻到点抢（北京时间，已过视为明日）。
     * v1.3.4 预约持久化：确认时把勾选 + 时刻写进引擎配置（rush→rushItem/rushTime，
     * 一分兑→oneCentItem/oneCentTime，勋章/包裹/金豆→<kind>Item/<kind>On），
     * 引擎 scheduler 到点自动执行——模块 App 关闭也照抢（预约即生效，无需等待/常开）。
     */
    private static void grabSelectedTimed(final Activity act, final String label,
                                          final List<JSONObject> items, final LinearLayout listBox) {
        List<String> ids = collectChecked(listBox);
        if (ids.isEmpty()) {
            Toast.makeText(act, "请先勾选要抢购的商品", Toast.LENGTH_SHORT).show();
            return;
        }
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(act)
                .setTitle("到点定时抢购 · " + label)
                .setMessage("输入开抢时刻（HH:mm，北京时间）。\n留空 = 按商品自带开抢时间。\n确定后预约写入引擎，关 App 也自动抢。")
                .setPositiveButton("确定预约", null)
                .setNegativeButton("取消", null)
                .create();
        // 替换默认 EditText 样式（单行 + hint）
        final android.widget.EditText et = new android.widget.EditText(act);
        et.setHint("如 20:00（留空按商品时间）");
        et.setSingleLine(true);
        et.setInputType(android.text.InputType.TYPE_CLASS_DATETIME
                | android.text.InputType.TYPE_DATETIME_VARIATION_TIME);
        int pad = dp(act, 20);
        android.widget.LinearLayout wrap = new android.widget.LinearLayout(act);
        wrap.setOrientation(android.widget.LinearLayout.VERTICAL);
        wrap.setPadding(pad, dp(act, 8), pad, 0);
        wrap.addView(et);
        dlg.setView(wrap);
        dlg.setOnShowListener(d -> dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String s = et.getText() == null ? "" : et.getText().toString().trim();
                    long atMs = 0;
                    String hhmm = "";
                    if (!s.isEmpty()) {
                        java.util.regex.Matcher m = java.util.regex.Pattern
                                .compile("(\\d{1,2}):(\\d{2})").matcher(s);
                        if (!m.find()) {
                            Toast.makeText(act, "格式不对，请输入 HH:mm", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        hhmm = String.format(java.util.Locale.US, "%02d:%02d",
                                Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
                        atMs = parseTodayCn(
                                Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
                        if (atMs <= 0) {
                            Toast.makeText(act, "时间无效（00:00-23:59）", Toast.LENGTH_SHORT).show();
                            return;
                        }
                    }
                    // —— 预约持久化：写入引擎配置，scheduler 到点自动抢 ——
                    persistReservation(act, label, ids, hhmm);
                    dlg.dismiss();
                    String msg = hhmm.isEmpty()
                            ? "已预约 " + ids.size() + " 项（按商品自带时间到点抢）"
                            : "已预约 " + ids.size() + " 项，" + hhmm + " 自动抢（引擎后台执行）";
                    Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                }));
        dlg.show();
    }

    /** v1.3.4 预约写引擎配置：按 label 路由（GrabListActivity 亦走此方法） */

    /** v1.3.11 UI 上下文(预约时间读写同源: 应用自身 shared_prefs, 零 su 依赖) */
    public static volatile android.content.Context sUiCtx;

    /** 从应用自身 shared_prefs 读时间键(与 writeEngineValue 同源) */
    private static String timeFromPrefs(String timeKey) {
        try {
            android.content.Context c = sUiCtx;
            if (c == null) return "";
            android.content.SharedPreferences sp =
                    c.getSharedPreferences("config", android.content.Context.MODE_PRIVATE);
            String raw = sp.getString("config_json", null);
            if (raw == null || raw.length() < 3) return "";
            return new org.json.JSONObject(raw).optString(timeKey, "");
        } catch (Throwable ignored) {
        }
        return "";
    }


    /** v1.3.13 各磁贴的默认抢购时间(用户给定, 固化) */
    private static String defaultTimeOfKey(String swKey) {
        if (swKey == null) return "";
        if ("swOneCent".equals(swKey)) return "20:00";   // 每日一分兑
        if ("swShop".equals(swKey)) return "10:00";      // 鱼塘礼品店
        if ("swMedal".equals(swKey)) return "10:30";     // 菜鸟勋章商店
        if ("swParcel".equals(swKey)) return "10:00";    // 菜鸟包裹星球
        if ("swBean".equals(swKey)) return "10:00";      // 菜鸟金豆兑换
        if ("swSeckill".equals(swKey)) return "10:05 / 13:05 / 18:05";  // 菜鸟裹酱今日秒杀(动态三场)
        return "";
    }

    /** v1.3.11 已设置的抢购时间(优先自身 prefs, 兜底引擎覆盖文件) */
    public static String reservedTimeOf(String swKey) {
        try {
            String tk = "";
            if ("swRush".equals(swKey)) tk = "rushTime";
            else if ("swOneCent".equals(swKey)) tk = "oneCentTime";
            else if ("swMedal".equals(swKey)) tk = "medalTime";
            else if ("swParcel".equals(swKey)) tk = "parcelTime";
            else if ("swBean".equals(swKey)) tk = "beanTime";
            else if ("swShop".equals(swKey)) tk = "fishpondTime";
            else if ("swMall".equals(swKey)) tk = "mallTime";
            else if ("swSeckill".equals(swKey)) tk = "seckillTime";
            if (tk.length() == 0) return "";
            String t = timeFromPrefs(tk);
            if (t != null && !t.trim().isEmpty()) return "⏰ 已预约 " + t.trim();
            ConfigManager c = ConfigManager.load();
            if (c == null) return "";
            if ("swRush".equals(swKey)) t = c.rushTime;
            else if ("swOneCent".equals(swKey)) t = c.oneCentTime;
            else if ("swMedal".equals(swKey)) t = c.medalTime;
            else if ("swParcel".equals(swKey)) t = c.parcelTime;
            else if ("swBean".equals(swKey)) t = c.beanTime;
            if (t != null && !t.trim().isEmpty()) return "⏰ 已预约 " + t.trim();
            // SHOP_TIME_DEFAULT_TILE: 未预约时也显示该店默认抢购时间(用户给定)
            String dt = defaultTimeOfKey(swKey);
            if (dt.length() > 0) return "⏰ 抢购 " + dt;
        } catch (Throwable ignored) {
        }
        String dt2 = defaultTimeOfKey(swKey);
        return dt2.length() > 0 ? ("⏰ 抢购 " + dt2) : "";
    }

    /** v1.3.11 磁贴时间行注册表(swKey -> TextView), onResume 刷新 */
    private static final java.util.HashMap<String, android.widget.TextView> sTimeViews =
            new java.util.HashMap<>();

    /** v1.3.11 刷新所有磁贴上的已预约时间(回到主页/配置变化后调用) */
    public static void refreshReservationTimes() {
        try {
            String src = timeFromPrefs("rushTime") + "|"
                    + timeFromPrefs("oneCentTime") + "|"
                    + timeFromPrefs("medalTime") + "|"
                    + timeFromPrefs("parcelTime") + "|"
                    + timeFromPrefs("beanTime");
            ConfigManager c = ConfigManager.load();
            if (c == null && src.trim().equals("||||")) return;
            synchronized (sTimeViews) {
                for (java.util.Map.Entry<String, android.widget.TextView> e : sTimeViews.entrySet()) {
                    String sw = e.getKey();
                    String t = "";
                    if ("swRush".equals(sw)) { t = timeFromPrefs("rushTime"); if (t == null || t.trim().isEmpty()) t = c.rushTime; }
                    else if ("swOneCent".equals(sw)) t = c.oneCentTime;
                    else if ("swMedal".equals(sw)) t = c.medalTime;
                    else if ("swParcel".equals(sw)) t = c.parcelTime;
                    else if ("swBean".equals(sw)) t = c.beanTime;
                    android.widget.TextView tv = e.getValue();
                    if (tv == null) continue;
                    if (t != null && !t.trim().isEmpty()) {
                        tv.setText(t.trim().length() > 0 ? ("⏰ 已预约 " + t.trim())
                                : ("⏰ 抢购 " + defaultTimeOfKey(e.getKey())));
                        tv.setVisibility(android.view.View.VISIBLE);
                    } else {
                        tv.setVisibility(android.view.View.GONE);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static void persistReservationBySwKey(Activity act, String swKey, List<String> ids, String hhmm) {
        String joined = join(ids, ",");
        String itemKey, onKey, timeKey;
        if ("swRush".equals(swKey))      { itemKey="rushItem"; onKey="rushOn"; timeKey="rushTime"; }
        else if ("swOneCent".equals(swKey)) { itemKey="oneCentItem"; onKey="oneCentOn"; timeKey="oneCentTime"; }
        else if ("swMedal".equals(swKey))  { itemKey="medalItem"; onKey="medalOn"; timeKey="medalTime"; }
        else if ("swParcel".equals(swKey)) { itemKey="parcelItem"; onKey="parcelOn"; timeKey="parcelTime"; }
        else if ("swBean".equals(swKey))   { itemKey="beanItem"; onKey="beanOn"; timeKey="beanTime"; }
        else if ("swShop".equals(swKey))   { itemKey="fishpondItem"; onKey="fishpondOn"; timeKey="fishpondTime"; }
        else if ("swMall".equals(swKey))   { itemKey="mallItem"; onKey="mallOn"; timeKey="mallTime"; }
        else if ("swSeckill".equals(swKey)) { itemKey="seckillItem"; onKey="seckillOn"; timeKey="seckillTime"; }
        else return;
        writeEngineValue(act, itemKey, joined);
        if (hhmm != null && !hhmm.isEmpty()) writeEngineValue(act, timeKey, hhmm);
        writeEngineValue(act, onKey, "true");
        // v1.3.11 可追踪: 写入即记日志(键+值), 供对账
        try { android.util.Log.i("RhUiMatrix", "RESV-WRITE " + timeKey + "=" + hhmm + " items=" + joined); } catch (Throwable ignored) { }
    }

    /** v1.3.4 预约写引擎配置：按 label 路由 <kind>Item + 时间/开关键 */
    private static void persistReservation(Activity act, String label, List<String> ids, String hhmm) {
        String joined = join(ids, ",");
        if (label != null && label.contains("每晚八点抢兑")) {
            writeEngineValue(act, "rushItem", joined);
            if (!hhmm.isEmpty()) writeEngineValue(act, "rushTime", hhmm);
            writeEngineValue(act, "rushOn", "true");
        } else if (label != null && label.contains("一分兑")) {
            writeEngineValue(act, "oneCentItem", joined);
            if (!hhmm.isEmpty()) writeEngineValue(act, "oneCentTime", hhmm);
            writeEngineValue(act, "oneCentOn", "true");
        } else if (label != null && label.contains("勋章")) {
            writeEngineValue(act, "medalItem", joined);
            if (!hhmm.isEmpty()) writeEngineValue(act, "medalTime", hhmm);
            writeEngineValue(act, "medalOn", "true");
        } else if (label != null && label.contains("包裹星球")) {
            writeEngineValue(act, "parcelItem", joined);
            if (!hhmm.isEmpty()) writeEngineValue(act, "parcelTime", hhmm);
            writeEngineValue(act, "parcelOn", "true");
        } else if (label != null && label.contains("金豆")) {
            writeEngineValue(act, "beanItem", joined);
            if (!hhmm.isEmpty()) writeEngineValue(act, "beanTime", hhmm);
            writeEngineValue(act, "beanOn", "true");
        }
    }

    /** 今日指定 HH:mm 的北京时间 epoch ms；已过 → 明日同一时刻；参数非法返回 -1 */
    private static long parseTodayCn(int hour, int minute) {
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return -1;
        java.util.Calendar cal = java.util.Calendar.getInstance(
                java.util.TimeZone.getTimeZone("Asia/Shanghai"), java.util.Locale.CHINA);
        cal.set(java.util.Calendar.HOUR_OF_DAY, hour);
        cal.set(java.util.Calendar.MINUTE, minute);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        long t = cal.getTimeInMillis();
        if (t <= System.currentTimeMillis()) t += 24L * 3600_000L;
        return t;
    }

    private static List<String> collectChecked(LinearLayout container) {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < container.getChildCount(); i++) {
            View v = container.getChildAt(i);
            if (v instanceof CheckBox) {
                CheckBox c = (CheckBox) v;
                if (c.isChecked() && c.getTag() != null) ids.add(String.valueOf(c.getTag()));
            }
        }
        return ids;
    }

    private static void persistSel(Activity act, String selKey, List<String> ids) {
        String joined = join(ids, ",");
        act.getSharedPreferences("config", Context.MODE_PRIVATE)
                .edit().putString("sel_" + selKey, joined).apply();
        // v1.3.2 自动获取商品列表：勾选同步写进引擎配置（sel_<swKey> → <cfgKey>Items），
        // 引擎侧定时调度（RhExchange scheduler）直接读配置勾选项到点抢，
        // 无需打开模块 App —— 列表由引擎后台实时抓包自取。
        // 勋章/包裹/金豆：无既有 cfgKey，显式映射到 <kind>Item + <kind>On（自动抢启用）
        String itemKey = null, onKey = null;
        if ("swMedal".equals(selKey))       { itemKey = "medalItem"; onKey = "medalOn"; }
        else if ("swParcel".equals(selKey)) { itemKey = "parcelItem"; onKey = "parcelOn"; }
        else if ("swBean".equals(selKey))   { itemKey = "beanItem"; onKey = "beanOn"; }
        else {
            String cfgKey = cfgKeyFor(selKey);
            if (cfgKey != null) {
                itemKey = cfgKey.endsWith("On")
                        ? cfgKey.substring(0, cfgKey.length() - 2) + "Item"
                        : cfgKey + "Item";
            }
        }
        if (itemKey != null) {
            writeEngineValue(act, itemKey, joined);
            if (onKey != null && !ids.isEmpty()) writeEngineValue(act, onKey, "true");
        }
    }

    /** 引擎配置写入通用版（值任意字符串；同 writeEngineSwitch 通道） */
    private static void writeEngineValue(final Activity act, final String key, final String val) {
        new Thread(() -> {
            try {
                android.content.SharedPreferences sp =
                        act.getSharedPreferences("config", Context.MODE_PRIVATE);
                JSONObject o;
                String raw = sp.getString("config_json", null);
                if (raw != null && !raw.isEmpty()) {
                    o = new JSONObject(raw);
                } else {
                    o = new JSONObject(ConfigManager.DEFAULT_JSON);
                }
                o.put(key, val);
                sp.edit().putString("config_json", o.toString()).apply();
                java.lang.Process p = Runtime.getRuntime().exec(new String[]{
                        "su", "-c", "mkdir -p " + RhUser.hostDir() + ""
                                + " && cat > " + ConfigManager.overridePath()});
                java.io.OutputStream os = p.getOutputStream();
                os.write(o.toString().getBytes("UTF-8"));
                os.flush();
                os.close();
                p.waitFor();
                p.destroy();
            } catch (Throwable ignored) {
            }
        }, "rh-mx-val").start();
    }

    private static List<JSONObject> parseItems(String json) {
        List<JSONObject> out = new ArrayList<>();
        if (json == null) return out;
        try {
            JSONObject o = new JSONObject(json);
            JSONArray arr = o.optJSONArray("items");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) out.add(arr.getJSONObject(i));
        } catch (Throwable ignored) {
        }
        return out;
    }

    /* ==================== 小部件 ==================== */

    private static View iconView(Activity act, String icon, int tint) {
        TextView v = new TextView(act);
        int sz = dp(act, 34);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(sz, sz);
        v.setLayoutParams(ilp);
        v.setGravity(Gravity.CENTER);
        v.setText(icon);
        v.setTextSize(15f);
        v.setBackground(roundBg(tintAlpha(tint, 0.10f), dp(act, 12)));
        return v;
    }

    /** 玻璃开关：写 SP + 引擎配置双写；关闭时目标置灰 */
    private static Switch attachSwitch(final Activity act, final Tile t, final View alphaTarget) {
        if (t.swKey == null) return null;
        final Switch sw = new Switch(act);
        sw.setPadding(dp(act, 6), 0, 0, 0);
        final boolean on = switchInitial(act, t.swKey);
        sw.setChecked(on);
        applyAlpha(alphaTarget, on);
        sw.setOnClickListener(v -> {
            boolean now = sw.isChecked();
            act.getSharedPreferences("config", Context.MODE_PRIVATE)
                    .edit().putBoolean(t.swKey, now).apply();
            writeEngineSwitch(act, cfgKeyFor(t.swKey), now);
            applyAlpha(alphaTarget, now);
            Toast.makeText(act, t.title + (now ? " 已开启" : " 已关闭"), Toast.LENGTH_SHORT).show();
        });
        return sw;
    }

    /** 实心小按钮（次级动作；非玻璃，保证可点性） */
    private static Button solidBtn(Activity act, String text, int c1, int c2) {
        Button b = new Button(act);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                dp(act, 34), 1f);
        lp.setMargins(dp(act, 3), 0, dp(act, 3), 0);
        b.setLayoutParams(lp);
        b.setText(text);
        b.setTextColor(0xFF23201D);
        b.setTextSize(11f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable d = new GradientDrawable();
        d.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
        d.setColors(new int[]{c1, c2});
        d.setCornerRadius(dp(act, 10));
        b.setBackground(d);
        b.setPadding(dp(act, 4), 0, dp(act, 4), 0);
        return b;
    }

    /** 玻璃拟态：半透明白面 + 发丝描边 + 偏移/模糊投影（需彩色背景衬托） */


    /**
     * v1.3.9 新拟物卡片底(统一入口)
     *   实测: 本机上 GradientDrawable.setColor() 对已挂载 View 不生效, 纯色 setBackgroundColor 才生效
     *   所以: 先纯色, 再用 OutlineProvider + clipToOutline 做圆角(系统 elevation 提供柔和阴影)
     */
    private static void neuCard(View v, Activity act, int radiusDp) {
        try {
            v.setBackgroundColor(0xFFF2E8E0);
            final float rad = radiusDp * act.getResources().getDisplayMetrics().density;
            v.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View view, android.graphics.Outline outline) {
                    int w = view.getWidth(), h = view.getHeight();
                    if (w > 0 && h > 0) outline.setRoundRect(0, 0, w, h, rad);
                }
            });
            v.setClipToOutline(true);
        } catch (Throwable t) {
            try { v.setBackgroundColor(0xFFF2E8E0); } catch (Throwable ignored) { }
        }
    }


    private static void glassify(Activity act, View v, int radiusDp, float elevationDp) {
        // v1.3.9 新拟物: 纯色圆角 + 系统 elevation 真实柔和阴影(不用偏移色块, 避免撕裂毛边)
        try {
            neuCard(v, act, 16);
            v.setElevation(dp(act, Math.max(2, (int) elevationDp)));
            v.setClipToOutline(true);
        } catch (Throwable ignored) {
        }
    }

    private static void applyAlpha(View target, boolean on) {
        // v1.3.9 卡片本体保持不透明(半透明会让米白卡片叠在深色底上变成深灰),
        // 只把图标与文字淡化, 表达"该功能已关闭"
        try {
            if (target == null) return;
            target.setAlpha(1f);
            if (target instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) target;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    if (c instanceof android.widget.ImageView) {
                        c.setAlpha(on ? 1f : 0.45f);
                    } else if (c instanceof android.widget.TextView) {
                        c.setAlpha(on ? 1f : 0.62f);
                    } else if (c instanceof android.view.ViewGroup) {
                        android.view.ViewGroup cg = (android.view.ViewGroup) c;
                        for (int j = 0; j < cg.getChildCount(); j++) {
                            View cc = cg.getChildAt(j);
                            if (cc instanceof android.widget.TextView) {
                                cc.setAlpha(on ? 1f : 0.62f);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 磁贴开关初始态。有引擎配置键 → 读 config_json（与引擎同源）；
     * 纯手动触发类（无引擎键）→ 读本地 SP（只影响磁贴置灰/可否点击）。
     */
    private static boolean switchInitial(Activity act, String swKey) {
        String cfgKey = cfgKeyFor(swKey);
        if (cfgKey == null) return spRead(act, swKey, true);
        try {
            android.content.SharedPreferences sp =
                    act.getSharedPreferences("config", Context.MODE_PRIVATE);
            String raw = sp.getString("config_json", null);
            if (raw == null || raw.isEmpty()) raw = ConfigManager.DEFAULT_JSON;
            JSONObject o = new JSONObject(raw);
            return o.optBoolean(cfgKey, true);
        } catch (Throwable t) {
            return spRead(act, swKey, true);
        }
    }

    /**
     * 磁贴开关 key → 引擎 config_json 里的真实键。
     */
    private static String cfgKeyFor(String swKey) {
        if (swKey == null) return null;
        switch (swKey) {
            case "swCnFind":     return "cainiaoFindOn";
            case "swCnTask":     return "cainiaoTaskOn";
            case "swLottery":    return "cainiaoLotteryOn";
            case "swMall":       return "cainiaoMallOn";
            case "swSeckill":    return "cainiaoSeckillOn";
            case "swRush":       return "rushOn";
            case "swOneCent":    return "oneCentOn";
            case "swShop":       return "exchangeOn";
            case "swBagAll":     return "bagAllOn";
            case "swPond":       return "pond";
            case "swPolishTile": return "polish";
            case "swMember":     return "memberSigninOn";
            default:             return null;   // 手动触发类：无引擎开关，不写
        }
    }

    /**
     * 把磁贴开关状态写进引擎真正读取的配置（config_json + su 双写 sdcard 覆盖文件）。
     */
    private static void writeEngineSwitch(final Activity act, final String cfgKey, final boolean val) {
        if (cfgKey == null) return;
        new Thread(() -> {
            try {
                android.content.SharedPreferences sp =
                        act.getSharedPreferences("config", Context.MODE_PRIVATE);
                JSONObject o;
                String raw = sp.getString("config_json", null);
                if (raw != null && !raw.isEmpty()) {
                    o = new JSONObject(raw);
                } else {
                    o = new JSONObject(ConfigManager.DEFAULT_JSON);
                }
                o.put(cfgKey, val);
                sp.edit().putString("config_json", o.toString()).apply();
                java.lang.Process p = Runtime.getRuntime().exec(new String[]{
                        "su", "-c", "mkdir -p " + RhUser.hostDir() + ""
                                + " && cat > " + ConfigManager.overridePath()});
                java.io.OutputStream os = p.getOutputStream();
                os.write(o.toString().getBytes("UTF-8"));
                os.flush();
                os.close();
                p.waitFor();
                p.destroy();
            } catch (Throwable ignored) {
            }
        }, "rh-mx-sw").start();
    }

    private static boolean spRead(Context act, String key, boolean def) {
        try {
            return act.getSharedPreferences("config", Context.MODE_PRIVATE).getBoolean(key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /* ==================== 动作 helpers ==================== */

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

    private static void runBg(final Activity act, final String label, final Fn fn) {
        final String cmd = socketCmdFor(label);
        if (cmd != null) {
            new Thread(() -> {
                final String r = MainActivity.socketCmd(cmd);
                if (r == null || !r.contains("OK")) {
                    Context ctx = FishMtopHook.appCtx;
                    String rep = ctx != null ? fn.apply(ctx) : "闲鱼未运行，先打开闲鱼";
                    act.runOnUiThread(() -> MainActivity.showTextDialog(act, label, rep));
                    return;
                }
                String rep = waitReport(reportFileFor(label), 90);
                act.runOnUiThread(() -> MainActivity.showTextDialog(act, label, rep));
            }, "rh-mx-" + label).start();
            return;
        }
        new Thread(() -> {
            Context ctx = FishMtopHook.appCtx;
            if (ctx == null) {
                final String tip = isCainiaoLabel(label)
                        ? "菜鸟未运行，先打开菜鸟" : "闲鱼未运行，先打开闲鱼";
                act.runOnUiThread(() -> Toast.makeText(act,
                        tip, Toast.LENGTH_LONG).show());
                return;
            }
            String r = fn.apply(ctx);
            act.runOnUiThread(() -> MainActivity.showTextDialog(act, label, r));
        }, "rh-mx-" + label).start();
    }

    /** 该功能归属菜鸟(点开提示应为"菜鸟未运行") */
    static boolean isCainiaoLabel(String label) {
        if (label == null) return false;
        return label.contains("裹酱") || label.contains("菜鸟") || label.contains("秒杀")
                || label.contains("地图寻宝") || label.contains("星球任务")
                || label.contains("攒金豆") || label.contains("红包") || label.contains("夺宝")
                || label.contains("包裹星球") || label.contains("金豆");
    }

    /**
     * 菜鸟任务统一入口：广播定向到菜鸟进程执行(菜鸟域接口必须在菜鸟进程发)，
     * 完成后读公共目录 /sdcard/Download/rh_cainiao_task.txt 的报告。
     */
    /** 菜鸟任务广播执行(在菜鸟进程内跑, 报告回传后显示) */
    private static void runCainiaoBroadcast(final Activity act, final String label, final String api) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Intent i = new Intent("caiyu.MTOP_CALL");
                    i.setPackage("com.cainiao.wireless");
                    i.putExtra("api", api);
                    act.sendBroadcast(i);
                } catch (Throwable ignored) {
                }
                String r = waitPrivateReport(label.contains("找裹酱")
                        ? "rh_cainiao_find.txt" : "rh_cainiao_task.txt", 90);
                final String rep = r;
                act.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        MainActivity.showTextDialog(act, label,
                                rep == null || rep.trim().isEmpty()
                                        ? "菜鸟任务未产出报告（菜鸟进程未运行？）" : rep);
                    }
                });
            }
        }, "rh-cn-bc-" + label).start();
    }


    private static void runCainiaoTasks(final Activity act, final String label) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                // v1.3.7 先把菜鸟拉热(打开裹酱页产生真实交互, mtopsdk 上下文才热)
                try {
                    Intent w = new Intent(Intent.ACTION_VIEW,
                            android.net.Uri.parse("https://page.cainiao.com/mcn/cainiao-score/web/index.html"));
                    // 注意: VIEW intent 用 setPackage 无法被解析, 必须显式 component
                    w.setComponent(new android.content.ComponentName("com.cainiao.wireless",
                            "com.cainiao.wireless.thirdroute.OpenGuoGuoUrlActivity"));
                    w.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    act.startActivity(w);
                } catch (Throwable ignored) {
                }
                try { Thread.sleep(20000); } catch (InterruptedException ignored) { }
                try {
                    Intent i = new Intent("caiyu.MTOP_CALL");
                    i.setPackage("com.cainiao.wireless");
                    i.putExtra("api", "__CAINIAO_TASKS__");
                    act.sendBroadcast(i);
                } catch (Throwable t) { }
                // 报告由收割器搬到【菜鱼私有目录】(App 一定有权限读); 公共目录作兜底
                String rep = waitPrivateReport("rh_cainiao_task.txt", 90);
                if (rep == null) rep = waitPublicReport("rh_cainiao_task.txt", 5);
                final String r = rep;
                act.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        MainActivity.showTextDialog(act, label,
                                r == null || r.trim().isEmpty()
                                        ? "菜鸟任务未产出报告（菜鸟进程未运行？）" : r);
                    }
                });
            }
        }, "rh-cn-task-" + label).start();
    }

    /** 读菜鱼 App 私有目录报告(/data/data/caiyu.app/files/<name>)——App 自己一定有权限 */
    private static String waitPrivateReport(String name, int waitSec) {
        try {
            java.io.File f = new java.io.File(act0FilesDir(), name);
            long deadline = System.currentTimeMillis() + waitSec * 1000L;
            long lastSize = -1;
            while (System.currentTimeMillis() < deadline) {
                if (f.exists() && f.length() > 0) {
                    long sz = f.length();
                    if (sz != lastSize) {
                        byte[] b = new byte[(int) sz];
                        java.io.FileInputStream in = new java.io.FileInputStream(f);
                        in.read(b);
                        in.close();
                        String s = new String(b, "UTF-8");
                        if (s != null && s.trim().length() > 0) {
                            lastSize = sz;
                            return s;
                        }
                    }
                }
                Thread.sleep(1200);
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 当前 Activity 的 files 目录(拿不到时回落到模块私有目录常量) */
    private static java.io.File act0FilesDir() {
        try {
            java.lang.reflect.Field fld = android.app.Activity.class.getField("mMainThread");
            Object t = fld.get(null);
            java.lang.reflect.Method m = t.getClass().getMethod("getApplication");
            Object app = m.invoke(t);
            java.io.File d = ((android.content.Context) app).getFilesDir();
            if (d != null) return d;
        } catch (Throwable ignored) {
        }
        return new java.io.File("/data/data/caiyu.app/files");
    }

    /** 读公共目录报告(/sdcard/Download/<name>)，等待最多 waitSec 秒 */
    private static String waitPublicReport(String name, int waitSec) {
        try {
            java.io.File f = new java.io.File(
                    new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Download"), name);
            long deadline = System.currentTimeMillis() + waitSec * 1000L;
            while (System.currentTimeMillis() < deadline) {
                if (f.exists() && f.length() > 0) {
                    byte[] b = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    in.read(b);
                    in.close();
                    String s = new String(b, "UTF-8");
                    if (s != null && s.trim().length() > 0) return s;
                }
                Thread.sleep(1000);
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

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

    private static String reportFileFor(String label) {
        if (label == null) return null;
        if (label.contains("地图寻宝")) return "rh_treasure_report.txt";
        if (label.contains("找裹酱") || label.contains("赚裹酱") || label.contains("夺宝"))
            return "rh_cainiao_run.txt";
        if (label.contains("星球任务") || label.contains("开包裹")) return "rh_parcel_run.txt";
        if (label.contains("攒金豆")) return "rh_redpacket_run.txt";
        return null;
    }

    private static String callEngine(String cls, String method, Context ctx) {
        return callEngine(cls, method, ctx, null);
    }

    private static String callEngine(String cls, String method, Context ctx, String arg) {
        try {
            Class<?> c = Class.forName("caiyu." + cls);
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

    private static void showList(final Activity act, final String label, final Fn fn) {
        showList(act, label, fn, "");   // v1.3.11 无 swKey 调用点兜底(列表页内按 label 反推)
    }

    private static void showList(final Activity act, final String label, final Fn fn, final String swKey) {
        new Thread(() -> {
            // v1.3.2：改用长超时通道（同 fetchItems——同步列表需引擎逐候选探测，4s 必超时）
            String json = null;
            String cmd = listCmdFor(label);
            if (cmd != null) {
                String r = MainActivity.socketCmdLong(cmd, 20_000L);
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

    /* ==================== 实时数量 ==================== */

    private static String countOf(String cls, String method) {
        try {
            Class<?> c = Class.forName("caiyu." + cls);
            Object v = null;
            try {
                v = c.getMethod(method).invoke(null);
            } catch (NoSuchMethodException nsme) {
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

    private static GradientDrawable roundBg(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private static String join(List<String> l, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(l.get(i));
        }
        return sb.toString();
    }

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }
}
