package caiyu.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;

public class ConfigManager {

    /** 代码内置的默认配置（兜底）。改配置优先用模块 App 界面或 /sdcard 文件。 */
    public static final String DEFAULT_JSON = "{\n" +
            "  \"enabled\": true,\n" +
            "  \"autoRun\": true,\n" +
            "  \"autoRunIntervalMin\": 240,\n" +
            "  \"targets\": [\"com.taobao.idlefish\", \"com.cainiao.wireless\"],\n" +
            "  \"cainiaoOn\": true,\n" +
            "  \"cainiaoIntervalMin\": 240,\n" +
            "  \"cainiaoFindOn\": true,\n" +
            "  \"cainiaoTaskOn\": true,\n" +
            "  \"cainiaoLotteryOn\": false,\n" +
            "  \"cainiaoMallOn\": false,\n" +
            "  \"cainiaoSeckillOn\": false,\n" +
            "  \"bagAllOn\": false,\n" +
            "  \"mtopHook\": true,\n" +
            "  \"toastNotify\": true,\n" +
            "  \"polish\": true,\n" +
            "  \"signInOn\": true,\n" +
            "  \"mapRollOn\": true,\n" +
            "  \"guard\": true,\n" +
            "  \"guardIntervalMin\": 15,\n" +
            "  \"scout\": true,\n" +
            "  \"scoutPattern\": \"reward|bonus|coin\",\n" +
            "  \"maxScoutMethods\": 400,\n" +
            "  \"adSdkPresets\": true,\n" +
            "  \"memberSigninOn\": true,\n" +
            "  \"pondFeedOn\": false,\n" +
            "  \"pondFeedTimes\": 3,\n" +
            "  \"exchangeOn\": false,\n" +
            "  \"exchangeTime\": \"\",\n" +
            "  \"exchangeItem\": \"\",\n" +
            "  \"rushOn\": false,\n" +
            "  \"rushTime\": \"20:00\",\n" +
            "  \"rushItem\": \"\",\n" +
            "  \"oneCentOn\": false,\n" +
            "  \"oneCentTime\": \"10:00\",\n" +
            "  \"oneCentItem\": \"\",\n" +
            "  \"apiOverrides\": {},\n" +
            "  \"rules\": [\n" +
            "    {\n" +
            "      \"comment\": \"侦察完成后按日志填规则。示例:\",\n" +
            "      \"class\": \"com.example.target.app.AdTaskActivity\",\n" +
            "      \"method\": \"onRewardVerify\",\n" +
            "      \"action\": \"return_true\"\n" +
            "    }\n" +
            "  ]\n" +
            "}\n";

    public boolean enabled = true;
    /** v1.3.9 移植功能开关(默认关, 稳定优先) */
    /** v1.3.9 字体配色: 0=高对比深色(默认) 1=自动七彩 */
    public int fontColorMode = 0;
    public boolean portSplashAd = false;

    /** v1.3.9 移植功能开关(默认关, 稳定优先) */
    public boolean portUiScale = false;

    /** v1.3.9 移植功能开关(默认关, 稳定优先) */
    public boolean portFeedCols = false;

    /** v1.3.9 自 piggyhand-fish 移植 */
    public boolean feedColsOn = false;

    /** v1.3.9 自 piggyhand-fish 移植 */
    public int feedCols = 3;

    /** v1.3.9 自 piggyhand-fish 移植 */
    public boolean oliverTask = true;

    /** v1.3.9 自 piggyhand-fish 移植 */
    public boolean noSplashAd = true;

    /** v1.3.9 自 piggyhand-fish 移植 */
    public boolean uiScaleOn = false;

    /** v1.3.9 自 piggyhand-fish 移植 */
    public int uiScalePercent = 80;

