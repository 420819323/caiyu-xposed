package caiyu.app;

import android.app.Activity;
import android.os.Handler;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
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
 * v1.3.4 抢购商品列表独立页（GrabListActivity）：
 *  - 点击抢购商店磁贴进入（不再是首页内联折叠——列表全屏，勾选/预约一页完成）
 *  - 打开即显示 RhListCache 缓存（零等待），后台静默刷新
 *  - 勾选持久化 sel_<swKey>；「预约」写引擎配置（到点自动抢，关 App 也执行）
 *  - 返回键/顶部←返回首页
 */
public class GrabListActivity extends Activity {

    private String label;      // 商店名（每晚八点抢兑/勋章商店...）
    private String swKey;      // 磁贴开关键（sel_ 持久化 + 引擎配置路由）
    private LinearLayout listBox;
    private TextView statusTv;
    private TextView tokenLine;
    /** v1.3.11 数据来源指示(实时直调/档案缓存/官方空架), 错乱可见化 */
    private String dataSource = "";
    private final List<JSONObject> itemsRef = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        label = getIntent() == null || getIntent().getStringExtra("label") == null
                ? "商品列表" : getIntent().getStringExtra("label");
        swKey = getIntent() == null || getIntent().getStringExtra("swKey") == null
                ? "" : getIntent().getStringExtra("swKey");

        boolean dark = false;   // v1.3.9 强制浅色新拟物(背景已改暖米白, 配色必须同步, 否则浅字压浅底看不清)
        int bg = dark ? 0xFFF2E8E0 : 0xFFF4F6FA;
        int textMain = dark ? 0xFF23201D : 0xFF23201D;
        int textSub = dark ? 0xFF6E655E : 0xFF6E655E;

        LinearLayout root = new LinearLayout(this);
        root.setId(View.generateViewId());
        try { root.setBackgroundResource(R.drawable.bg_neu_page); } catch (Throwable ignored) { }
        root.setOrientation(LinearLayout.VERTICAL);
        // v1.3.9 新拟物: 暖米白底
        try { root.setBackgroundResource(R.drawable.bg_neu_page); } catch (Throwable ignored) { root.setBackgroundColor(0xFFF2E8E0); }
        root.setPadding(dp(14), dp(10), dp(14), dp(10));
        setContentView(root);

