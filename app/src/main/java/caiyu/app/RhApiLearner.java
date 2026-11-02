package caiyu.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v1.3.9 接口自动学习器
 *
 * 解决历史痛点: 某些接口(如会员签到/赚裹酱任务/超级秒杀商品)一直抓不到真实 api 名。
 * 做法: 引擎每捕获一个 mtop 请求, 就把 api 名按关键字归档到本地;
 *       用户在 App 里手动点一次对应功能, 真实 api 名就会被学到并可在"接口能力表"里看到。
 *
 * 落盘: <files>/rh_apis_learned.json
 */
public final class RhApiLearner {

    private RhApiLearner() { }

    /** 功能关键字 -> 说明 */
    private static final String[][] SLOTS = {
            {"member", "会员签到"},
            {"sign", "签到"},
            {"polish", "擦亮"},
            {"fish", "钓鱼/鱼塘"},
            {"task", "任务列表/领奖"},
            {"award", "领奖"},
            {"benefit", "任务奖励明细"},
            {"guajiang", "裹酱(赚裹酱/超级秒杀)"},
            {"stealgj", "赚裹酱任务"},
            {"package", "包裹/星球"},
            {"credit", "积分/金币"},
            {"medal", "勋章"},
            {"grab", "抢购/秒杀"},
            {"goods", "商品列表"},
            {"shop", "商城"},
            {"lottery", "夺宝"},
            {"map", "地图寻宝"},
            {"coin", "闲鱼币"},
    };

