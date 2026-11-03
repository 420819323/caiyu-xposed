package caiyu.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * v1.3.7 自动链路：把"需要真实参数 / 依赖列表"的两类流程补齐
 *
 * 1) 找裹酱：服务端明确回参 FAIL_SYS_BIZPARAM_MISSED::缺少业务参数taskKey
 *    → 流程：① 依次试候选"待办/任务列表"接口 ② 从响应递归提取 taskKey
 *      ③ 用 taskKey 调 expose（曝光/浏览）→ ④ 再调 click（领取）
 *
 * 2) 抢购：到点不再现拉列表（现拉必超时），直接用公共目录档案 caiyu_shelf_<code>.json
 *    里的勾选商品 id，配合账本里的兑换接口模板并发下单。
 */
public final class RhAutoFlow {

    private RhAutoFlow() { }

    /** 待办/任务列表候选（用于取 taskKey） */
    private static final String[] TASK_LIST_APIS = {
            // v1.3.7 实测可用: 任务列表返回 taskList[].taskId (即 taskKey)
            "mtop.cnactivitycenter.common.task.querytasklist.cn",
            "mtop.cnactivitycenter.common.task.querytaskandprogress.cn",
            "mtop.cainiao.guoguo.user.todo.task.expose.cn",
            "mtop.cainiao.guoguo.user.todo.task.list.cn",
            "mtop.cainiao.guoguo.user.todo.query.cn",
            "mtop.cainiao.app.e2e.engine.page.fetch",
    };

    /** 找裹酱：曝光 + 领取 */
    public static String findAndClaim(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("📦 找裹酱（自动链路）\n");
        List<String> keys = new ArrayList<>();

        // ① 取 taskKey
        for (String api : TASK_LIST_APIS) {
            String body = null;
            try {
                body = ApiDirect.sendWaitDirect(ctx.getClassLoader(), api, "1.0", "{}", 9000L);
            } catch (Throwable ignored) {
            }
            if (body == null || body.length() < 20) continue;
            List<String> k = extractKeys(body);
            if (!k.isEmpty()) {
                keys.addAll(k);
                sb.append("[1] ").append(api).append(" -> 取到 ").append(k.size()).append(" 个 taskKey\n");
                break;
            }
            sb.append("[1] ").append(api).append(" -> 有响应但无 taskKey (").append(shortRet(body)).append(")\n");
        }
        if (keys.isEmpty()) {
            sb.append("[1] 未能取得 taskKey（服务端要求 taskKey；需 App 原生发一次待办请求让模块学到）\n");
            return sb.toString();
        }

        // ② 曝光 + 领取
        int claimed = 0, exposed = 0;
        for (String k : keys) {
            if (k.length() > 120) continue;
            String data = "{\"taskKey\":\"" + k + "\"}";
            try {
                String b1 = ApiDirect.sendWaitDirect(ctx.getClassLoader(),
                        "mtop.cainiao.guoguo.user.todo.task.expose.cn", "1.0", data, 8000L);
                if (b1 != null && b1.contains("SUCCESS")) exposed++;
            } catch (Throwable ignored) {
            }
            try {
                String b2 = ApiDirect.sendWaitDirect(ctx.getClassLoader(),
                        "mtop.cainiao.guoguo.user.todo.task.click.cn", "1.0", data, 8000L);
                if (b2 != null && b2.contains("SUCCESS")) {
                    claimed++;
                    sb.append("    领取成功 taskKey=").append(k).append('\n');
                }
            } catch (Throwable ignored) {
            }
            if (claimed >= 20) break;
        }
        sb.append("[2] 曝光 ").append(exposed).append(" 次, 领取成功 ").append(claimed).append(" 次\n");
        return sb.toString();
    }

