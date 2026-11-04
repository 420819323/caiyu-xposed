package caiyu.app;

/**
 * v1.3.13 各商店抢购时间表(由用户给定, 固化在此)
 *   每日一分兑      20:00
 *   鱼塘礼品店      10:00
 *   菜鸟勋章商店    10:30
 *   菜鸟包裹星球    10:00
 *   菜鸟裹酱今日秒杀 10:05 / 13:05 / 18:05 (动态三场)
 *   菜鸟金豆兑换    10:00
 */
public final class RhShopTime {

    private RhShopTime() {}

    /** 该店默认抢购时间(多场时返回第一场, 文本里含全部场次) */
    public static String defaultTimeOf(String label) {
        if (label == null) return "";
        String l = label;
        if (l.contains("一分兑")) return "20:00";
        if (l.contains("鱼塘")) return "10:00";
        if (l.contains("勋章")) return "10:30";
        if (l.contains("包裹星球") || l.contains("碎片")) return "10:00";
        if (l.contains("金豆")) return "10:00";
        if (l.contains("秒杀")) return "10:05";     // 动态三场: 10:05 / 13:05 / 18:05
        return "";
    }

    /** 该店的全部场次(逗号分隔); 无则空 */
    public static String allTimesOf(String label) {
        if (label == null) return "";
        String l = label;
        if (l.contains("秒杀")) return "10:05, 13:05, 18:05";
        String one = defaultTimeOf(l);
        return one;
    }

    /** 该店是否多场次 */
    public static boolean isMultiRound(String label) {
        return label != null && label.contains("秒杀");
    }
}