        // —— 顶栏：← 标题 ——
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this);
        back.setText("←");
        back.setTextSize(20f);
        back.setTextColor(textMain);
        back.setPadding(dp(4), dp(4), dp(14), dp(4));
        back.setOnClickListener(v -> finish());
        head.addView(back);
        TextView title = new TextView(this);
        title.setText(label + " · 商品列表");
        title.setTextSize(16f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(textMain);
        head.addView(title);
        root.addView(head);

        // —— 状态行（数量/刷新中/来源）——
        statusTv = new TextView(this);
        tokenLine = new TextView(this);
        tokenLine.setTextSize(11.5f);
        tokenLine.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tokenLine.setTextColor(0xFF2F4BD0);
        tokenLine.setVisibility(android.view.View.GONE);
        statusTv.setTextColor(textSub);
        statusTv.setTextSize(11f);
        statusTv.setPadding(dp(4), dp(6), dp(4), dp(6));
        statusTv.setText("加载中…");
        root.addView(statusTv);
        root.addView(tokenLine);

        // —— 按钮行：刷新 / 立即抢购 / 预约到点抢 ——
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(dp(2), dp(2), dp(2), dp(8));
        TextView btnRefresh = pill(this, "刷新列表", 0xFF3B7CFF, 0xFF1E9BFF);
        TextView btnNow = pill(this, "立即抢购", 0xFFFF8A00, 0xFFE6780A);
        TextView btnTimer = pill(this, "预约到点抢", 0xFF22C55E, 0xFF0FA94F);
        btnRefresh.setOnClickListener(v -> fetch(false));
        btnNow.setOnClickListener(v -> grab(true, 0));
        btnTimer.setOnClickListener(v -> showReserveDialog());
        btnRow.addView(btnRefresh);
        btnRow.addView(btnNow);
        btnRow.addView(btnTimer);
        root.addView(btnRow);

        // —— 商品列表（全屏滚动）——
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setScrollbarFadingEnabled(false);
        scroll.addView(listBox);
        root.addView(scroll);

        // 打开即显示缓存（零等待），后台刷新
        fetch(true);
        // v1.3.6 打开后每 60 秒自动刷新一次商品(到点前货架会变), 用户无需手点
        autoRefreshHandler.postDelayed(autoRefreshRunnable(), 60_000L);
    }

    private final Handler autoRefreshHandler = new Handler(android.os.Looper.getMainLooper());

    private Runnable autoRefreshRunnable() {
        return new Runnable() {
            @Override
            public void run() {
                fetch(false);
                autoRefreshHandler.postDelayed(this, 60_000L);
            }
        };
    }

    @Override
    protected void onDestroy() {
        try { autoRefreshHandler.removeCallbacksAndMessages(null); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    /** v1.3.5 本地离线缓存文件（App files 目录，跨进程持久，打开秒显） */
    private java.io.File offlineFile() {
        return new java.io.File(getFilesDir(), "shelf_" + label.hashCode() + ".json");
    }


    /** v1.3.11 头部代币行: 按商店显示对应代币数量 */
    private void refreshShopTokenLine() {
        try {
            if (tokenLine == null) return;
            final String lab = label == null ? "" : label;
            final String key;
            if (lab.contains("一分兑") || lab.contains("闲鱼币")) key = "coin";
            else if (lab.contains("鱼塘")) key = "fishpond";
            else if (lab.contains("勋章")) key = "medal";
            else if (lab.contains("包裹星球")) key = "fragment";
            else if (lab.contains("金豆")) key = "bean";
            else if (lab.contains("秒杀") || lab.contains("裹酱")) key = "guojiang";
            else key = "";
            if (key.length() == 0) { tokenLine.setVisibility(android.view.View.GONE); return; }
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String r = MainActivity.socketCmd("SHOP_COUNTS");
                    String val = "";
                    String name = "";
                    try {
                        org.json.JSONObject o = new org.json.JSONObject(r == null ? "{}" : r);
                        val = String.valueOf(o.optString(key, ""));
                        if ("coin".equals(key)) name = "🪙 闲鱼币";
                        else if ("medal".equals(key)) name = "🏅 勋章";
                        else if ("fragment".equals(key)) name = "🧩 碎片";
                        else if ("bean".equals(key)) name = "🫘 金豆";
                        else if ("guojiang".equals(key)) name = "🥫 菜鸟裹酱";
                        else if ("fishpond".equals(key)) name = "🎣 鱼塘任务进度";
                    } catch (Throwable ignored) { }
                    final String out = (val.length() == 0 || "-1".equals(val) || "null".equals(val))
                            ? "" : (name + "  " + val);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                if (out.length() == 0) {
                                    tokenLine.setVisibility(android.view.View.GONE);
                                } else {
                                    tokenLine.setText(out);
                                    tokenLine.setText(out + "  ·  " + dataSource);
                                    tokenLine.setVisibility(android.view.View.VISIBLE);
                                }
                            } catch (Throwable ignored) { }
                        }
                    });
                }
            }, "rh-shop-token").start();
        } catch (Throwable ignored) {
        }
    }


    /** v1.3.11 引擎逐店直调(最优先): pointbank 系按 pointProductCode 拉本店真实商品 */
    private String shelfFromEngine() {
        try {
            String code = shelfCodeOfLabel(label);
            if (code == null || code.length() == 0) return null;
            // ① 官方页面捕获(WebCap 按码归档) —— 与官方页面显示逐条一致的真源
            String cap = MainActivity.socketCmd("SHELF_FILE " + code);
            if (cap != null && cap.length() > 100 && !cap.contains("FAIL_SYS_")) {
                dataSource = "来源: 官方页面捕获";
                try {
                    java.io.File f2 = new java.io.File(getFilesDir(), "caiyu_shelf_" + code + ".json");
                    java.io.FileWriter w2 = new java.io.FileWriter(f2, false);
                    w2.write(cap); w2.close();
                } catch (Throwable ignored) { }
                return cap;
            }
            // ② 直调兜底
            String r = MainActivity.socketCmd("SHELF " + code);
            if (r == null || r.length() < 100 || !r.contains("\"items\"")) return null;
            if (r.contains("FAIL_SYS_")) return null;
            // 成功: 存进自己的私有目录当缓存(App 可写自己的目录)
            try {
                java.io.File f = new java.io.File(getFilesDir(), "caiyu_shelf_" + code + ".json");
                java.io.FileWriter w = new java.io.FileWriter(f, false);
                w.write(r);
                w.close();
            } catch (Throwable ignored) { }
            return r;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 标签 -> pointProductCode（各码为引擎内历史抓包实锤锚定，勿改） */
    private String shelfCodeOfLabel(String lab) {
        if (lab == null) return null;
        if (lab.contains("一分兑")) return "XIANYU_BEAN";
        if (lab.contains("鱼塘")) return "FISH_POND_ANT_ENERGY";
        if (lab.contains("勋章")) return "XIANYU_MEDAL";
        if (lab.contains("包裹星球")) return "PARCEL_SHOP";
        if (lab.contains("秒杀")) return "CN_SECKILL";
        if (lab.contains("裹酱商城")) return "CN_MALL";
        return null;
    }

    private String readOffline() {
        // v1.3.11 最优先: 【页面快照】—— 真身 H5 页被打开时 WebCap 捕获的官方货架
        //   (今晨对账实锤: 这是与官方页面显示完全一致的数据源; SHELF 直调只作兜底)
        try {
            String ps = MainActivity.socketCmd("LIST_CACHE " + label);
            if (ps != null && ps.contains("page-snapshot") && ps.contains("\"items\":[{")) {
                org.json.JSONObject po = new org.json.JSONObject(ps);
                org.json.JSONArray pa = po.optJSONArray("items");
                if (pa != null && pa.length() > 0) {
                    dataSource = "来源: 页面快照(官方页面实拍)";
                    return ps;
                }
            }
        } catch (Throwable ignored) { }
        // ② 引擎逐店直调(实时)
        String live = shelfFromEngine();
        if (live != null) { dataSource = "来源: 引擎实时直调"; return live; }
        // ②b 页面快照兜底
        try {
            String ps = MainActivity.socketCmd("LIST_CACHE " + label);
            if (ps != null && ps.contains("page-snapshot") && ps.contains("items")) return ps;
        } catch (Throwable ignored) { }
        dataSource = "来源: 档案缓存(可能过期)";
        // v1.3.11 实时拉不到(场次间/风控) -> 清掉历史串档旧档, 宁可显示"官方当前无商品"也不显示错商品
        try {
            String lc = shelfCodeOfLabel(label);
            if (lc != null) new java.io.File(getFilesDir(), "caiyu_shelf_" + lc + ".json").delete();
            // 一次性清理旧收割器写的错码档案(内容全是 pointbank 混杂数据)
            String[] stale = {"caiyu_shelf_BEAN.json", "caiyu_shelf_MALL.json",
                    "caiyu_shelf_PACKAGE_STAR.json", "caiyu_shelf_XIANYU_BEAN.json",
                    "caiyu_shelf_XIANYU_MEDAL.json", "caiyu_shelf_FISH_POND_ANT_ENERGY.json"};
            for (String sn : stale) new java.io.File(getFilesDir(), sn).delete();
        } catch (Throwable ignored) { }
        // v1.3.7 多路径回退(根治分身空白):
        //   ① 当前用户 files/shelf_<hash>.json
        //   ② 公共目录 Download/caiyu_shelf_<code>.json  <- 所有用户可读, 分身靠它
        //   ③ 引擎 cache / external files 同名文件
        String r = readFileSafe(offlineFile());
        if (r != null) return r;
        String code = archiveCodeOf(label);
        if (code != null) {
            try {
                // v1.3.9 ① 菜鱼私有目录档案(收割器搬运+chown, App 一定有权限)
                //    公共目录 Download 是 660 root 组权限 -> App 读不到(EACCES) -> 列表一直空
                r = readFileSafe(new java.io.File(getFilesDir(), "caiyu_shelf_" + code + ".json"));
                if (r != null) return r;
                // v1.3.9 ② 外部 cache / 外部 files(收割器也可能放这里)
                r = readFileSafe(new java.io.File(getExternalCacheDir(), "caiyu_shelf_" + code + ".json"));
                if (r != null) return r;
                r = readFileSafe(new java.io.File(getExternalFilesDir(null),
                        "caiyu_shelf_" + code + ".json"));
                if (r != null) return r;
                // v1.3.9 ③ 公共目录(部分机型 App 可读)
                java.io.File dl = new java.io.File(
                        android.os.Environment.getExternalStorageDirectory(), "Download");
                r = readFileSafe(new java.io.File(dl, "caiyu_shelf_" + code + ".json"));
                if (r != null) return r;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 标签 -> 公共档案 code */
    private static String archiveCodeOf(String label) {
        if (label == null) return null;
        if (label.contains("金豆")) return "BEAN";
        if (label.contains("包裹星球")) return "PACKAGE_STAR";
        if (label.contains("一分兑")) return "XIANYU_BEAN";
        if (label.contains("礼品店")) return "FISH_POND_ANT_ENERGY";
        if (label.contains("勋章")) return "XIANYU_MEDAL";
        if (label.contains("裹酱商城")) return "MALL";
        if (label.contains("秒杀")) return "SECKILL";
        return null;
    }

    private static String readFileSafe(java.io.File f) {
        try {
            if (f == null || !f.exists() || f.length() < 20) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(b);
            in.close();
            if (n <= 0) return null;
            String s = new String(b, 0, n, "UTF-8");
            return s.contains("\"items\":[") ? s : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private void saveOffline(String json) {
        try {
            if (json == null || !json.contains("\"items\":[{")) return;
            java.io.FileWriter w = new java.io.FileWriter(offlineFile(), false);
            w.write(json); w.close();
        } catch (Throwable ignored) { }
    }

    /** 三级取列表：本地离线秒显 → 引擎缓存 → 现场拉 → 成功即写离线 */
    private void fetch(boolean cacheFirst) {
        statusTv.setText(cacheFirst ? "加载缓存…" : "刷新中…");
        new Thread(() -> {
            String json = null;
            if (cacheFirst) {
                // 0) 引擎内存缓存（最新货架，优先）
                String cached = MainActivity.socketCmd("LIST_CACHE " + label);
                if (cached != null && cached.contains("\"items\":[{")) {
                    json = cached;
                    saveOffline(cached);
                }
                // 1) 本地离线缓存（引擎不在线时兜底显示）
                if (json == null) json = readOffline();
            }
            final boolean fromCache = json != null;
            if (json == null) {
                // v1.3.5 菜鸟商店：先读菜鸟进程内直调落盘的商品列表
                if (label.contains("裹酱商城") || label.contains("秒杀") || label.contains("夺宝")) {
                    try {
                        java.io.File nf = new java.io.File(getCacheDir(), "../com.cainiao.wireless/cache/rh_native_mall.txt");
                        if (!nf.exists()) nf = new java.io.File("/storage/emulated/0/Android/data/com.cainiao.wireless/cache/rh_native_mall.txt");
                        if (nf.exists()) {
                            byte[] b = new byte[(int) nf.length()];
                            java.io.FileInputStream in = new java.io.FileInputStream(nf);
                            in.read(b); in.close();
                            String nativeJson = new String(b, "UTF-8");
                            if (nativeJson.contains("\"items\":[{")) json = nativeJson;
                        }
                    } catch (Throwable ignored) { }
                }
            }
            if (json == null) {
                String cmd = listCmdFor(label);
                if (cmd != null) {
                    String r = MainActivity.socketCmdLong(cmd, 20_000L);
                    if (r != null && r.trim().startsWith("{")) json = r;
                }
            }
            final String j = json;
            if (j != null && !fromCache) saveOffline(j); // 现场拉成功 → 写离线
            final boolean emptyShelf = j != null && !j.contains("\"items\":[{");
            runOnUiThread(() -> {
                if (j != null) {
                    render(parseItems(j), fromCache);
                    refreshShopTokenLine();
                    if (emptyShelf) statusTv.setText("本场次暂无商品（10:00/20:00 场次开抢前自动上架，引擎到点自动抢）");
        if (dataSource.length() > 0) statusTv.setText(statusTv.getText() + "  |  " + dataSource + " · 官方当前无商品");
                } else {
                    statusTv.setText("列表获取失败——点「刷新列表」重试");
                }
            });
            if (fromCache) {
                String cmd = listCmdFor(label);
                if (cmd != null) MainActivity.socketCmd(cmd); // 静默刷新引擎侧
            }
        }, "rh-grablist-" + label).start();
    }

    private void render(List<JSONObject> items, boolean fromCache) {
        itemsRef.clear();
        itemsRef.addAll(items);
        boolean dark = false;   // v1.3.9 强制浅色新拟物(背景已改暖米白, 配色必须同步, 否则浅字压浅底看不清)
        int textMain = dark ? 0xFF23201D : 0xFF23201D;
        listBox.removeAllViews();
        String cnt = MainActivity.liveCountOf(label);
        String src = fromCache ? "缓存" : "实时";
        statusTv.setText((cnt == null ? "" : cnt + "  ·  ")
                + "共 " + items.size() + " 件（" + src + "）");
        if (items.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("当前无商品（场次未开或候选接口无响应）——稍后点「刷新列表」重试");
            empty.setTextColor(textMain);
            empty.setTextSize(12f);
            empty.setPadding(dp(4), dp(16), dp(4), dp(4));
            listBox.addView(empty);
            return;
        }
        String sel = getSharedPreferences("config", MODE_PRIVATE)
                .getString("sel_" + swKey, "");
        Set<String> selSet = new HashSet<>(Arrays.asList(sel.split(",")));
        for (final JSONObject it : items) {
            final String id = it.optString("benefitId", it.optString("id", ""));
            // v1.3.5 兼容页面快照字段：商品名在 title（页面响应）/name（引擎直调响应）
            String name = it.optString("title", it.optString("name", "?"));
            String price = it.optString("priceText", it.optString("price", ""));
            String ot = it.optString("startTimeStamp", it.optString("openTime", ""));
            long otMs = ot.matches("\\d{10,13}") ? (ot.length() >= 13 ? Long.parseLong(ot)
                    : Long.parseLong(ot) * 1000L) : -1;
            String otStr = "";
            if (otMs > 0) {
                try {
                    java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                            "MM-dd HH:mm", java.util.Locale.US);
                    f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
                    otStr = "  开抢 " + f.format(new java.util.Date(otMs));
                } catch (Throwable ignored) {
                }
            }
            android.widget.CheckBox cb = new android.widget.CheckBox(this);
            cb.setText(name + (price.isEmpty() ? "" : "  ·  " + price) + otStr);
            cb.setTextColor(textMain);
            cb.setTextSize(12.5f);
            cb.setPadding(dp(2), dp(7), dp(2), dp(7));
            cb.setTag(id);
            cb.setChecked(!id.isEmpty() && selSet.contains(id));
            cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton v, boolean checked) {
                    persistSel();
                }
            });
            listBox.addView(cb);
        }
    }

    private void persistSel() {
        List<String> ids = collectChecked();
        getSharedPreferences("config", MODE_PRIVATE).edit()
                .putString("sel_" + swKey, join(ids, ",")).apply();
        // 引擎配置同步（到点自动抢读这里）
        RhUiMatrix.persistReservationBySwKey(this, swKey, ids, null);
    }

    private void grab(boolean now, long atMs) {
        List<String> ids = collectChecked();
        if (ids.isEmpty()) {
            Toast.makeText(this, "请先勾选要抢购的商品", Toast.LENGTH_SHORT).show();
            return;
        }
        MainActivity.doGrab(this, label, itemsRef, ids, now, atMs);
    }

    /** 预约对话框（HH:mm；写引擎配置到点自动抢） */
    private void showReserveDialog() {
        List<String> ids = collectChecked();
        if (ids.isEmpty()) {
            Toast.makeText(this, "请先勾选要抢购的商品", Toast.LENGTH_SHORT).show();
            return;
        }
        // ===== 官方上架/开抢时间(从商品字段归纳) =====
        java.util.LinkedHashSet<String> official = new java.util.LinkedHashSet<>();
        int onShelf = 0;
        for (JSONObject it : itemsRef) {
            String t = it.optString("startTimeStamp", it.optString("openTime", ""));
            if (t != null && t.length() >= 4) {
                official.add(t.trim());
                onShelf++;
            }
            if (official.size() >= 3) break;
        }
        StringBuilder off = new StringBuilder();
        if (official.isEmpty()) {
            off.append("官方场次：每日 10:00 / 20:00（当前档案未带上架时间）");
        } else {
            off.append("官方上架/开抢时间（已上架 ").append(onShelf).append(" 件）：");
            boolean first = true;
            for (String t : official) {
                if (!first) off.append("  ·  ");
                off.append(t);
                first = false;
            }
        }
        // ===== 视图 =====
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        wrap.setPadding(p, dp(8), p, 0);

        TextView offTv = new TextView(this);
        String cur = RhUiMatrix.reservedTimeOf(swKey);
        offTv.setText(off.toString()
                + (cur.length() > 0 ? ("\\n" + "当前已预约：" + cur.replace("⏰ ", "")) : ""));
        offTv.setTextSize(12f);
        offTv.setTextColor(0xFF2F4BD0);
        offTv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        wrap.addView(offTv);

        TextView cap = new TextView(this);
        cap.setText("自定义抢购时间（点选或手输）：");
        cap.setTextSize(11.5f);
        cap.setTextColor(0xFF57504A);
        cap.setPadding(0, dp(10), 0, dp(4));
        wrap.addView(cap);

        // 快捷时间选项
        final String[] opts = {"10:00", "20:00", "21:00", "22:00", "商品自带"};
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("如 20:00（留空=按商品自带开抢时间）");
        et.setSingleLine(true);
        et.setInputType(android.text.InputType.TYPE_CLASS_DATETIME
                | android.text.InputType.TYPE_DATETIME_VARIATION_TIME);
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        for (final String o : opts) {
            TextView c = new TextView(this);
            c.setText(o);
            c.setTextSize(12f);
            c.setPadding(dp(12), dp(6), dp(12), dp(6));
            c.setOnClickListener(v -> {
                boolean sel = Boolean.TRUE.equals(c.getTag());
                for (int i = 0; i < chipRow.getChildCount(); i++) {
                    TextView other = (TextView) chipRow.getChildAt(i);
                    other.setTag(Boolean.FALSE);
                    other.setBackgroundColor(0xFFEBDFD2);
                    other.setTextColor(0xFF57504A);
                }
                if (!sel) {
                    c.setTag(Boolean.TRUE);
                    c.setBackgroundColor(0xFF2F4BD0);
                    c.setTextColor(0xFFFFFFFF);
                    if (!"商品自带".equals(o)) et.setText(o);
                    else et.setText("");
                } else {
                    et.setText("");
                }
            });
            chipRow.addView(c);
        }
        wrap.addView(chipRow);
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ep.topMargin = dp(10);
        wrap.addView(et, ep);

        new android.app.AlertDialog.Builder(this)
                .setTitle("预约到点抢 · " + label)
                .setMessage("确定后写入引擎：到点自动多线程抢购，模块 App 关闭也执行。")
                .setView(wrap)
                .setPositiveButton("确定预约", (d, w) -> {
                    String sv = et.getText() == null ? "" : et.getText().toString().trim();
                    String hhmm = "";
                    if (!sv.isEmpty()) {
                        java.util.regex.Matcher m = java.util.regex.Pattern
                                .compile("(\\d{1,2}):(\\d{2})").matcher(sv);
                        if (!m.find()) {
                            Toast.makeText(this, "格式不对（HH:mm）", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        hhmm = String.format(java.util.Locale.US, "%02d:%02d",
                                Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
                    }
                    RhUiMatrix.persistReservationBySwKey(this, swKey, ids, hhmm);
                    Toast.makeText(this, hhmm.isEmpty()
                            ? "已预约 " + ids.size() + " 项（按商品自带时间 " + off + "）"
                            : "已预约 " + ids.size() + " 项，" + hhmm + " 自动抢", Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private List<String> collectChecked() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < listBox.getChildCount(); i++) {
            View v = listBox.getChildAt(i);
            if (v instanceof android.widget.CheckBox) {
                android.widget.CheckBox c = (android.widget.CheckBox) v;
                if (c.isChecked() && c.getTag() != null) ids.add(String.valueOf(c.getTag()));
            }
        }
        return ids;
    }

    private String listCmdFor(String label) {
        if (label == null) return null;
        // v1.3.5 实测定版：medal 路径（40001 全量货架 23 件 SUCCESS）是唯一稳定有货链路，
        // rush/onecent/shopListNow 手拼 data 全部超时/空 → 统一走 EXCHANGE_LIST medal
        if (label.contains("每晚八点抢兑")) return "EXCHANGE_LIST medal";
        if (label.contains("一分兑")) return "EXCHANGE_LIST medal";
        if (label.contains("鱼塘礼品店")) return "EXCHANGE_LIST medal";
        if (label.contains("勋章")) return "EXCHANGE_LIST medal";
        if (label.contains("包裹星球")) return "EXCHANGE_LIST parcel";
        if (label.contains("金豆")) return "EXCHANGE_LIST redpacket";
        if (label.contains("裹酱商城")) return "EXCHANGE_LIST mall";
        if (label.contains("秒杀")) return "EXCHANGE_LIST seckill";
        return null;
    }

    private List<JSONObject> parseItems(String json) {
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

    private String join(List<String> l, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(l.get(i));
        }
        return sb.toString();
    }

    private TextView pill(Activity act, String text, int c1, int c2) {
        TextView b = new TextView(act);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                dp(38), 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        b.setLayoutParams(lp);
        b.setText(text);
        b.setTextColor(0xFF23201D);
        b.setTextSize(12.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
        d.setColors(new int[]{c1, c2});
        d.setCornerRadius(dp(11));
        b.setBackground(d);
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
