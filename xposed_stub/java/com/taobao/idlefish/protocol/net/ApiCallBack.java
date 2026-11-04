package com.taobao.idlefish.protocol.net;

/**
 * 仅供编译使用的桩类（stub）。
 *
 * 闲鱼的 ApiCallBack 是宿主 dex 里的抽象类，我们的编译环境拿不到它，
 * 但 CoinApiCallback 必须继承它才能作为 send() 的回调参数。
 *
 * 因此这里照抄真实签名，只在编译期使用；打 dex 前会被剔除。
 * 运行期由宿主的真实类接管（PathClassLoader 父优先委派）。
 */
public abstract class ApiCallBack {

    public ApiCallBack() {
    }

    public ApiCallBack(android.content.Context context) {
    }

    public android.content.Context getContext() {
        return null;
    }

    public void setContext(android.content.Context context) {
    }

    public abstract void onFailed(String code, String msg);

    public abstract void onSuccess(ResponseParameter response);
}