    public boolean autoRun = true;
    /** 自动跑批兜底间隔（分钟）。0 = 不限（探测节拍内能跑就跑）；上限 1440（24h）。 */
    public int autoRunIntervalMin = 240;
    public boolean scout = true;
    public boolean adSdkPresets = true;
    public boolean mtopHook = true;
    public boolean toastNotify = true;
    public boolean polish = true;
    /** 每日签到开关（coin.signin + 玩一玩签到；默认开） */
    public boolean signInOn = true;
    /** 圈数挑战自动掷骰（跳格子）开关（默认开） */
    public boolean mapRollOn = true;
    /** v1.2.1 后台保活：模块侧定时静默拉起闲鱼 + 闲鱼侧 WakeLock 心跳（默认开） */
    public boolean guard = true;
    public int guardIntervalMin = 15;
    /** 🎣 无水印保存（RhFishFloat 悬浮钮+媒体下载）总开关，模块 UI「强化功能」抽屉可切 */
    public boolean fishMedia = true;
    /** 🐟 鱼塘任务：打开闲鱼自动跑一次（AWARD 收割+签到气泡）；手动 POND 触发不受此开关限制 */
    public boolean pond = true;
    /** 💬 禁用聊天页左滑进对方主页手势（RhChatHook 双层拦截：容器触摸+主页跳转） */
    public boolean noChatSwipe = false;
    /* 🎒 背包自动使用（FishTaskAuto.doBagUse）：骰子走 map.roll 地图掷骰，刮刮卡走 prop.use；数量 0=全部用光，>0=保留 */
    public boolean bagLuckOn = false;    public int bagLuckNum = 0;      // 好运骰 LUCKY_DICE
    public boolean bag8On = false;       public int bag8Num = 0;         // 八面骰 SURFACE8_DICE
    public boolean bag12On = false;      public int bag12Num = 0;        // 十二面骰 SURFACE12_DICE
    public boolean bagRocketOn = false;  public int bagRocketNum = 0;    // 火箭骰 ROCKET_DICE
    public boolean bagDoubleOn = false;  public int bagDoubleNum = 0;    // 双倍骰 DOUBLE_DICE
    public boolean bagGgkOn = false;     public int bagGgkNum = 0;       // 刮刮卡 BENEFIT_GGK
    /** 🐟 鱼塘任务引擎参数：城市区号 + 定位（RhPondTask 用）。空串=不覆盖，走 RhLocationContext 动态捕获 */
    public String pondFishAdCode = "";
    public String pondGps = "";
    /* ===== v1.2.0 兑换助手 ===== */
    /** 👑 会员签到：每日随任务引擎自动执行一次 */
    public boolean memberSigninOn = true;
    /** 🐟 鱼塘投喂开关 + 每轮投喂次数（1-20） */
    /** FROZEN_POND: 鱼塘投喂 —— 已实机验证(剩余饲料 0g -> 330g), 默认开启 */
    public boolean pondFeedOn = true;
    public int pondFeedTimes = 3;
    /** 🎁 鱼塘礼品店定时自动兑换：时间 "HH:mm"，物品支持 id 或名称关键字（空=取列表第一个有货的） */
    public boolean exchangeOn = false;
    public String exchangeTime = "";
    public String exchangeItem = "";
    /** ⚡ 闲鱼币兑好礼 每晚抢兑（默认 20:00） */
    public boolean rushOn = false;
    public String rushTime = "20:00";
    public String rushItem = "";
    /** 💰 每日一分兑（时间按列表页公示为准，默认 10:00） */
    public boolean oneCentOn = false;
    public String oneCentTime = "20:00";
    public String fishpondTime = "10:00";
    public String mallTime = "20:00";
    public String seckillTime = "10:05";
    public String oneCentItem = "";
    /* ===== v1.3.2 商店自动抢购（UI 勾选经 sel_* 自动映射写这里；引擎调度器到点自取列表+抢） ===== */
    /** 🏅 勋章商店定时自动抢（时间 HH:mm；物品 id 逗号分隔，空=不抢） */
    public boolean medalOn = false;
    public String medalTime = "10:30";
    public String medalItem = "";
    /** 📦 包裹星球兑换定时自动抢 */
    public boolean parcelOn = false;
    public String parcelTime = "10:00";
    public String parcelItem = "";
    /** 🫘 金豆兑换定时自动抢 */
    public boolean beanOn = false;
    public String beanTime = "10:00";
    public String beanItem = "";
    /** 手动接口绑定（最高优先）：{tag: {api, version, data}} */
    public JSONObject apiOverrides = new JSONObject();
    public String scoutPattern = "reward|bonus|coin";
    public int maxScoutMethods = 400;