    /** 记录一次请求 */
    public static synchronized void note(Context ctx, String api, String data) {
        try {
            if (ctx == null || api == null || api.length() < 4) return;
            File f = new File(ctx.getFilesDir(), "rh_apis_learned.json");
            JSONObject root;
            if (f.exists() && f.length() > 8) {
                root = new JSONObject(read(f));
            } else {
                root = new JSONObject();
            }
            JSONObject slots = root.optJSONObject("slots");
            if (slots == null) {
                slots = new JSONObject();
                root.put("slots", slots);
            }
            for (String[] sl : SLOTS) {
                String key = sl[0];
                if (!api.toLowerCase().contains(key)) continue;
                JSONArray arr = slots.optJSONArray(key);
                if (arr == null) {
                    arr = new JSONArray();
                    slots.put(key, arr);
                }
                boolean has = false;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null && api.equals(o.optString("api"))) {
                        has = true;
                        o.put("hits", o.optInt("hits") + 1);
                        o.put("last", System.currentTimeMillis());
                        // v1.3.10 每次都刷新真实请求参数(之前只在首次存, 首次常常是空 ->
                        // 导致直调时无参数可用, 触发接口一直 FAIL_BIZ_COMMON_PARAM_ILLEGAL)
                        if (data != null && data.length() > 2 && data.length() < 4000) {
                            o.put("data", data);
                        }
                        break;
                    }
                }
                if (!has) {
                    JSONObject o = new JSONObject();
                    o.put("api", api);
                    o.put("desc", sl[1]);
                    o.put("hits", 1);
                    o.put("last", System.currentTimeMillis());
                    if (data != null && data.length() < 4000) o.put("data", data);
                    arr.put(o);
                }
            }
            write(f, root.toString());
        } catch (Throwable ignored) {
        }
    }

    /** 读取已学习的接口(供 UI/socket 展示) */
    public static String dump(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), "rh_apis_learned.json");
            if (!f.exists() || f.length() < 8) return "{}";
            return read(f);
        } catch (Throwable t) {
            return "{}";
        }
    }

    /** 未学到的功能槽(UI 用: 提示用户去 App 里手动点一次即可学到) */
    public static List<String> missing(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(dump(ctx));
            JSONObject slots = root.optJSONObject("slots");
            for (String[] sl : SLOTS) {
                boolean got = slots != null && slots.optJSONArray(sl[0]) != null
                        && slots.optJSONArray(sl[0]).length() > 0;
                if (!got) out.add(sl[1]);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }


    /**
     * 记录 mtop api 名 -> 协议栈 api 名 的映射
     *   直调必须用协议栈名(apiNameAndVersion 的枚举值), 传 mtop 名会 FAIL_SYS_API_NOT_FOUNDED
     */
    public static synchronized void noteProto(Context ctx, String mtopApi, String protoApi) {
        try {
            if (ctx == null || mtopApi == null || protoApi == null) return;
            File f = new File(ctx.getFilesDir(), "rh_apis_learned.json");
            JSONObject root;
            if (f.exists() && f.length() > 8) {
                root = new JSONObject(read(f));
            } else {
                root = new JSONObject();
            }
            JSONObject map = root.optJSONObject("proto");
            if (map == null) {
                map = new JSONObject();
                root.put("proto", map);
            }
            map.put(mtopApi, protoApi);
            write(f, root.toString());
        } catch (Throwable ignored) {
        }
    }

    /** 取某 mtop api 对应的协议栈 api 名(没有则返回 null) */
    public static synchronized String protoOf(Context ctx, String mtopApi) {
        try {
            if (ctx == null || mtopApi == null) return null;
            File f = new File(ctx.getFilesDir(), "rh_apis_learned.json");
            if (!f.exists() || f.length() < 8) return null;
            JSONObject root = new JSONObject(read(f));
            JSONObject map = root.optJSONObject("proto");
            if (map == null) return null;
            String v = map.optString(mtopApi, null);
            return (v != null && v.length() > 1) ? v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 取某个 api 最近一次【真实请求参数】(学习器记下的), 用来给直调补 session/cookie 等字段
     * 返回 null 表示没学到过
     */
    public static synchronized String lastData(Context ctx, String api) {
        try {
            if (ctx == null || api == null) return null;
            File f = new File(ctx.getFilesDir(), "rh_apis_learned.json");
            if (!f.exists() || f.length() < 8) return null;
            JSONObject root = new JSONObject(read(f));
            JSONObject slots = root.optJSONObject("slots");
            if (slots == null) return null;
            java.util.Iterator<String> it = slots.keys();
            while (it.hasNext()) {
                JSONArray arr = slots.optJSONArray(it.next());
                if (arr == null) continue;
                String best = null;
                long bestAt = 0;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    if (!api.equals(o.optString("api"))) continue;
                    long at = o.optLong("last");
                    if (at >= bestAt) {
                        bestAt = at;
                        best = o.optString("data", null);
                    }
                }
                if (best != null && best.length() > 2) return best;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 用学习到的真实参数补齐待直调 data 里的会话类字段
     * 补的字段: session / cookie / _ksTS / sign / token / utdid / x-sign
     * 返回补后的 data(补不到则原样返回)
     */
    public static synchronized String fillSession(Context ctx, String api, String data) {
        try {
            if (ctx == null || api == null) return data;
            String tpl = lastData(ctx, api);
            if (tpl == null || tpl.length() < 4) return data;
            JSONObject t = new JSONObject(tpl);
            JSONObject d;
            try {
                d = (data == null || data.length() < 2) ? new JSONObject() : new JSONObject(data);
            } catch (Throwable t2) {
                return data;
            }
            String[] keys = {"session", "cookie", "cookies", "sessionId", "token",
                    "accessToken", "x-sign", "sign", "utdid", "apiKey"};
            boolean changed = false;
            for (String k : keys) {
                if (d.has(k)) continue;
                if (t.has(k)) {
                    d.put(k, t.get(k));
                    changed = true;
                }
            }
            if (!changed) return data;
            return d.toString();
        } catch (Throwable t) {
            return data;
        }
    }

    private static String read(File f) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            int n = in.read(b);
            in.close();
            return n > 0 ? new String(b, 0, n, "UTF-8") : "{}";
        } catch (Throwable t) {
            return "{}";
        }
    }

    private static void write(File f, String s) {
        try {
            java.io.FileOutputStream out = new java.io.FileOutputStream(f);
            out.write(s.getBytes("UTF-8"));
            out.close();
        } catch (Throwable ignored) {
        }
    }
}
