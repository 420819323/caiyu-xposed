package caiyu.app;

import android.content.Context;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * v1.3.7 任务计划表（实测固化）
 *
 * 背景：任务自动化此前是"散落在各个类里靠猜接口"，导致无法核对、无法补参数。
 * 这里把每个任务拆成有序步骤，每步声明：接口 / 参数 / 成功判定 / 失败提示。
 * 步骤在引擎进程里按序执行，响应统一由 FishMtopHook 落盘后回读。
 *
 * 通道（实测结论）：
 *   idle   = 闲鱼协议栈(ApiProtocol)，直调可用，响应可回读
 *   cainiao= 菜鸟原生域，部分接口直调可用（余额/包裹列表），其余需会话参数
 */
public final class RhTaskPlan {

    public static final class Step {
        public final String name;      // 步骤名（报告里显示）
        public final String api;       // 真实接口名
        public final String channel;   // idle / cainiao
        public final String data;      // 参数(JSON)
        public final String okRule;    // 成功判定(ret 含什么算成功)
        public final String failHint;  // 失败提示(给用户看缺什么)

        Step(String name, String api, String channel, String data, String okRule, String failHint) {
            this.name = name;
            this.api = api;
            this.channel = channel;
            this.data = data;
            this.okRule = okRule;
            this.failHint = failHint;
        }
    }

    public static final class Plan {
        public final String key;        // 计划标识
        public final String title;      // 界面标题
        public final List<Step> steps;

        Plan(String key, String title, List<Step> steps) {
            this.key = key;
            this.title = title;
            this.steps = steps;
        }
    }

    private static List<Step> steps(Step... s) {
        List<Step> l = new ArrayList<>();
        for (Step x : s) l.add(x);
        return l;
    }

    /** 闲鱼每日任务 */
    public static Plan idleDaily() {
        return new Plan("idle_daily", "闲鱼每日任务", steps(
                new Step("金币签到", "mtop.taobao.idle.coin.signin", "idle",
                        "{}", "SUCCESS", "已签过会返回 FAIL_BIZ_*_SIGNED_IN（视为已完成）"),
                new Step("玩一玩签到", "mtop.taobao.idle.play.sign.in", "idle",
                        "{}", "SUCCESS", "当日已签到（视为已完成）"),
                new Step("任务列表", "mtop.taobao.idle.task.queryolivertasklist", "idle",
                        "{}", "SUCCESS", "任务列表拿不到时无法自动领取"),
                new Step("擦亮", "mtop.taobao.idle.item.polish", "idle",
                        "{}", "SUCCESS", "擦亮失败不影响其它任务"),
                new Step("钓鱼前进", "mtop.taobao.idle.treasure.hunt.map.init", "idle",
                        "{\"version\":4}", "SUCCESS", "地图寻宝初始化失败则跳过寻宝任务"),
                new Step("包裹兑换场次", "mtop.taobao.idle.planet.parcel.exchange.list", "idle",
                        "{}", "SUCCESS", "包裹星球兑换场次"),
                new Step("金币兑换场次", "mtop.taobao.idle.bean.exchange.list", "idle",
                        "{}", "SUCCESS", "金豆兑换场次"),
                new Step("勋章商品列表", "mtop.taobao.idle.medal.goods.list", "idle",
                        "{}", "SUCCESS", "勋章商城商品（秒杀商品也在这里）"),
                new Step("勋章兑换场次", "mtop.taobao.idle.medal.exchange.list", "idle",
                        "{}", "SUCCESS", "勋章兑换场次（秒杀入口）"),
                new Step("积分商城货架", "mtop.taobao.idle.point.pointbank.shoppingmall", "idle",
                        "{\"pageNumber\":1,\"pageSize\":50}", "SUCCESS", "闲鱼币兑换商品")));
    }