    /** v1.3.0 菜鸟模块总开关 + 自动跑兜底间隔（分钟）。借壳中继在菜鸟进程内完成，随闲鱼进程触发 */
    public boolean cainiaoOn = true;
    public int cainiaoIntervalMin = 240;
    /** v1.3.0 菜鸟各功能自动执行开关（首页磁贴开关直写这里；手动触发不受限） */
    public boolean cainiaoFindOn = true;     // 找裹酱 + 一键领取
    public boolean cainiaoTaskOn = true;     // 赚裹酱任务自动完成 + 领取
    public boolean cainiaoLotteryOn = false; // 裹酱积分夺宝（自动投注风险高，默认关）
    public boolean cainiaoMallOn = false;    // 裹酱商城自动抢购（默认关）
    public boolean cainiaoSeckillOn = false; // 今日秒杀自动抢购（默认关）
    /** v1.3.1 背包道具全用总开关（FishTaskAuto.doBagUse 汇总各骰子/刮刮卡子开关） */
    public boolean bagAllOn = false;
    /** v1.3.13 「至尊大转盘也一起用掉」开关(默认关, 需同时开"背包道具全部用掉") */
    public boolean wheelUse = false;
    // FROZEN_POND: 鱼塘「领饲料」默认关闭 — 逻辑已照抄小黄鱼但尚未试机验证,
    // 先固化【鱼塘赚饲料】这一条已验证可用的动作; 验证通过后再默认打开。
    public boolean pondClaimOn = false;
    // pondFeedOn 见上(原有字段, 投喂同样默认关闭, 未试机验证)

    /** v1.3.13 闲鱼币天猫浏览+下单任务(linkedmall) */
    public boolean tmallBrowse = false;

    /** v1.3.13 限时1分兑定时抢兑的毫秒(000-999, 默认600) */
    public int oneCentMs = 600;


    public final List<String> targets = new ArrayList<>();
    public final List<Rule> rules = new ArrayList<>();

    public static class Rule {
        public String clazz;
        public String method;
        public String action = "log";
        public Object value;
        public String target;
        public String targetClass;
        public Object[] args;
    }

    /** 引擎覆盖配置文件（闲鱼外部私有目录 files/ 下，闲鱼进程必可读；su 双写落这里） */
    public static final String OVERRIDE_PATH =
            "/sdcard/Android/data/com.taobao.idlefish/files/rh_config.json";

    /** v1.3.13 分身隔离: 覆盖配置路径按用户空间(主空间 0 / 分身 10、11、12...) */
    public static String overridePath() {
        try {
            return RhUser.overridePath();
        } catch (Throwable t) {
            return OVERRIDE_PATH;
        }
    }

    /** 配置读取优先级（2026-10-19 调整）：闲鱼私有覆盖文件（模块 App su 双写，实时最新） -> 模块 App SharedPreferences(XSharedPreferences，LSPosed 快照可能滞后) -> 代码内置默认。sdcard 公共区被闲鱼 Scoped Storage 拦（canRead=false 实测），弃用 */
    public static ConfigManager load() {
        // 1) 覆盖文件通道：模块 App persistSilent 时经 su 双写，实时最新
        try {
            File f = new File(overridePath());
            if (f.exists() && f.canRead() && f.length() > 0) {
                StringBuilder sb = new StringBuilder();
                BufferedReader br = new BufferedReader(new FileReader(f));
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                // v1.3.1：与内置默认合并后再解析。旧版本/旧 UI 写出的覆盖文件会缺新键
                // （如 cainiaoOn/cainiaoFindOn/targets 里的菜鸟），全量替换会让这些功能
                // 静默失效；合并后缺失键回落默认值，targets 兜底补回两个宿主。
                return parse(mergeWithDefaults(sb.toString()), overridePath() + " (merged)");
            }
        } catch (Throwable ignored) {
        }

        // 2) XSharedPreferences（LSPosed 快照，可能滞后）
        try {
            XSharedPreferences sp = new XSharedPreferences("caiyu", "config");
            sp.reload();
            String json = sp.getString("config_json", null);
            if (json != null && json.trim().length() > 0) {
                return parse(mergeWithDefaults(json), "XSharedPreferences (merged)");
            }
        } catch (Throwable t) {
            try {
                XposedBridge.log("[RewardHook] xSharedPreferences read fail: " + t);
            } catch (Throwable ignored) {
                // 模块自身进程无 Xposed 环境（NoClassDefFoundError 也是 Throwable）
            }
        }

        return parse(DEFAULT_JSON, "builtin");
    }

