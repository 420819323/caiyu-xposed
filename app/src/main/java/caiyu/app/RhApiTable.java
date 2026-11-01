package caiyu.app;

/**
 * v1.3.7 接口能力表（实测固化）
 *
 * 背景：菜鸟/闲鱼的接口名不能靠猜 —— 猜出来的 bizCode 一律返回
 * FAIL_SYS_API_NOT_FOUNDED::请求API不存在。下表是 2026-11-01 在真机上实测过的接口清单，
 * 每条都标注了服务端真实返回，便于 UI 直接提示"缺什么参数"。
 *
 * 通道说明（实测结论）：
 *   1) 闲鱼协议栈（ApiProtocol）：mtop.taobao.idle.* —— 直调可用，响应已能落盘
 *   2) 菜鸟原生域：mtop.cainiao.* / mtop.cncreditmarket.* —— 直调部分可用（余额/包裹列表 SUCCESS），
 *      其余需完整会话参数；借壳改 api 名会因签名不匹配返回 SESSION 过期
 *   3) ASAC 按 appkey+api+t+data 动态生成，不可复用历史模板
 */
public final class RhApiTable {

    private RhApiTable() { }

    public static final class Item {
        public final String feature;   // 功能名（UI 显示）
        public final String api;       // 真实接口名
        public final String channel;   // idle / cainiao
        public final String verified;  // SUCCESS / 参数提示 / 未验证
        public final String note;

        Item(String feature, String api, String channel, String verified, String note) {
            this.feature = feature;
            this.api = api;
            this.channel = channel;
            this.verified = verified;
            this.note = note;
        }
    }

    public static final Item[] ALL = {
            // ---- 闲鱼（协议栈直调，实测 SUCCESS） ----
            new Item("闲鱼签到", "mtop.taobao.idle.play.sign.in", "idle", "SUCCESS",
                    "signInAwarded=true signInDays=5"),
            new Item("闲鱼币签到", "mtop.taobao.idle.coin.signin", "idle", "SUCCESS",
                    "idleCoinAmount=246521"),
            new Item("闲鱼币余额", "mtop.taobao.idle.point.pointbank.accountinfo", "idle", "SUCCESS",
                    "任务引擎每轮查询"),
            new Item("闲鱼任务列表", "mtop.taobao.idle.task.queryolivertasklist", "idle", "SUCCESS",
                    "44KB / 26 项，任务引擎的数据源"),
            new Item("闲鱼擦亮", "mtop.taobao.idle.item.polish", "idle", "SUCCESS",
                    "已擦亮 3 个宝贝"),
            new Item("地图寻宝初始化", "mtop.taobao.idle.treasure.hunt.map.init", "idle", "SUCCESS",
                    "响应 7784 字节"),
            new Item("闲鱼包裹兑换列表", "mtop.taobao.idle.planet.parcel.exchange.list", "idle", "SUCCESS",
                    "包裹星球兑换场次"),
            new Item("闲鱼金币兑换列表", "mtop.taobao.idle.bean.exchange.list", "idle", "SUCCESS",
                    "goodsType=REDPACKET"),
            new Item("勋章商品列表", "mtop.taobao.idle.medal.goods.list", "idle", "SUCCESS",
                    "账号调用 92 次，商品主来源"),
            new Item("勋章兑换场次", "mtop.taobao.idle.medal.exchange.list", "idle", "SUCCESS",
                    "场次=秒杀入口"),
            new Item("积分商城货架", "mtop.taobao.idle.point.pointbank.shoppingmall", "idle", "SUCCESS",
                    "18339 字节 / 47 商品"),

            // ---- 菜鸟原生域（直调部分可用） ----
            new Item("菜鸟裹酱余额", "mtop.cncreditmarket.credits.queryusercredits.cn", "cainiao", "SUCCESS",
                    "userCredit 3529→3602"),
            new Item("菜鸟每日签到", "mtop.cncreditmarket.sign.signin.cn", "cainiao", "SESSION_EXPIRED",
                    "需完整会话参数"),
            new Item("菜鸟领奖", "mtop.cncreditmarket.task.getaward.cn", "cainiao", "SESSION_EXPIRED",
                    "需完整会话参数"),
            new Item("赚裹酱任务完成", "mtop.cainiao.cncreditmarket.stealgj.finishtask.fixedtime.cn", "cainiao",
                    "SUCCESS(借壳)", "data.result=true"),
            new Item("包裹动态列表", "mtop.cainiao.pcs.packageservice.querypackagedynlist.cn", "cainiao",
                    "SUCCESS", "20 条，物流维度"),
            new Item("包裹星球碎片奖励", "mtop.cnactivitycenter.packagestar.volcano.reward.cn", "cainiao",
                    "SUCCESS", "包裹碎片 +115"),
            new Item("裹酱任务进度", "mtop.cnactivitycenter.common.task.querytaskandprogress.cn", "cainiao",
                    "SUCCESS", "任务进度"),

            // ---- 已定位但缺参数（服务端明确回参） ----
            new Item("找裹酱-曝光", "mtop.cainiao.guoguo.user.todo.task.expose.cn", "cainiao",
                    "PARAMETER_ERROR", "接口有效，需参数"),
            new Item("找裹酱-领取", "mtop.cainiao.guoguo.user.todo.task.click.cn", "cainiao",
                    "缺少 taskKey", "接口有效，需 taskKey（来自待办列表）"),
            new Item("地图寻宝资源位", "mtop.com.cainiao.longquan.place.getpageresourcecontent.cn", "cainiao",
                    "PLACE_NO_MATCH", "需 placeId/pageId"),
            new Item("裹酱商城商品", "mtop.cainiao.guajiang.shop.goods.list", "idle", "待App发起",
                    "淘系协议栈格式，需闲鱼 App 自然发起"),
    };

    /** 查某功能的接口（按 feature 关键字模糊匹配） */
    public static Item find(String feature) {
        if (feature == null) return null;
        for (Item it : ALL) {
            if (it.feature.contains(feature) || feature.contains(it.feature)) return it;
        }
        return null;
    }

    /** 查某 api 的说明 */
    public static Item byApi(String api) {
        if (api == null) return null;
        for (Item it : ALL) {
            if (it.api.equals(api)) return it;
        }
        return null;
    }

    /** 生成给用户看的能力清单 */
    public static String dump() {
        StringBuilder sb = new StringBuilder("接口能力表（2026-11-01 实测）\n");
        int ok = 0;
        for (Item it : ALL) {
            boolean good = "SUCCESS".equals(it.verified);
            if (good) ok++;
            sb.append(good ? "  [OK] " : "  [--] ")
              .append(it.feature).append("  ").append(it.api)
              .append("  (").append(it.channel).append(") ")
              .append(it.verified);
            if (it.note != null && it.note.length() > 0) sb.append("  ").append(it.note);
            sb.append('\n');
        }
        sb.append("合计 ").append(ALL.length).append(" 条，直调已验证 ").append(ok).append(" 条\n");
        return sb.toString();
    }
}