    /** 菜鸟每日任务（直调可用部分） */
    public static Plan cainiaoDaily() {
        return new Plan("cn_daily", "菜鸟每日任务", steps(
                new Step("裹酱余额", "mtop.cncreditmarket.credits.queryusercredits.cn", "cainiao",
                        "{}", "SUCCESS", "余额查询"),
                new Step("包裹动态", "mtop.cainiao.pcs.packageservice.querypackagedynlist.cn", "cainiao",
                        "{}", "SUCCESS", "包裹列表"),
                new Step("碎片奖励", "mtop.cnactivitycenter.packagestar.volcano.reward.cn", "cainiao",
                        "{}", "SUCCESS", "包裹星球碎片领取"),
                new Step("任务进度", "mtop.cnactivitycenter.common.task.querytaskandprogress.cn", "cainiao",
                        "{}", "SUCCESS", "任务进度"),
                new Step("每日签到", "mtop.cncreditmarket.sign.signin.cn", "cainiao",
                        "{}", "SUCCESS", "直调会 FAIL_SYS_SESSION_EXPIRED，需由 App 原生发起"),
                new Step("领奖", "mtop.cncreditmarket.task.getaward.cn", "cainiao",
                        "{}", "SUCCESS", "直调会 FAIL_SYS_SESSION_EXPIRED，需由 App 原生发起"),
                new Step("赚裹酱任务完成", "mtop.cainiao.cncreditmarket.stealgj.finishtask.fixedtime.cn",
                        "cainiao", "{}", "SUCCESS", "借壳已验证 result=true"),
                new Step("找裹酱-曝光", "mtop.cainiao.guoguo.user.todo.task.expose.cn", "cainiao",
                        "{}", "SUCCESS", "需要参数（服务端返回 PARAMETER_ERROR）"),
                new Step("找裹酱-领取", "mtop.cainiao.guoguo.user.todo.task.click.cn", "cainiao",
                        "{}", "SUCCESS", "需要 taskKey（来自待办列表）"),
                new Step("地图寻宝资源", "mtop.com.cainiao.longquan.place.getpageresourcecontent.cn", "cainiao",
                        "{}", "SUCCESS", "需要 placeId/pageId（返回 PLACE_NO_MATCH）")));
    }

    /** 按 key 取计划 */
    public static Plan byKey(String key) {
        if ("idle_daily".equals(key)) return idleDaily();
        if ("cn_daily".equals(key)) return cainiaoDaily();
        return null;
    }

    /** 计划清单 */
    public static String list() {
        return "idle_daily=闲鱼每日任务(" + idleDaily().steps.size() + "步)\n"
             + "cn_daily=菜鸟每日任务(" + cainiaoDaily().steps.size() + "步)\n";
    }

    /**
     * 在指定进程里执行一个计划（引擎进程内调用）。
     * 逐步调用并回读响应文件，产出可核对的结果文本。
     */
    public static String run(Context ctx, String planKey) {
        Plan p = byKey(planKey);
        if (p == null) return "未知计划: " + planKey;
        StringBuilder sb = new StringBuilder();
        StringBuilder rep = new StringBuilder();
        sb.append("📋 ").append(p.title).append(" 计划执行\n");
        int okc = 0, failc = 0;
        for (Step st : p.steps) {
            try {
                String body = ApiDirect.sendWaitDirect(ctx.getClassLoader(), st.api, "1.0", st.data, 15000L);
                String ret = extractRet(body);
                boolean ok = ret != null && ret.contains(st.okRule);
                if (ok) okc++;
                else failc++;
                sb.append(ok ? "  ✅ " : "  ⚠️  ").append(st.name).append(" -> ")
                  .append(ret == null ? "无响应" : ret).append('\n');
                if (!ok && st.failHint != null) {
                    sb.append("      提示: ").append(st.failHint).append('\n');
                }
            } catch (Throwable t) {
                failc++;
                sb.append("  ⚠️  ").append(st.name).append(" -> 异常 ").append(t).append('\n');
            }
        }
        sb.append("完成 ").append(okc).append(" / 失败 ").append(failc).append('\n');
        return sb.toString();
    }

    /** 从响应里取 ret 文本 */
    private static String extractRet(String body) {
        try {
            if (body == null || body.length() < 4) return null;
            JSONObject j = new JSONObject(body);
            org.json.JSONArray a = j.optJSONArray("ret");
            if (a == null) {
                Object r = j.opt("ret");
                return r == null ? null : String.valueOf(r);
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                if (i > 0) sb.append(" | ");
                sb.append(a.optString(i, ""));
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }
}