    /**
     * v1.3.1：把外部配置合并到内置默认之上（默认只补缺失键，不覆盖外部已有值），
     * 并强制 targets 至少包含两个宿主 App。解析失败时原样返回外部 JSON（parse 侧有兜底）。
     */
    static String mergeWithDefaults(String external) {
        try {
            JSONObject base = new JSONObject(DEFAULT_JSON);
            JSONObject ext = new JSONObject(external);
            Iterator<String> it = base.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (!ext.has(k)) ext.put(k, base.get(k));
            }
            // targets 兜底：确保闲鱼 + 菜鸟都在，否则菜鸟域 hook 静默失效
            java.util.Set<String> tg = new java.util.LinkedHashSet<>();
            JSONArray arr = ext.optJSONArray("targets");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) tg.add(arr.optString(i));
            }
            tg.add("com.taobao.idlefish");
            tg.add("com.cainiao.wireless");
            JSONArray fixed = new JSONArray();
            for (String s : tg) fixed.put(s);
            ext.put("targets", fixed);
            return ext.toString();
        } catch (Throwable t) {
            return external;
        }
    }

    public static ConfigManager parse(String json, String from) {
        ConfigManager c = new ConfigManager();
        try {
            JSONObject o = new JSONObject(json);
            c.enabled = o.optBoolean("enabled", true);
            c.autoRun = o.optBoolean("autoRun", true);
            // 间隔分钟制（2026-10-19 v1.0.8 UI 改版）：新键 autoRunIntervalMin；
            // 旧配置只有 autoRunIntervalHours 时按小时*60 兼容换算
            int min = o.optInt("autoRunIntervalMin", -1);
            if (min < 0) min = Math.max(1, o.optInt("autoRunIntervalHours", 4)) * 60;
            c.autoRunIntervalMin = Math.min(1440, Math.max(0, min));
            c.scout = o.optBoolean("scout", true);
            c.adSdkPresets = o.optBoolean("adSdkPresets", true);
            c.mtopHook = o.optBoolean("mtopHook", true);
            c.cainiaoOn = o.optBoolean("cainiaoOn", true);
            c.cainiaoIntervalMin = Math.min(1440, Math.max(0, o.optInt("cainiaoIntervalMin", 240)));
            c.cainiaoFindOn = o.optBoolean("cainiaoFindOn", true);
            c.cainiaoTaskOn = o.optBoolean("cainiaoTaskOn", true);
            c.cainiaoLotteryOn = o.optBoolean("cainiaoLotteryOn", false);
            c.cainiaoMallOn = o.optBoolean("cainiaoMallOn", false);
            c.cainiaoSeckillOn = o.optBoolean("cainiaoSeckillOn", false);
            c.bagAllOn = o.optBoolean("bagAllOn", false);
            c.tmallBrowse = o.optBoolean("tmallBrowse", false);
            c.wheelUse = o.optBoolean("wheelUse", false);
            c.toastNotify = o.optBoolean("toastNotify", true);
            c.signInOn = o.optBoolean("signInOn", true);
            c.mapRollOn = o.optBoolean("mapRollOn", true);
            c.guard = o.optBoolean("guard", true);
            c.guardIntervalMin = Math.min(1440, Math.max(5, o.optInt("guardIntervalMin", 15)));
            c.fishMedia = o.optBoolean("fishMedia", true);
            c.pond = o.optBoolean("pond", true);
            c.noChatSwipe = o.optBoolean("noChatSwipe", false);
            c.bagLuckOn = o.optBoolean("bagLuckOn", false);       c.bagLuckNum = o.optInt("bagLuckNum", 0);
            c.bag8On = o.optBoolean("bag8On", false);             c.bag8Num = o.optInt("bag8Num", 0);
            c.bag12On = o.optBoolean("bag12On", false);           c.bag12Num = o.optInt("bag12Num", 0);
            c.bagRocketOn = o.optBoolean("bagRocketOn", false);   c.bagRocketNum = o.optInt("bagRocketNum", 0);
            c.bagDoubleOn = o.optBoolean("bagDoubleOn", false);   c.bagDoubleNum = o.optInt("bagDoubleNum", 0);
            c.bagGgkOn = o.optBoolean("bagGgkOn", false);         c.bagGgkNum = o.optInt("bagGgkNum", 0);
            c.pondFishAdCode = o.optString("pondFishAdCode", "");
            c.pondGps = o.optString("pondGps", "");
            // 1.1.2 迁移：旧版内置默认值（重庆）视为未配置，改走动态定位
            if ("500107".equals(c.pondFishAdCode)) c.pondFishAdCode = "";
            if ("29.524374,106.471423".equals(c.pondGps)) c.pondGps = "";
            // v1.2.0 兑换助手
            c.memberSigninOn = o.optBoolean("memberSigninOn", true);
            c.pondFeedOn = o.optBoolean("pondFeedOn", false);
            c.pondFeedTimes = Math.min(20, Math.max(1, o.optInt("pondFeedTimes", 3)));
            c.exchangeOn = o.optBoolean("exchangeOn", false);
            c.exchangeTime = o.optString("exchangeTime", "");
            c.exchangeItem = o.optString("exchangeItem", "");
            c.rushOn = o.optBoolean("rushOn", false);
            c.rushTime = o.optString("rushTime", "20:00");
            c.rushItem = o.optString("rushItem", "");
            c.oneCentOn = o.optBoolean("oneCentOn", false);
            c.oneCentTime = o.optString("oneCentTime", "10:00");
            c.oneCentMs = o.optInt("oneCentMs", 600);
            c.oneCentItem = o.optString("oneCentItem", "");
            // v1.3.2 商店自动抢购（勾选自动映射键：medalItem/parcelItem/beanItem + <kind>On 开关）
            c.medalOn = o.optBoolean("medalOn", false);
            c.medalTime = o.optString("medalTime", "20:00");
            c.medalItem = o.optString("medalItem", "");
            c.parcelOn = o.optBoolean("parcelOn", false);
            c.parcelTime = o.optString("parcelTime", "20:00");
            c.parcelItem = o.optString("parcelItem", "");
            c.beanOn = o.optBoolean("beanOn", false);
            c.beanTime = o.optString("beanTime", "20:00");
            c.beanItem = o.optString("beanItem", "");
            JSONObject ov = o.optJSONObject("apiOverrides");
            if (ov != null) c.apiOverrides = ov;
        c.polish = o.optBoolean("polish", true);
            c.scoutPattern = o.optString("scoutPattern", "reward|bonus|coin");
            c.maxScoutMethods = o.optInt("maxScoutMethods", 400);

            JSONArray tg = o.optJSONArray("targets");
            if (tg != null) {
                for (int i = 0; i < tg.length(); i++) c.targets.add(tg.getString(i));
            }

            JSONArray rs = o.optJSONArray("rules");
            if (rs != null) {
                for (int i = 0; i < rs.length(); i++) {
                    JSONObject ro = rs.getJSONObject(i);
                    Rule r = new Rule();
                    r.clazz = ro.has("class") ? ro.getString("class") : null;
                    r.method = ro.has("method") ? ro.getString("method") : null;
                    r.action = ro.optString("action", "log");
                    r.value = ro.has("value") ? ro.get("value") : null;
                    r.target = ro.has("target") ? ro.getString("target") : null;
                    r.targetClass = ro.has("targetClass") ? ro.getString("targetClass") : null;
                    if (ro.has("args")) {
                        JSONArray arr = ro.getJSONArray("args");
                        r.args = new Object[arr.length()];
                        for (int j = 0; j < arr.length(); j++) r.args[j] = arr.get(j);
                    }
                    c.rules.add(r);
                }
            }

            try {
                XposedBridge.log("[RewardHook] config loaded from " + from
                        + " | targets=" + c.targets + " | rules=" + c.rules.size()
                        + " | scout=" + c.scout);
            } catch (Throwable ignored) {
                // 模块自身进程无 Xposed 环境
            }
            return c;
        } catch (Throwable t) {
            try {
                XposedBridge.log("[RewardHook] config parse fail from " + from + ": " + t);
            } catch (Throwable ignored) {
            }
            return null;
        }
    }
}
