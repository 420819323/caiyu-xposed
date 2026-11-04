package caiyu.app;

/** v1.3.13 分身/多开隔离工具: 用户空间判定 / 端口 / 目录 / 激活标记 */
public final class RhUser {

    private RhUser() {}

    /** 当前用户号(uid = userId * 100000 + appId) */
    public static int userId() {
        try {
            return android.os.Process.myUid() / 100000;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 是否分身/多开(非主空间) */
    public static boolean isClone() {
        return userId() != 0;
    }

    /** 引擎报告服务端口: 主空间 27715, 分身 27715+userId(互不冲突) */
    public static int port() {
        return 27715 + userId();
    }

    /** 该用户空间的引擎覆盖配置路径(主空间 /storage/emulated/0/..., 分身 /storage/emulated/10/...) */
    public static String overridePath() {
        return "/storage/emulated/" + userId()
                + "/Android/data/com.taobao.idlefish/files/rh_config.json";
    }

    /** 该用户空间的宿主引擎目录(外部) */
    public static String hostDir() {
        return "/storage/emulated/" + userId() + "/Android/data/com.taobao.idlefish/files";
    }

    /** 引擎注入标记文件(在宿主 app 的内部 files 目录, 天然按用户隔离) */
    public static String injectedMarkerPath() {
        return "/data/user/" + userId() + "/com.taobao.idlefish/files/rh_injected.txt";
    }
}