    /** 从任务列表响应里取 taskId -> rewardCode 映射(用于领奖) */
    public static java.util.Map<String, String> taskRewards() {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        try {
            String body = ApiDirect.sendWaitDirect(FishMtopHook.appCtx.getClassLoader(),
                    "mtop.cnactivitycenter.common.task.querytasklist.cn", "1.0", "{}", 12000L);
            if (body == null) return m;
            Object root = new org.json.JSONObject(body);
            java.util.ArrayDeque<Object> st = new java.util.ArrayDeque<>();
            st.push(root);
            int guard = 0;
            while (!st.isEmpty() && guard++ < 20000) {
                Object o = st.poll();
                if (o instanceof org.json.JSONObject) {
                    org.json.JSONObject jo = (org.json.JSONObject) o;
                    Object tid = jo.opt("taskId");
                    if (tid == null) tid = jo.opt("taskKey");
                    if (tid != null) {
                        String t = String.valueOf(tid);
                        String rc = null;
                        Object bt = jo.opt("bonusTicket");
                        if (bt instanceof org.json.JSONObject) {
                            Object bl = ((org.json.JSONObject) bt).opt("bonusSendLadderRuleList");
                            if (bl instanceof org.json.JSONArray) {
                                org.json.JSONArray arr = (org.json.JSONArray) bl;
                                for (int i = 0; i < arr.length() && rc == null; i++) {
                                    org.json.JSONObject o2 = arr.optJSONObject(i);
                                    if (o2 == null) continue;
                                    Object bi = o2.opt("bonusInfoList");
                                    if (bi instanceof org.json.JSONArray) {
                                        org.json.JSONArray a2 = (org.json.JSONArray) bi;
                                        for (int k = 0; k < a2.length() && rc == null; k++) {
                                            org.json.JSONObject o3 = a2.optJSONObject(k);
                                            if (o3 != null && o3.optString("rewardCode", "").length() > 2) {
                                                rc = o3.optString("rewardCode");
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (rc == null) rc = jo.optString("rewardCode", "");
                        if (rc != null && rc.length() > 2) m.put(t, rc);
                    }
                    for (java.util.Iterator<String> it = jo.keys(); it.hasNext(); ) {
                        Object v = jo.opt(it.next());
                        if (v instanceof org.json.JSONObject || v instanceof org.json.JSONArray) st.push(v);
                    }
                } else if (o instanceof org.json.JSONArray) {
                    org.json.JSONArray ja = (org.json.JSONArray) o;
                    for (int i = 0; i < ja.length(); i++) {
                        Object v = ja.opt(i);
                        if (v instanceof org.json.JSONObject || v instanceof org.json.JSONArray) st.push(v);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return m;
    }

    /** 从响应里递归提取 taskKey 候选 */
    private static List<String> extractKeys(String body) {
        List<String> out = new ArrayList<>();
        try {
            Object root = new JSONObject(body);
            java.util.ArrayDeque<Object> st = new java.util.ArrayDeque<>();
            st.push(root);
            int guard = 0;
            while (!st.isEmpty() && guard++ < 8000) {
                Object o = st.poll();
                if (o instanceof JSONObject) {
                    JSONObject jo = (JSONObject) o;
                    for (java.util.Iterator<String> it = jo.keys(); it.hasNext(); ) {
                        String k = it.next();
                        Object v = jo.opt(k);
                        if ((k.equals("taskKey") || k.equals("taskId") || k.equals("taskCode")
                                || k.equals("key") || k.equals("todoKey") || k.equals("instanceId"))
                                && v != null) {
                            String s = String.valueOf(v);
                            if (s.length() > 1 && s.length() < 120 && !out.contains(s)) out.add(s);
                        }
                        if (v instanceof JSONObject || v instanceof JSONArray) st.push(v);
                    }
                } else if (o instanceof JSONArray) {
                    JSONArray ja = (JSONArray) o;
                    for (int i = 0; i < ja.length(); i++) {
                        Object v = ja.opt(i);
                        if (v instanceof JSONObject || v instanceof JSONArray) st.push(v);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String shortRet(String body) {
        try {
            JSONObject j = new JSONObject(body);
            JSONArray a = j.optJSONArray("ret");
            if (a != null && a.length() > 0) return a.optString(0, "");
            Object r = j.opt("ret");
            return r == null ? "?" : String.valueOf(r);
        } catch (Throwable t) {
            return "?";
        }
    }

    /**
     * 抢购：直接用公共目录档案里的勾选商品 id 并发下单（不现拉列表）
     * @param ctx     上下文
     * @param code    档案 code(XIANYU_MEDAL / PACKAGE_STAR / BEAN)
     * @param ids     用户勾选的商品 id（逗号分隔）
     * @param api     下单接口
     * @param ver     版本
     * @param dataTpl 下单参数模板
     */
    public static String grabFromArchive(Context ctx, String code, String ids, String api,
                                        String ver, String dataTpl) {
        StringBuilder sb = new StringBuilder();
        sb.append("⏱ 抢购[").append(code).append("] 走公共档案(不现拉)\n");
        // 1) 读档案
        String shelf = null;
        try {
            File dl = new File(android.os.Environment.getExternalStorageDirectory(), "Download");
            File f = new File(dl, "caiyu_shelf_" + code + ".json");
            if (f.exists() && f.length() > 100) {
                byte[] b = new byte[(int) f.length()];
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                int r = in.read(b);
                in.close();
                if (r > 0) shelf = new String(b, 0, r, "UTF-8");
            }
        } catch (Throwable ignored) {
        }
        if (shelf == null) {
            sb.append("  档案缺失: caiyu_shelf_").append(code).append(".json\n");
            return sb.toString();
        }
        // 2) 从档案取勾选商品（name + id + 价格）
        List<String[]> picked = pickFromArchive(shelf, ids);
        sb.append("  档案商品 ").append(pickCount(shelf)).append(" 件, 命中勾选 ").append(picked.size()).append(" 项\n");
        if (picked.isEmpty()) {
            sb.append("  未命中勾选商品\n");
            return sb.toString();
        }
        // 3) 并发下单
        final int[] ok = new int[]{0};
        final int[] fail = new int[]{0};
        List<Thread> pool = new ArrayList<>();
        final List<String[]> queue = new ArrayList<>(picked);
        final Object lock = new Object();
        int threads = Math.min(6, Math.max(1, queue.size()));
        for (int t = 0; t < threads; t++) {
            Thread th = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        String[] it;
                        synchronized (lock) {
                            if (queue.isEmpty()) return;
                            it = queue.remove(0);
                        }
                        try {
                            String data = fillTemplate(dataTpl, it[0], it[1], it[2]);
                            String body = ApiDirect.sendWaitDirect(ctx.getClassLoader(), api, ver, data, 12000L);
                            if (body != null && body.contains("SUCCESS")) {
                                synchronized (lock) {
                                    ok[0]++;
                                }
                            } else {
                                synchronized (lock) {
                                    fail[0]++;
                                }
                            }
                        } catch (Throwable ignored) {
                            synchronized (lock) {
                                fail[0]++;
                            }
                        }
                    }
                }
            }, "rh-archive-grab-" + t);
            pool.add(th);
            th.start();
        }
        for (Thread th : pool) {
            try {
                th.join();
            } catch (Throwable ignored) {
            }
        }
        sb.append("  下单完成: 成功 ").append(ok[0]).append(" / 失败 ").append(fail[0]).append('\n');
        return sb.toString();
    }

    /** 从档案 JSON 里挑出勾选商品 -> [id, name, price] */
    private static List<String[]> pickFromArchive(String shelf, String ids) {
        List<String[]> out = new ArrayList<>();
        try {
            JSONObject j = new JSONObject(shelf);
            JSONArray items = j.optJSONArray("items");
            if (items == null) return out;
            for (String id : (ids == null ? "" : ids).split("[,，;；\\s]+")) {
                if (id.isEmpty()) continue;
                for (int i = 0; i < items.length(); i++) {
                    JSONObject it = items.optJSONObject(i);
                    if (it == null) continue;
                    String iid = opt(it, "id", opt(it, "benefitId", opt(it, "code", "")));
                    String nm = opt(it, "name", opt(it, "title", opt(it, "showName", "")));
                    String pr = opt(it, "price", opt(it, "priceText", opt(it, "consumePoints", "")));
                    if (iid.equals(id) || nm.contains(id) || id.contains(iid)) {
                        out.add(new String[]{iid, nm, pr});
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static int pickCount(String shelf) {
        try {
            JSONArray a = new JSONObject(shelf).optJSONArray("items");
            return a == null ? 0 : a.length();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String opt(JSONObject o, String k, String def) {
        try {
            Object v = o.opt(k);
            return v == null ? def : String.valueOf(v);
        } catch (Throwable t) {
            return def;
        }
    }

    /** 把商品信息填进下单模板（占位 {ID} {NAME} {PRICE}） */
    private static String fillTemplate(String tpl, String id, String name, String price) {
        String s = tpl == null || tpl.length() == 0 ? "{\"pointProductCode\":\"{ID}\"}" : tpl;
        s = s.replace("{ID}", id).replace("{NAME}", name).replace("{PRICE}", price);
        return s;
    }
}
