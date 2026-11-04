package caiyu.app;

import com.taobao.idlefish.protocol.net.ApiCallBack;
import com.taobao.idlefish.protocol.net.ResponseParameter;

/**
 * v1.3.14 照抄 小黄鱼 v1.2.6 CoinTaskEngine 的内部类 Cb（extends 宿主抽象类 ApiCallBack）。
 *
 * 关键：ApiCallBack 是【抽象类】不是接口，所以不能用 Proxy 代理
 *   （用 Proxy 会抛 IllegalArgumentException，导致高层协议栈通道完全不发请求）。
 *   编译期用 stub 的抽象类，运行时由宿主真实类接管（父优先委派）。
 */
public class XhyCb extends ApiCallBack {

    /** 回调结果: {"api":..,"data":..,"ret":[..],"code":..,"msg":..} */
    public interface Sink {
        void onBody(String body);
    }

    private final Sink sink;
    private final String api;

    public XhyCb(String api, Sink sink) {
        super();
        this.api = api;
        this.sink = sink;
    }

    @Override
    public void onFailed(String code, String msg) {
        try {
            if (sink != null) {
                sink.onBody("{\"api\":\"" + api + "\",\"data\":{},\"ret\":[\"FAIL::"
                        + (code == null ? "" : code) + " " + (msg == null ? "" : msg)
                        + "\"],\"code\":\"" + (code == null ? "" : code) + "\"}");
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onSuccess(ResponseParameter response) {
        try {
            String rawStr = "";
            try {
                Object raw = response.getData();
                if (raw != null) rawStr = String.valueOf(raw);
            } catch (Throwable ignored) {
            }
            String code = "";
            String msg = "";
            try { code = String.valueOf(response.getCode()); } catch (Throwable ignored) { }
            try { msg = response.getMsg(); } catch (Throwable ignored) { }
            StringBuilder ret = new StringBuilder();
            try {
                String[] arr = response.getRet();
                if (arr != null) {
                    for (int i = 0; i < arr.length; i++) {
                        if (i > 0) ret.append(" | ");
                        ret.append(arr[i] == null ? "" : arr[i]);
                    }
                    if ((msg == null || msg.length() == 0) && arr.length > 0) msg = arr[0];
                }
            } catch (Throwable ignored) {
            }
            StringBuilder sb = new StringBuilder();
            sb.append("{\"api\":\"").append(api).append("\",\"data\":");
            sb.append(rawStr.length() > 2 ? rawStr : "{}");
            sb.append(",\"ret\":[\"").append(ret.toString().replace("\"", "\\\"")).append("\"]");
            sb.append(",\"code\":\"").append(code).append("\"");
            sb.append(",\"msg\":\"").append(msg == null ? "" : msg.replace("\"", "\\\"")).append("\"}");
            if (sink != null) sink.onBody(sb.toString());
        } catch (Throwable ignored) {
        }
    }
}
