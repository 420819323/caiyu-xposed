package caiyu.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 模块主界面（液态玻璃亮色版）：
 * - 三页横滑（主页 / 日志 / 关于）+ 果冻 pill Tab + 贝塞尔缓动视差
 * - 主页：头卡 / 状态脉冲 / 开始钓鱼 / 功能开关抽屉（LiquidSwitch）/ 间隔分钟制点击填写
 * - 日志：三通道读钓鱼报告（直读 / socket / su，全失败时逐通道诊断），钓鱼触发走 socket RUN
 * - 关于：GitHub 更新检查（有新版本红点 + 副标题，无则隐藏副标题自动居中）
 * - 配置即改即存（SharedPreferences），重启闲鱼生效
 */
public class MainActivity extends Activity {

    private static final String ACTION_MTOP_CALL = "caiyu.MTOP_CALL";
    private static final String ACTION_RESULT = "caiyu.RESULT";
    private static final String FISH_PKG = "com.taobao.idlefish";
    private static final String RELEASES_URL =
            "https://github.com/420819323/caiyu-xposed/releases/latest";
    private static final String GITEE_RELEASES_URL =
            "https://gitee.com/420819323/caiyu-xposed/releases";
    private static final String PAN_URL =
            "https://1827807734.share.123pan.cn/123pan/5faujv-budcH?pwd=iHLf";
    private static final String REPO_URL = "https://github.com/420819323/caiyu-xposed";

    /* 导航 */
    private ViewGroup track;
    private View pagesWrap;
    private View pill;
    private LinearLayout tabHome, tabLog, tabAbout;
    private ImageView[] tabIcons;
    private TextView[] tabLabels;
    private int cur = 0;
    private boolean pillReady = false;

    /* 控件 */
    private TextView tvVersion, tvStatus, tvStatusMeta, tvReport, tvGhSub, tvGhVal, tvLspState, tvRootState, tvCoinToday;
    /** 头卡同步循环：前台每 10s 重读差分日志（引擎采集 60s 周期，显示滞后 ≤10s），onPause 停 */
    private Handler coinUiHandler;
    private Runnable coinUiLoop;
    private volatile boolean coinRefreshing = false;
    private View dotNew, dotOk, pulseHalo, scoutArgs, rowUpdate, rowCoolapk;
    private View drawerHead, drawerContent;
    private TextView tvDrawerArrow;
    private boolean drawerOpen = true;
    private View drawerHead2, drawerContent2;
    private TextView tvDrawerArrow2;
    private boolean drawerOpen2 = true;
    private View drawerHead3, drawerContent3;
    private TextView tvDrawerArrow3;
    /** 🎒 背包功能第三个折叠面板状态 */
    private boolean drawerOpen3 = true;
    /** 抽屉动画互斥标记（true=动画进行中忽略点击） */
    private final java.util.concurrent.atomic.AtomicBoolean drawerBusy = new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean drawerBusy2 = new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean drawerBusy3 = new java.util.concurrent.atomic.AtomicBoolean(false);
    private View linkPicker; // 下载渠道选择弹层（非空 = 正在显示）
    private LiquidSwitch swAutoRun, swMtop, swAds, swScout, swPolish, swToast, swFishMedia, swPondTask, swNoChatSwipe;
    // v1.2.1 直达开关：每日签到 / 跳格子掷骰 / 后台守护
    private LiquidSwitch swSignIn, swMapRoll, swGuard;
    // 🎒 背包自动使用：6 道具行（输入框+开关）
    private android.widget.EditText etBagLuck, etBag8, etBag12, etBagRocket, etBagDouble, etBagGgk;
    private LiquidSwitch swBagLuck, swBag8, swBag12, swBagRocket, swBagDouble, swBagGgk;
    private EditText etPattern, etMax;
    private Button btnFish, btnCainiao, btnRefresh, btnExportLog;
    // v1.3.2 主题与外观（关于页）：跟随时间黑白 + 自定义背景色
    private TextView tvThemeMode, tvBgColor;

    private boolean dirty = false;
    private boolean logLoaded = false;
    // v1.2.1 日志缓存：最近一次成功读到的报告（全通道失败时兜底展示，解决"进去看不到内容"）
    private String lastReportCache = null;
    private String lastReportVia = null;
    private long lastReportAt = 0L;
    private boolean updateCheckFailed = false;

    private final BroadcastReceiver resultReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            String report = intent.getStringExtra("report");
            if (tvReport == null) return;
            tvReport.setText(report == null || report.trim().isEmpty()
                    ? "暂无钓鱼记录（先跑一轮）" : report);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 亮色状态栏 / 导航栏，与 blob 背景衔接；v1.3.2 深色主题下反转
        boolean darkTheme = RhTheme.isDark(this);
        getWindow().setStatusBarColor(darkTheme ? 0xFF121316 : 0xFFFDF3E3);
        getWindow().setNavigationBarColor(darkTheme ? 0xFF121316 : 0xFFF2F4F8);
        int sysUi = darkTheme ? 0
                : (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        getWindow().getDecorView().setSystemUiVisibility(sysUi);

        setContentView(R.layout.activity_main);

        track = findViewById(R.id.track);
        pagesWrap = findViewById(R.id.pagesWrap);
        pill = findViewById(R.id.pill);
        tabHome = findViewById(R.id.tabHome);
        tabLog = findViewById(R.id.tabLog);
        tabAbout = findViewById(R.id.tabAbout);
        tabIcons = new ImageView[]{findViewById(R.id.ivTabHome), findViewById(R.id.ivTabLog), findViewById(R.id.ivTabAbout)};
        tabLabels = new TextView[]{findViewById(R.id.tvTabHome), findViewById(R.id.tvTabLog), findViewById(R.id.tvTabAbout)};

        tvVersion = findViewById(R.id.tvVersion);
        tvStatus = findViewById(R.id.tvStatus);
        tvStatusMeta = findViewById(R.id.tvStatusMeta);
        tvReport = findViewById(R.id.tvReport);
        tvGhSub = findViewById(R.id.tvGhSub);
        tvGhVal = findViewById(R.id.tvGhVal);
        tvLspState = findViewById(R.id.tvLspState);
        tvRootState = findViewById(R.id.tvRootState);
        tvCoinToday = findViewById(R.id.tvCoinToday);
        dotNew = findViewById(R.id.dotNew);
        dotOk = findViewById(R.id.dotOk);
        pulseHalo = findViewById(R.id.pulseHalo);
        scoutArgs = findViewById(R.id.scoutArgs);
        rowUpdate = findViewById(R.id.rowUpdate);
        rowCoolapk = findViewById(R.id.rowCoolapk);
        swAutoRun = findViewById(R.id.swAutoRun);
        swMtop = findViewById(R.id.swMtop);
        swAds = findViewById(R.id.swAds);
        swScout = findViewById(R.id.swScout);
        swPolish = findViewById(R.id.swPolish);
        swToast = findViewById(R.id.swToast);
        swSignIn = findViewById(R.id.swSignIn);
        swMapRoll = findViewById(R.id.swMapRoll);
        swGuard = findViewById(R.id.swGuard);
        drawerHead = findViewById(R.id.drawerHead);
        drawerContent = findViewById(R.id.drawerContent);
        tvDrawerArrow = findViewById(R.id.tvDrawerArrow);
        drawerHead2 = findViewById(R.id.drawerHead2);
        drawerContent2 = findViewById(R.id.drawerContent2);
        tvDrawerArrow2 = findViewById(R.id.tvDrawerArrow2);
        drawerHead3 = findViewById(R.id.drawerHead3);
        drawerContent3 = findViewById(R.id.drawerContent3);
        tvDrawerArrow3 = findViewById(R.id.tvDrawerArrow3);
        swFishMedia = findViewById(R.id.swFishMedia);
        swPondTask = findViewById(R.id.swPondTask);
        swNoChatSwipe = findViewById(R.id.swNoChatSwipe);
        // 🎒 背包功能控件
        etBagLuck = findViewById(R.id.etBagLuck);       swBagLuck = findViewById(R.id.swBagLuck);
        etBag8 = findViewById(R.id.etBag8);             swBag8 = findViewById(R.id.swBag8);
        etBag12 = findViewById(R.id.etBag12);           swBag12 = findViewById(R.id.swBag12);
        etBagRocket = findViewById(R.id.etBagRocket);   swBagRocket = findViewById(R.id.swBagRocket);
        etBagDouble = findViewById(R.id.etBagDouble);   swBagDouble = findViewById(R.id.swBagDouble);
        etBagGgk = findViewById(R.id.etBagGgk);         swBagGgk = findViewById(R.id.swBagGgk);
        // 鱼塘任务副标题：「未完善，谨慎开启」染红（8 字符，span 前后含逗号）
        android.widget.TextView tvPondWarn = findViewById(R.id.tvPondWarn);
        String pw = tvPondWarn.getText().toString();
        android.text.SpannableString pwSs = new android.text.SpannableString(pw);
        int pwIdx = pw.indexOf("未完善，谨慎开启");
        if (pwIdx >= 0) {
            pwSs.setSpan(new android.text.style.ForegroundColorSpan(0xFFE53935),
                    pwIdx, pwIdx + 8, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            tvPondWarn.setText(pwSs);
        }
        etPattern = findViewById(R.id.etPattern);
        etMax = findViewById(R.id.etMax);
        btnFish = findViewById(R.id.btnFish);
        btnCainiao = findViewById(R.id.btnCainiao);
        btnRefresh = findViewById(R.id.btnRefresh);
        btnExportLog = findViewById(R.id.btnExportLog);
        // v1.3.2 主题与外观
        tvThemeMode = findViewById(R.id.tvThemeMode);
        tvBgColor = findViewById(R.id.tvBgColor);
        setupThemeUi();
        RhTheme.apply(this);

        // v1.3.0 功能矩阵（全部新功能归纳首页）
        LinearLayout funcMatrix = findViewById(R.id.funcMatrix);
        if (funcMatrix != null) {
            RhUiMatrix.build(this, funcMatrix);
            RhTheme.tintDynamicGlass(funcMatrix); // v1.3.2 深色主题下动态磁贴同步换色
        }

        // v1.3.0 旧版三个折叠面板（常用功能/强化功能/背包功能）已全部并入上方 funcMatrix，
        // 保留视图绑定只为兼容既有监听，整体隐藏避免与新矩阵重复显示
        hideLegacyPanels();

        // 版本号
        String ver = UpdateChecker.currentVersion(this);
        tvVersion.setText("v" + ver + " · LSPosed");
        tvGhVal.setText("v" + ver + " ›");

        // 模块启用状态：读自身 SharedPreferences（不得调 ConfigManager.load——
        // 它内部用 XSharedPreferences/XposedBridge，模块自身进程无 Xposed 环境会闪退）
        JSONObject cfg = currentConfig();
        boolean enabled = cfg.optBoolean("enabled", true);
        tvStatus.setText(enabled ? "引擎运行中" : "模块未启用 · 请在 LSPosed 中启用");
        tvStatus.setTextColor(enabled ? 0xFF23201D : 0xFFB35F00);
        // 间隔分钟制（2026-10-19 UI 改版）：新键 autoRunIntervalMin，旧键 autoRunIntervalHours 兼容换算
        int mins = cfg.optInt("autoRunIntervalMin", -1);
        if (mins < 0) mins = cfg.optInt("autoRunIntervalHours", 4) * 60;
        mins = Math.min(1440, Math.max(0, mins));
        tvStatusMeta.setText("自动间隔 " + mins + " 分钟 ▾");

        // ===== 开关初始态（静默，不触发持久化） =====
        swAutoRun.setOnSilent(cfg.optBoolean("autoRun", true));
        swMtop.setOnSilent(cfg.optBoolean("mtopHook", true));
        swAds.setOnSilent(cfg.optBoolean("adSdkPresets", true));
        swScout.setOnSilent(true); // 侦察模式 UI 已隐藏：功能保持默认开启
        swPolish.setOnSilent(cfg.optBoolean("polish", true));
        swToast.setOnSilent(cfg.optBoolean("toastNotify", true));
        swSignIn.setOnSilent(cfg.optBoolean("signInOn", true));
        swMapRoll.setOnSilent(cfg.optBoolean("mapRollOn", true));
        swGuard.setOnSilent(cfg.optBoolean("guard", true));
        scoutArgs.setVisibility(View.GONE); // 恒隐藏
        etMax.setText("400");

        // ===== 开关监听：即改即存 =====
        swAutoRun.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) { put("autoRun", on); }
        });
        swMtop.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) { put("mtopHook", on); }
        });
        swAds.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) { put("adSdkPresets", on); }
        });
        swScout.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override
            public void onToggle(boolean on) {
                // 侦察模式 UI 已隐藏：开关不再可操作，保持恒开（此监听为视图隐藏后的死代码，兜底恒写 true）
                put("scout", true);
                scoutArgs.setVisibility(View.GONE);
            }
        });
        swPolish.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) { put("polish", on); }
        });
        swToast.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) { put("toastNotify", on); }
        });
        // v1.2.1 每日签到开关（FishTaskAuto 默认读 signInOn）
        swSignIn.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) { put("signInOn", on); }
        });
        // v1.2.1 跳格子掷骰开关（FishTaskAuto 默认读 mapRollOn）
        swMapRoll.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) { put("mapRollOn", on); }
        });
        // v1.2.1 后台守护开关：开启=守护服务每 guardIntervalMin 分钟 PING 闲鱼，失活自动拉起（root 静默启动）
        swGuard.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) {
                put("guard", on);
                RhGuardService.setGuard(MainActivity.this, on);
            }
        });
        // 🎣 无水印保存总开关（强化功能抽屉；RhFishFloat.hook 时读 fishMedia）
        swFishMedia.setOnSilent(cfg.optBoolean("fishMedia", true));
        swFishMedia.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) { put("fishMedia", on); }
        });
        // 🐟 鱼塘任务开关：开启=打开闲鱼自动跑一次（RhPondTask.autoRunDaily 读 pond）
        swPondTask.setOnSilent(cfg.optBoolean("pond", true));
        swPondTask.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) { put("pond", on); }
        });
        // 💬 禁止聊天左滑：禁用聊天页左滑进对方主页手势（RhChatHook 60s 热读 noChatSwipe）
        swNoChatSwipe.setOnSilent(cfg.optBoolean("noChatSwipe", false));
        swNoChatSwipe.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) { put("noChatSwipe", on); }
        });
        // 🎒 背包自动使用：初始态 + 绑定（数量 0=全部用光，>0=保留该数量；开关打开立即执行一轮）
        installBag(cfg, etBagLuck, swBagLuck, "bagLuckOn", "bagLuckNum", "好运骰");
        installBag(cfg, etBag8, swBag8, "bag8On", "bag8Num", "八面骰");
        installBag(cfg, etBag12, swBag12, "bag12On", "bag12Num", "十二面骰");
        installBag(cfg, etBagRocket, swBagRocket, "bagRocketOn", "bagRocketNum", "火箭骰子");
        installBag(cfg, etBagDouble, swBagDouble, "bagDoubleOn", "bagDoubleNum", "双倍骰子");
        installBag(cfg, etBagGgk, swBagGgk, "bagGgkOn", "bagGgkNum", "刮刮卡");
        // 🐟 鱼塘任务：触发闲鱼进程内 RhPondTask（AWARD 批量领+签到气泡），报告弹窗
        findViewById(R.id.rowPondTask).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Toast.makeText(MainActivity.this, "🐟 已触发鱼塘任务引擎…", Toast.LENGTH_SHORT).show();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final String kick = socketCmd("POND");
                        if (kick == null || kick.length() == 0) {
                            runUi(new Runnable() {
                                @Override public void run() {
                                    Toast.makeText(MainActivity.this,
                                            "触发失败：闲鱼未运行或 socket 不通", Toast.LENGTH_LONG).show();
                                }
                            });
                            return;
                        }
                        // 引擎后台跑（列表+逐个领奖），轮询等报告生成（最多 40s）
                        String report = null;
                        for (int i = 0; i < 20; i++) {
                            try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
                            String r = socketCmd("POND_REPORT");
                            if (r != null && r.contains("鱼塘任务报告")) { report = r; break; }
                        }
                        final String rep = report;
                        runUi(new Runnable() {
                            @Override public void run() {
                                showPondReport(rep);
                            }
                        });
                    }
                }, "rh-pond-ui").start();
            }
        });



        // ===== v1.3.9 新拟物(soft UI)交互 =====
        applyNeumorphism();
        bindTokenTableButton();
        bindPortSwitches();
        applyFontColorMode();
        refreshShopToken();
        bindApiTableButton();
        bindOpenLogButton();
        bindBorrowModeButton();
        applyLiquidGlassBackground();
        installCrashGuard();

        // ===== v1.3.7 长按入口: 接口能力表 / 任务计划表 =====
        findViewById(R.id.rowPondTask).setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final String t = socketCmd("API_TABLE");
                        runUi(new Runnable() {
                            @Override public void run() {
                                showTextDialog(MainActivity.this, "接口能力表（实测）",
                                        t == null || t.length() == 0 ? "读取失败（闲鱼未运行？）" : t);
                            }
                        });
                    }
                }, "rh-api-table-ui").start();
                return true;
            }
        });
        findViewById(R.id.btnCainiao).setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                runPlan("cn_daily", "菜鸟每日任务计划");
                return true;
            }
        });
        // 长按「购物券」-> 每日代币/积分统计
        try {
            findViewById(R.id.btnRefresh).setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            final String st = socketCmd("TOKEN_STAT");
                            runUi(new Runnable() {
                                @Override public void run() {
                                    showTextDialog(MainActivity.this, "每日代币/积分统计",
                                            st == null || st.length() == 0
                                                    ? "统计失败（引擎进程未运行？）" : st);
                                }
                            });
                        }
                    }, "rh-token-stat-ui").start();
                    return true;
                }
            });
        } catch (Throwable ignored) {
        }
        findViewById(R.id.btnFish).setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                runPlan("idle_daily", "闲鱼每日任务计划");
                return true;
            }
        });

        // ===== 功能开关抽屉：点击展开/收起（高度+透明度动画） =====
        drawerHead.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (drawerBusy.get()) return; // 动画中忽略连点
                drawerOpen = !drawerOpen;
                // 实心三角 ▼：收起 -90°（指向右），展开 0°（指向下），与抽屉动画同步
                tvDrawerArrow.animate().rotation(drawerOpen ? 0f : -90f)
                        .setDuration(drawerOpen ? 260 : 200).start();
                animateDrawer((ViewGroup) drawerContent, drawerOpen, drawerBusy);
            }
        });

        // ===== 强化功能抽屉：同款连体折叠 =====
        drawerHead2.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (drawerBusy2.get()) return;
                drawerOpen2 = !drawerOpen2;
                tvDrawerArrow2.animate().rotation(drawerOpen2 ? 0f : -90f)
                        .setDuration(drawerOpen2 ? 260 : 200).start();
                animateDrawer((ViewGroup) drawerContent2, drawerOpen2, drawerBusy2);
            }
        });

        // ===== 🎒 背包功能抽屉：第三个连体折叠 =====
        drawerHead3.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (drawerBusy3.get()) return;
                drawerOpen3 = !drawerOpen3;
                tvDrawerArrow3.animate().rotation(drawerOpen3 ? 0f : -90f)
                        .setDuration(drawerOpen3 ? 260 : 200).start();
                animateDrawer((ViewGroup) drawerContent3, drawerOpen3, drawerBusy3);
            }
        });

        // v1.3.0 兑换助手面板已移除，其功能并入首页功能矩阵（商店抢购 / 道具任务分区）

        // ===== 自动间隔：点击弹输入卡（分钟制 0-1440） =====
        tvStatusMeta.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askInterval();
            }
        });

        // ===== 双主按钮：开始钓鱼 / 开始收菜（委託 RhUiMatrix 执行分组总开关 + 重启）=====
        btnFish.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                RhUiMatrix.runMaster(MainActivity.this, RhUiMatrix.GROUP_FISH);
            }
        });
        btnCainiao.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                RhUiMatrix.runMaster(MainActivity.this, RhUiMatrix.GROUP_CAINIAO);
            }
        });

        // ===== 刷新报告 =====
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshLog();
            }
        });
        // ===== v1.3.0 日志分类切换：钓鱼（闲鱼）/ 收菜（菜鸟）/ 抓包（v1.3.4） =====
        // LOG_SEVEN_CATS: 七个分类(森林/其他/调试/记录/庄园/运行/错误)
        final int[] catIds = {R.id.segLogForest, R.id.segLogOther, R.id.segLogDebug,
                R.id.segLogRecord, R.id.segLogFarm, R.id.segLogRun, R.id.segLogErr};
        final String[] catKinds = {"forest", "other", "debug", "record", "farm", "run", "err"};
        final TextView[] segFish = new TextView[catIds.length];
        if (segFish != null) {
            View.OnClickListener segClick = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    int id = v.getId();
                    for (int ci = 0; ci < catIds.length; ci++) {
                        if (id == catIds[ci]) { logKind = catKinds[ci]; break; }
                    }
                    // 选中态: 高亮当前分类
                    for (int ci = 0; ci < catIds.length; ci++) {
                        try {
                            TextView tv = segFish[ci];
                            if (tv == null) continue;
                            boolean on = catKinds[ci].equals(logKind);
                            tv.setTextColor(on ? 0xFFB35F00 : 0xFF6E655E);
                            tv.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                            tv.setBackground(on ? getDrawable(R.drawable.bg_glass_pill) : null);
                        } catch (Throwable ignored) { }
                    }
                    refreshLog();
                }
            };
            for (int ci = 0; ci < catIds.length; ci++) {
                try {
                    TextView tv = findViewById(catIds[ci]);
                    segFish[ci] = tv;
                    if (tv != null) tv.setOnClickListener(segClick);
                } catch (Throwable ignored) { }
            }
        }
        // ===== v1.3.5 抓包控制条：开始/停止 + 清空 =====
        final TextView btnCapToggle = findViewById(R.id.btnCapToggle);
        final TextView btnCapClear = findViewById(R.id.btnCapClear);
        if (btnCapToggle != null) {
            btnCapToggle.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean starting = "▶ 开始抓包".contentEquals(btnCapToggle.getText());
                    btnCapToggle.setText(starting ? "⏸ 停止抓包…" : "▶ 开始抓包");
                    new Thread(() -> {
                        MainActivity.socketCmd(starting ? "CAP_ON" : "CAP_OFF");
                        runOnUiThread(() -> {
                            btnCapToggle.setText(starting ? "⏸ 停止抓包" : "▶ 开始抓包");
                            refreshLog();
                        });
                    }, "rh-cap-toggle").start();
                }
            });
        }
        if (btnCapClear != null) {
            btnCapClear.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            MainActivity.socketCmd("CAP_CLEAR");
                            String r = MainActivity.socketCmd("LOGS_CLEAR");
                            // 清掉本机缓存, 避免旧内容又被贴回来
                            lastReportCache = null;
                            lastReportAt = 0;
                            try {
                                getSharedPreferences("config", MODE_PRIVATE)
                                        .edit().remove("last_report").apply();
                            } catch (Throwable ignored) { }
                            final String msg = (r == null || r.isEmpty())
                                    ? "已清空抓包缓冲（任务日志需引擎在闲鱼进程中运行）" : r;
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                                    refreshLog();
                                }
                            });
                        }
                    }, "rh-clear-logs").start();
                }
            });
        }
        // 导出小猪手运行日志（B 类）：su cp 当天 files 运行日志到 sd 卡根目录 xiaozhushou日期.log
        btnExportLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportRunLog();
            }
        });

        // ===== 版本更新行点击：检查失败 → 重试检查；否则弹出下载渠道选择 =====
        rowUpdate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (updateCheckFailed) {
                    checkUpdate();
                    return;
                }
                showDownloadPicker();
            }
        });

        // ===== 作者仓库行点击 → 打开 GitHub 仓库 =====
        rowCoolapk.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL)));
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "无可用浏览器", Toast.LENGTH_SHORT).show();
                }
            }
        });

        // ===== Tab 切换 =====
        View.OnClickListener tl0 = new View.OnClickListener() {
            @Override public void onClick(View v) { setIndex(0); }
        };
        View.OnClickListener tl1 = new View.OnClickListener() {
            @Override public void onClick(View v) { setIndex(1); }
        };
        View.OnClickListener tl2 = new View.OnClickListener() {
            @Override public void onClick(View v) { setIndex(2); }
        };
        tabHome.setOnClickListener(tl0);
        tabLog.setOnClickListener(tl1);
        tabAbout.setOnClickListener(tl2);
        setTabVisual(0, true);
        setTabVisual(1, false);
        setTabVisual(2, false);

        // 状态脉冲光环
        startPulse();

        // pill 定位 + 页面初始偏移（等布局完成）
        tabHome.post(new Runnable() {
            @Override
            public void run() {
                final float w = pagesWrap.getWidth();
                for (int i = 0; i < track.getChildCount(); i++) {
                    track.getChildAt(i).setTranslationX(i * w);
                }
                placePill(0, false);
                pillReady = true;
            }
        });

        // 接收引擎回传的报告
        IntentFilter f = new IntentFilter(ACTION_RESULT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(resultReceiver, f, RECEIVER_EXPORTED);
        } else {
            registerReceiver(resultReceiver, f);
        }

        // 模块状态检测（onResume 统一触发，此处不再重复启动）
        startStateCheck();
        ensureIdlefishEngine();

        // v1.2.1 后台守护：Android 13+ 先请求通知权限（前台服务的可见载体），再按开关启动
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 3001);
        }
        RhGuardService.setGuard(this, cfg.optBoolean("guard", true));

        // 延迟检查更新（避免抢首帧渲染）
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                checkUpdate();
            }
        }, 700);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 每次回到前台重检模块状态（闲鱼可能在后台被启停，一次检测会过期误导）
        startStateCheck();
        startCoinUiLoop(); // 前台同步：每 10s 重算今日领取，引擎采集写入后最迟 10s 上屏
        RhUiMatrix.sUiCtx = this;
        try { RhUiMatrix.refreshReservationTimes(); } catch (Throwable ignored) { }
    }

    /**
     * 模块状态检测（异步防 ANR，两线程并行；onCreate / onResume 都会触发）：
     * - LSPosed 三级判定：① PING 引擎报告服务（最真实：引擎此刻在闲鱼里跑）；
     *   ② 失败时 su 查 LSPosed 日志留痕（本开机周期模块被加载过 = 已启用，
     *   覆盖"闲鱼没跑导致引擎不在"的误报——10-17 用户实锤）；③ 均无 = 未激活
     * - Root = su 试跑（未授权设备首次调用可能触发管理器弹窗，5s 超时判失败）
     */

    /**
     * v1.3.7 任务/抢购引擎跑在【闲鱼进程】里; 闲鱼没启动 -> 引擎不存在 -> 任务/抢购全不跑。
     * 这里在菜鱼 App 启动时用 root 后台拉起闲鱼(拉完立即回桌面, 不抢前台)。
     */
    private void ensureIdlefishEngine() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(1500);
                    String pid = suExec("pidof com.taobao.idlefish");
                    if (pid != null && pid.trim().length() > 0) return;
                    // v1.3.9 不再后台拉起闲鱼:
                    //   MIUI 会判定"后台弹出界面"并弹权限管理页, 还会反制限制本 App 的窗口
                    //   (FrameInsert open fail -> 菜鱼窗口 0x0, 界面空白)
                    // 现在只提示, 由用户手动打开闲鱼; 引擎由守护服务用广播唤起
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                if (tvStatus != null) {
                                    // v1.3.14 无响应时给出明确原因与可执行动作(不再静默空白)
                                    String why = "闲鱼未运行 · 请手动打开闲鱼以激活引擎";
                                    if (RhUser.isClone()) {
                                        why = "分身内引擎无响应 · 请确认该分身已在 LSPosed 中单独挂载本模块"
                                                + "(user=" + RhUser.userId() + ")";
                                    }
                                    tvStatus.setText(why);
                                    tvStatus.setTextColor(0xFFE2552D);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
        }, "rh-ensure-engine").start();
    }

    private void startStateCheck() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                // v1.3.14 分身判定: 连【本用户空间】的引擎端口(27715+uid)。
                //   分身未挂载时该端口无引擎 -> PING 失败 -> 显示未挂载(不再被主空间"已激活"串味)。
                boolean ok = false;
                try {
                    ok = socketPing(RhUser.port());
                } catch (Throwable ignored) {
                }
                if (!ok && !RhUser.isClone()) {
                    // 闲鱼未运行时引擎必然不在——回查 LSPosed 模块日志留痕(仅主空间参考;
                    //   分身不用这个全局兜底, 否则主空间"已激活"会串到分身)
                    String out = suExec("grep -c -E 'caiyu|piggyhand' $(ls -t /data/adb/lspd/log/modules_*.log 2>/dev/null | head -1) 2>/dev/null");
                    ok = parseIntSafe(out) > 0;
                }
                final boolean okF = ok;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        // v1.3.14 分身隔离: 判定只认【本用户空间引擎是否在跑】
                        boolean okF2 = okF;
                        tvLspState.setText(okF2 ? "LSPosed：已激活" : "LSPosed：未激活(分身需单独挂载)");
                        if (RhUser.isClone()) {
                            tvLspState.setText(okF2 ? "LSPosed：已激活(分身 user=" + RhUser.userId() + ")"
                                    : "LSPosed：未激活(分身 user=" + RhUser.userId() + " 需单独挂载)");
                        }
                        tvLspState.setTextColor(okF ? 0xFF0DB85A : 0xFFD32F2F);
                    }
                });
            }
        }, "rh-lsp-check").start();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean ok = hasRootAccess();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        tvRootState.setText(ok ? "Root权限：已激活" : "Root权限：未激活");
                        tvRootState.setTextColor(ok ? 0xFF0DB85A : 0xFFD32F2F);
                    }
                });
            }
        }, "rh-root-check").start();
    }

    /** 前台同步循环：进前台立即刷一轮，之后每 10s 一轮；与引擎 60s 采集周期错频，读到新行即上屏 */
    private void startCoinUiLoop() {
        if (coinUiHandler == null) coinUiHandler = new Handler(Looper.getMainLooper());
        if (coinUiLoop == null) {
            coinUiLoop = new Runnable() {
                @Override
                public void run() {
                    refreshCoinToday();
                    coinUiHandler.postDelayed(this, 10000L);
                }
            };
        }
        coinUiHandler.removeCallbacks(coinUiLoop);
        refreshCoinToday();
        coinUiHandler.postDelayed(coinUiLoop, 10000L);
    }

    private void stopCoinUiLoop() {
        if (coinUiHandler != null && coinUiLoop != null) coinUiHandler.removeCallbacks(coinUiLoop);
    }

    /**
     * 读差分日志重算今日领取并上屏（重入保护：su cat 约 1s，10s 周期不会堆积）。
     * 一次 su 读「昨日最后一行 + 今日全文」，相邻行差分：涨了累加、跌了（兑换支出）跳过。
     * 拿不到值不改 UI（保留上次显示），不存在假 0。
     */
    private void refreshCoinToday() {
        if (coinRefreshing) return;
        coinRefreshing = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                long gain = -1;
                try {
                    java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("yyyy.MM.dd", Locale.US);
                    String today = df.format(new java.util.Date());
                    String yest = df.format(new java.util.Date(System.currentTimeMillis() - 86400000L));
                    String dir = "/storage/emulated/0/Android/data/com.taobao.idlefish/files";
                    String out = suExec("tail -1 '" + dir + "/zhushou_" + yest
                            + ".log' 2>/dev/null; echo '---RHSEP---'; cat '"
                            + dir + "/zhushou_" + today + ".log' 2>/dev/null");
                    if (out != null && out.contains("---RHSEP---")) {
                        String[] parts = out.split("---RHSEP---", 2);
                        java.text.SimpleDateFormat tf =
                                new java.text.SimpleDateFormat("yyyy.MM.dd HH:mm:ss", Locale.US);
                        ArrayList<long[]> rows = new ArrayList<long[]>();
                        collectCoinRows(parts[0], tf, rows);
                        collectCoinRows(parts[1], tf, rows);
                        java.util.Collections.sort(rows, new Comparator<long[]>() {
                            @Override
                            public int compare(long[] a, long[] b) {
                                return a[0] < b[0] ? -1 : (a[0] > b[0] ? 1 : 0);
                            }
                        });
                        int startIdx = -1;
                        for (int i = 0; i < rows.size(); i++) {
                            if (today.equals(df.format(new java.util.Date(rows.get(i)[0])))) {
                                startIdx = i;
                                break;
                            }
                        }
                        if (startIdx >= 0) {
                            gain = 0;
                            // 基准=今日首行的上一行（即昨日最后一行，跨天衔接）；首日无昨日文件则基准=首行自身
                            long prev = startIdx > 0 ? rows.get(startIdx - 1)[1] : rows.get(startIdx)[1];
                            for (int i = startIdx; i < rows.size(); i++) {
                                long v = rows.get(i)[1];
                                if (v > prev) gain += v - prev; // 只记增加的，不记支出
                                prev = v;
                            }
                        }
                    }
                } catch (Throwable t) {
                    gain = -1;
                }
                final long g = gain;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (g >= 0) {
                            tvCoinToday.setText("今日领取：" + g);
                            tvCoinToday.setTextColor(0xFF0DB85A);
                        }
                        // g < 0：不改 UI——保留上次成功值或初始「--」占位，10s 后下轮重试
                    }
                });
                coinRefreshing = false;
            }
        }, "rh-coin-check").start();
    }

    /**
     * 导出小猪手运行日志（B 类，10-17）：su cp 当天 files 运行日志到 sd 卡根目录。
     * 文件名 xiaozhushouYYYY.MM.DD.log；cp 一步到位不经 App 内存（日志可达数百 KB）。
     */
    private void exportRunLog() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("yyyy.MM.dd", Locale.US);
                String day = df.format(new java.util.Date());
                String src = "/storage/emulated/0/Android/data/com.taobao.idlefish/files/zhushou_run_" + day + ".log";
                String dst = "/storage/emulated/0/xiaozhushou" + day + ".log";
                String probe = suExec("ls -la '" + src + "' 2>/dev/null");
                final String msg;
                if (probe == null || probe.trim().isEmpty()) {
                    msg = "今天还没有运行日志（引擎运行后自动产生）";
                } else {
                    String r = suExec("cp -f '" + src + "' '" + dst + "' 2>&1; chmod 644 '" + dst + "' 2>/dev/null");
                    boolean ok = r != null && !r.contains("No such") && !r.contains("denied") && !r.contains("Permission");
                    msg = ok ? "已导出到 sd 卡根目录：xiaozhushou" + day + ".log" : "导出失败：" + r;
                }
                final String m = msg;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(MainActivity.this, m, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "rh-export").start();
    }

    /** su 执行任意命令（5s 超时）。返回 stdout（可能为空串），失败/超时返回 null */
    private static String suExec(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            boolean done = p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                p.destroy();
                return null;
            }
            return readAll(p.getInputStream());
        } catch (Throwable t) {
            try {
                if (p != null) p.destroy();
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    /** 宽松解析首个整数（"12\n" → 12），失败返回 -1 */
    private static int parseIntSafe(String s) {
        if (s == null) return -1;
        try {
            StringBuilder sb = new StringBuilder();
            for (char ch : s.trim().toCharArray()) {
                if (ch >= '0' && ch <= '9') sb.append(ch);
                else if (sb.length() > 0) break;
            }
            return sb.length() == 0 ? -1 : Integer.parseInt(sb.toString());
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 解析余额日志行「yyyy.MM.dd HH:mm:ss val」进 rows（容错跳过残行/空行/CRLF） */
    private static void collectCoinRows(String text, java.text.SimpleDateFormat tf, ArrayList<long[]> rows) {
        if (text == null) return;
        String[] lines = text.split("\n");
        for (String ln : lines) {
            String s = ln.trim();
            if (s.length() == 0) continue;
            String[] tk = s.split("[ \\t]+");
            if (tk.length < 3) continue;
            try {
                long ts = tf.parse(tk[0] + " " + tk[1]).getTime();
                long v = Long.parseLong(tk[2].trim());
                if (v >= 0) rows.add(new long[]{ts, v});
            } catch (Throwable ignored) {
            }
        }
    }

    /* ============================ 导航：三页横滑 + 果冻 pill ============================ */

    private View tab(int i) {
        return i == 0 ? tabHome : i == 1 ? tabLog : tabAbout;
    }

    private void setIndex(int i) {
        try {
        android.util.Log.i("RhTab", "setIndex -> " + i + " cur=" + cur
                + " trackW=" + (track == null ? -1 : track.getWidth()));
        if (i == cur) return;
        final int dir = i > cur ? 1 : -1;

        if (pillReady) animatePill(i, dir);

        // 页面横滑（ViewPager 式：各页叠在本地 0 位，仅动 translationX，
        // 规避父容器把超出自身边界的子页裁剪掉的问题）+ 入页视差
        animatePages(cur, i, dir);

        setTabVisual(cur, false);
        setTabVisual(i, true);
        cur = i;

        // v1.2.1 每次进日志页都自动拉取（此前仅首次，闲鱼刚启动或前次失败时看不到内容）
        if (i == 1) {
            refreshLog();
        }
        } catch (Throwable ignored) { }
    }

    /** 页面横滑动画：每帧更新各页 translationX，入页带视差偏移 + 透明度渐入 */
    private void animatePages(final int from, final int to, final int dir) {
        final float w = pagesWrap.getWidth();
        if (w <= 0) return;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(550);
        a.setInterpolator(BezierInterpolator.jelly());
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator anim) {
                float t = (float) anim.getAnimatedValue();
                float off = (from + (to - from) * t) * w;
                int n = track.getChildCount();
                for (int idx = 0; idx < n; idx++) {
                    View page = track.getChildAt(idx);
                    float base = idx * w - off;
                    if (idx == to) {
                        page.setTranslationX(base + dir * -dp(26) * (1f - t));
                        page.setAlpha(0.4f + 0.6f * t);
                    } else {
                        page.setTranslationX(base);
                    }
                }
            }
        });
        a.start();
    }

    /** pill 滑动：中段拉伸 1.32 倍模拟果冻，两端回收 */
    private void animatePill(int i, int dir) {
        View tab = tab(i);
        final float fromTx = pill.getTranslationX();
        final float toTx = tab.getX() + dp(3) - dp(7);
        final float stretch = Math.min(1.32f, 1f + Math.abs(toTx - fromTx) / (240 * getResources().getDisplayMetrics().density));
        pill.setPivotX(dir > 0 ? 0 : pill.getWidth());
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(560);
        a.setInterpolator(BezierInterpolator.jelly());
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator anim) {
                float t = (float) anim.getAnimatedValue();
                pill.setTranslationX(fromTx + (toTx - fromTx) * t);
                float s = 1f + (stretch - 1f) * (float) Math.sin(Math.PI * t);
                pill.setScaleX(s);
            }
        });
        a.start();
    }

    private void placePill(int i, boolean animate) {
        View tab = tab(i);
        float tx = tab.getX() + dp(3) - dp(7);
        int w = tab.getWidth() - dp(6);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) pill.getLayoutParams();
        if (lp.width != w) {
            lp.width = w;
            pill.setLayoutParams(lp);
        }
        pill.setPivotX(0);
        if (animate) {
            pill.animate().translationX(tx).setDuration(300).start();
        } else {
            pill.setTranslationX(tx);
        }
    }

    /* ==================== v1.3.9 新拟物交互 + 代币数据表 ==================== */



    /** v1.3.9 全局崩溃兜底: 落盘证据 + 回到首页, 避免"一点就闪退" */
    private void installCrashGuard() {
        try {
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                @Override
                public void uncaughtException(Thread th, Throwable e) {
                    try {
                        java.io.File f = new java.io.File(getFilesDir(), "rh_crash.txt");
                        java.io.FileWriter w = new java.io.FileWriter(f, true);
                        w.write(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA)
                                .format(new java.util.Date()) + " [" + th.getName() + "] "
                                + e.getClass().getName() + ": " + e.getMessage() + "\n");
                        StackTraceElement[] st = e.getStackTrace();
                        for (int i = 0; i < st.length && i < 24; i++) {
                            w.write("    at " + st[i].toString() + "\n");
                        }
                        w.close();
                    } catch (Throwable ignored) {
                    }
                    try {
                        Intent i2 = new Intent(MainActivity.this, MainActivity.class);
                        i2.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                        startActivity(i2);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** v1.3.9 液态玻璃背景: 程序生成柔和径向渐变(不拉伸位图, 杜绝花屏) */
    private void applyLiquidGlassBackground() {
        try {
            View root = findViewById(R.id.neuRoot);
            if (root == null) return;
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setOrientation(android.graphics.drawable.GradientDrawable.Orientation.TL_BR);
            g.setColors(new int[]{0xFFF7EFE6, 0xFFF2E8E0, 0xFFEDE6E2, 0xFFF4EDE4});
            g.setGradientType(android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT);
            g.setGradientRadius(1200f);
            root.setBackground(g);
            View glass = findViewById(R.id.neuGlassLayer);
            if (glass != null) {
                android.graphics.drawable.GradientDrawable gg = new android.graphics.drawable.GradientDrawable();
                gg.setOrientation(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM);
                gg.setColors(new int[]{0x38FFFFFF, 0x10FFFFFF, 0x00FFFFFF});
                glass.setBackground(gg);
            }
        } catch (Throwable ignored) {
        }
    }

    private void applyNeumorphism() {
        try {
            int[] keys = {R.id.btnFish, R.id.btnCainiao, R.id.btnRefresh, R.id.btnExportLog};
            for (int id : keys) {
                try { NeuUi.keycap(findViewById(id)); } catch (Throwable ignored) { }
            }
            try {
                final NeuSwitch sw = findViewById(R.id.neuEngineSwitch);
                if (sw != null) {
                    ConfigManager cfg = ConfigManager.load();
                    boolean engOn = cfg != null && cfg.guard;
                    sw.setOn(engOn, false);
                    try { NeuChart.setSaturation(findViewById(R.id.tvCoinToday), engOn ? 1f : 0f); } catch (Throwable ignored) { }
                    sw.setOnToggleListener(new NeuSwitch.OnToggleListener() {
                        @Override
                        public void onToggled(boolean on) {
                            try { put("guard", on); } catch (Throwable ignored) { }
                            try {
                                android.content.Intent i = new android.content.Intent("caiyu.MTOP_CALL");
                                i.setPackage("com.taobao.idlefish");
                                i.putExtra("api", on ? "__ENGINE_ON__" : "__ENGINE_OFF__");
                                sendBroadcast(i);
                            } catch (Throwable ignored) {
                            }
                            Toast.makeText(MainActivity.this,
                                    on ? "引擎已开启" : "引擎已停止", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }





    /** 借壳模式切换: 0=关(被动捕获) 1=静默(默认) 2=前台 */
    private void bindBorrowModeButton() {
        try {
            final TextView b = (TextView) findViewById(R.id.btnBorrowMode);
            if (b == null) return;
            try {
                ConfigManager c0 = ConfigManager.load();
                int m = 1;
                try {
                    org.json.JSONObject o = new org.json.JSONObject(c0 == null ? "{}" : "{}");
                    m = c0 == null ? 1 : 1;
                } catch (Throwable ignored) {
                }
                android.content.SharedPreferences sp = getSharedPreferences("config", Context.MODE_PRIVATE);
                String raw = sp.getString("config_json", null);
                if (raw != null && raw.length() > 2) {
                    try { m = new org.json.JSONObject(raw).optInt("borrowMode", 1); } catch (Throwable ignored) { }
                }
                final int mode = m;
                b.setText("🔇 借壳模式：" + (mode == 0 ? "关·被动捕获" : mode == 1 ? "静默（推荐）" : "前台"));
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        int nm = (mode + 1) % 3;
                        try {
                            org.json.JSONObject o = currentConfig();
                            o.put("borrowMode", nm);
                            android.content.SharedPreferences sp2 = getSharedPreferences("config", Context.MODE_PRIVATE);
                            sp2.edit().putString("config_json", o.toString()).apply();
                        } catch (Throwable ignored) {
                        }
                        Toast.makeText(MainActivity.this,
                                "借壳模式 -> " + (nm == 0 ? "关(被动捕获)" : nm == 1 ? "静默(推荐)" : "前台"),
                                Toast.LENGTH_SHORT).show();
                        try { bindBorrowModeButton(); } catch (Throwable ignored) { }
                    }
                });
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /** 绑定【打开日志页】按钮(顶部, 比底部 tab 更可靠) */
    private void bindOpenLogButton() {
        try {
            View b = findViewById(R.id.btnOpenLog);
            if (b != null) {
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        // v1.3.9 独立日志页(页内切页在部分机型点击不响应)
                        try {
                            startActivity(new Intent(MainActivity.this, LogActivity.class));
                        } catch (Throwable t) {
                            setIndex(1);
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    /** 绑定【接口能力表】按钮 */
    private void bindApiTableButton() {
        try {
            View b = findViewById(R.id.btnApiTable);
            if (b != null) {
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        Toast.makeText(MainActivity.this, "正在打开接口能力表…", Toast.LENGTH_SHORT).show();
                        showApiTable();
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    /** v1.3.9 接口能力表 + 运行时自学状态 弹窗 */
    private void showApiTable() {
        try {
            final android.app.Dialog dlg = new android.app.Dialog(this);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundColor(0xFFF2E8E0);
            card.setPadding(dp(18), dp(16), dp(18), dp(10));

            TextView title = new TextView(this);
            title.setText("📡 接口能力表 · 自学状态");
            title.setTextSize(15);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(0xFF23201D);
            card.addView(title);

            final TextView body = new TextView(this);
            body.setTextSize(11f);
            body.setTextColor(0xFF57504A);
            body.setPadding(0, dp(10), 0, dp(10));
            body.setText("加载中…");
            card.addView(body);

            TextView close = new TextView(this);
            close.setText("关闭");
            close.setTextSize(14);
            close.setTypeface(Typeface.DEFAULT_BOLD);
            close.setTextColor(0xFF2F4BD0);
            close.setGravity(Gravity.CENTER);
            close.setPadding(0, dp(10), 0, dp(12));
            close.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { dlg.dismiss(); }
            });
            card.addView(close);

            android.widget.ScrollView sv = new android.widget.ScrollView(this);
            sv.addView(card);
            dlg.setContentView(sv);
            dlg.setCanceledOnTouchOutside(true);
            dlg.show();

            new Thread(new Runnable() {
                @Override
                public void run() {
                    final String txt = buildApiTableText();
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            try { body.setText(txt); } catch (Throwable ignored) { }
                        }
                    });
                }
            }, "rh-api-table").start();
        } catch (Throwable t) {
            try {
                Toast.makeText(MainActivity.this, "接口表打开失败: " + t.getClass().getSimpleName()
                        + " " + t.getMessage(), Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) { }
        }
    }

    /** 组装接口能力表文本 */
    private String buildApiTableText() {
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("【已验证接口】(人工验证)\n");
            String[] lines = RhApiTable.dump().split("\n");
            int n = 0;
            for (String l : lines) {
                if (l.trim().isEmpty()) continue;
                sb.append("· ").append(l.trim()).append('\n');
                if (++n >= 40) break;
            }
            sb.append("\n【运行时自动学到】(你在 App 里手动点一次功能即学到)\n");
            String learned = RhApiLearner.dump(this);
            try {
                org.json.JSONObject root = new org.json.JSONObject(learned);
                org.json.JSONObject slots = root.optJSONObject("slots");
                if (slots != null) {
                    java.util.Iterator<String> it = slots.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        org.json.JSONArray arr = slots.optJSONArray(k);
                        if (arr == null) continue;
                        for (int i = 0; i < arr.length(); i++) {
                            org.json.JSONObject o = arr.optJSONObject(i);
                            if (o == null) continue;
                            sb.append("· ").append(o.optString("desc", k))
                                    .append(" → ").append(o.optString("api"))
                                    .append("  ×").append(o.optInt("hits")).append('\n');
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            java.util.List<String> miss = RhApiLearner.missing(this);
            if (!miss.isEmpty()) {
                sb.append("\n【还没学到】去闲鱼/菜鸟里手动点一次对应功能即可自动学到:\n");
                for (String m : miss) sb.append("· ").append(m).append('\n');
            }
        } catch (Throwable t) {
            sb.append("读取失败: ").append(t);
        }
        return sb.toString();
    }


    /** v1.3.9 字体配色模式: 0=高对比深色 1=自动七彩(标题/分组标题循环上色) */
    private void applyFontColorMode() {
        try {
            int mode = 0;
            try {
                org.json.JSONObject o = currentConfig();
                mode = o.optInt("fontColorMode", 0);
            } catch (Throwable ignored) { }
            if (mode != 1) return;
            int[] palette = {0xFF2F4BD0, 0xFF0F8A5F, 0xFFB4690E, 0xFF9B2C8F, 0xFF0B7285, 0xFFC2410C, 0xFF1D4ED8};
            // 标题与分组标题上七彩
            View[] targets = {tvVersion, tvStatus, tvGhVal, tvCoinToday};
            for (int i = 0; i < targets.length; i++) {
                if (targets[i] instanceof TextView) {
                    ((TextView) targets[i]).setTextColor(palette[i % palette.length]);
                }
            }
        } catch (Throwable ignored) {
        }
    }


    /** v1.3.10 抢购代币余额显示(各功能项拥有的抢购代币数量) */
    private void refreshShopToken() {
        try {
            final TextView tv = findViewById(R.id.shopTokenLabel);
            if (tv == null) return;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final String bal = MainActivity.socketCmd("POINT_BALANCE");
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                String b = bal == null ? "" : bal.trim();
                                if (b.length() > 0 && !"ERR".equals(b) && !"0".equals(b)) {
                                    tv.setText("🪙 当前抢购代币余额 " + b);
                                    tv.setVisibility(View.VISIBLE);
                                } else {
                                    tv.setVisibility(View.GONE);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
            }, "rh-shop-token").start();
        } catch (Throwable ignored) {
        }
    }

    /** 绑定【今日代币数据表】按钮(按需渲染, 不再进页就跑 socket) */
    private void bindTokenTableButton() {
        try {
            View tt = findViewById(R.id.btnTokenTable);
            if (tt != null) {
                tt.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        renderTokenTable();
                        try {
                            View box = findViewById(R.id.containerTokenTable);
                            if (box != null) box.requestFocus();
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }


    /** 移植功能开关: 一次点击循环切换三项(去开屏广告 / 显示更多商品 / 响应进化) */
    private void bindPortSwitches() {
        try {
            final TextView tv = findViewById(R.id.tvPortState);
            if (tv == null) return;
            final boolean[] st = readPortFlags();
            paintPortState(tv, st);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    st[0] = !st[0];
                    st[1] = !st[1];
                    st[2] = !st[2];
                    try {
                        org.json.JSONObject o = currentConfig();
                        o.put("portSplashAd", st[0]);
                        o.put("portUiScale", st[1]);
                        o.put("portFeedCols", st[2]);
                        getSharedPreferences("config", Context.MODE_PRIVATE).edit()
                                .putString("config_json", o.toString()).apply();
                        persistSilent(o);
                    } catch (Throwable ignored) {
                    }
                    paintPortState(tv, st);
                    Toast.makeText(MainActivity.this,
                            "移植功能已切换(需重启闲鱼/菜鸟生效)", Toast.LENGTH_SHORT).show();
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private boolean[] readPortFlags() {
        boolean[] r = new boolean[3];
        try {
            org.json.JSONObject o = currentConfig();
            r[0] = o.optBoolean("portSplashAd", false);
            r[1] = o.optBoolean("portUiScale", false);
            r[2] = o.optBoolean("portFeedCols", false);
        } catch (Throwable ignored) {
        }
        return r;
    }

    private void paintPortState(TextView tv, boolean[] st) {
        try {
            tv.setText((st[0] ? "✅" : "🚫") + "去开屏广告   "
                    + (st[1] ? "✅" : "🔍") + "显示更多商品   "
                    + (st[2] ? "✅" : "🧬") + "响应进化   （点击切换）");
        } catch (Throwable ignored) {
        }
    }

    /** 渲染【今日代币数据表】(来源 / 数量 / 所属软件) */
    private void renderTokenTable() {
        try {
            final LinearLayout box = findViewById(R.id.containerTokenTable);
            if (box == null) return;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final java.util.List<RhTokenTable.Row> rows = RhTokenTable.build(MainActivity.this);
                    runUi(new Runnable() {
                        @Override public void run() {
                            try { RhTokenTable.render(box, rows); } catch (Throwable t2) { }
                        }
                    });
                }
            }, "rh-token-table").start();
        } catch (Throwable ignored) {
        }
    }

    private void setTabVisual(int i, boolean on) {
        // v1.3.9 新拟物: 当前项 = 凹陷底 + 蓝色指示灯 + 钴蓝文字; 其它 = 键帽 + 灰
        try {
            int accent = 0xFF2F4BD0;
            int muted = 0xFF6E655E;
            tabIcons[i].setColorFilter(on ? accent : 0xFF9A9089);
            tabLabels[i].setTextColor(on ? accent : muted);
            tabLabels[i].setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
            tabLabels[i].setBackgroundResource(on ? R.drawable.bg_neu_inset : R.drawable.bg_neu_tab);
            // 蓝色指示灯
            int[] lampIds = {R.id.lampTabHome, R.id.lampTabLog, R.id.lampTabAbout};
            int lid = (i >= 0 && i < lampIds.length) ? lampIds[i] : 0;
            if (lid != 0) {
                View lamp = findViewById(lid);
                if (lamp != null) {
                    lamp.setSelected(on);
                    lamp.setAlpha(on ? 1f : 0.3f);
                }
            }
        } catch (Throwable ignored) {
        }
        tabIcons[i].animate().scaleX(on ? 1.1f : 1f).scaleY(on ? 1.1f : 1f)
                .translationY(on ? -dp(1) : 0).setDuration(280).start();
    }

    private void startPulse() {
        ValueAnimator p = ValueAnimator.ofFloat(0f, 1f);
        p.setDuration(1800);
        p.setRepeatCount(ValueAnimator.INFINITE);
        p.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                float t = (float) a.getAnimatedValue();
                pulseHalo.setScaleX(1f + t * 1.6f);
                pulseHalo.setScaleY(1f + t * 1.6f);
                pulseHalo.setAlpha(1f - t);
            }
        });
        p.start();
    }

    /* ============================ 更新检查 ============================ */

    private void checkUpdate() {
        updateCheckFailed = false;
        tvGhSub.setVisibility(View.VISIBLE);
        tvGhSub.setText("检查更新中…");
        tvGhSub.setTextColor(0xFF6E655E);
        UpdateChecker.check(this, new UpdateChecker.Callback() {
            @Override
            public void onResult(boolean hasUpdate, String latest, boolean failed) {
                if (failed) {
                    // 网络失败（如国内直连 api.github.com 不通）：可见可重试，不再静默
                    updateCheckFailed = true;
                    dotNew.setVisibility(View.GONE);
                    dotOk.setVisibility(View.GONE);
                    tvGhSub.setVisibility(View.VISIBLE);
                    tvGhSub.setText("检查失败 · 点按重试");
                    tvGhSub.setTextColor(0xFF6E655E);
                    // 主页 banner 版本号恢复默认
                    tvVersion.setTextColor(0xFFB35F00);
                    tvVersion.setText("v" + UpdateChecker.currentVersion(MainActivity.this) + " · LSPosed");
                } else if (hasUpdate) {
                    dotNew.setVisibility(View.VISIBLE);
                    dotOk.setVisibility(View.GONE);
                    tvGhSub.setVisibility(View.VISIBLE);
                    tvGhSub.setText("发现新版本 · 点击前往下载");
                    tvGhSub.setTextColor(0xFFC76800);
                    tvGhVal.setText("v" + latest + " ›");
                    // 主页 banner 版本号：红色提醒 + 前缀文案
                    tvVersion.setTextColor(0xFFD32F2F);
                    tvVersion.setText("请及时更新插件 v" + latest);
                } else {
                    // 已是最新：绿点 + 「当前为最新版 + 版本号」
                    dotNew.setVisibility(View.GONE);
                    dotOk.setVisibility(View.VISIBLE);
                    tvGhSub.setVisibility(View.VISIBLE);
                    tvGhSub.setText("当前为最新版 v" + UpdateChecker.currentVersion(MainActivity.this));
                    tvGhSub.setTextColor(0xFF0DB85A);
                    // 主页 banner 版本号：绿色
                    tvVersion.setTextColor(0xFF0DB85A);
                    tvVersion.setText("v" + UpdateChecker.currentVersion(MainActivity.this) + " · LSPosed");
                }
            }
        });
    }

    /* ============================ 下载渠道选择弹层 ============================ */

    private void showDownloadPicker() {
        if (linkPicker != null) return;
        final ViewGroup root = (ViewGroup) findViewById(android.R.id.content);

        final FrameLayout mask = new FrameLayout(this);
        mask.setBackgroundColor(0x59000000);
        mask.setClickable(true);
        mask.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dismissPicker(); }
        });

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_glass);
        int pad = dp(16);
        card.setPadding(pad, pad, pad, dp(2));

        TextView title = new TextView(this);
        title.setText("选择下载渠道");
        title.setTextSize(13.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF23201D);
        card.addView(title);

        card.addView(pickRow("GitHub Releases", "国际源 · 需代理环境", RELEASES_URL));
        card.addView(divider());
        card.addView(pickRow("Gitee 发行版", "国内直连 · 推荐", GITEE_RELEASES_URL));
        card.addView(divider());
        card.addView(pickRow("123 网盘", "备用通道 · 提取码 iHLf", PAN_URL));

        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextSize(11.5f);
        cancel.setTextColor(0xFF6E655E);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(10), 0, dp(10));
        cancel.setClickable(true);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dismissPicker(); }
        });
        card.addView(cancel);

        mask.addView(card, new FrameLayout.LayoutParams(
                dp(280), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(mask, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        linkPicker = mask;

        mask.setAlpha(0f);
        card.setTranslationY(dp(18));
        mask.animate().alpha(1f).setDuration(180).start();
        card.animate().translationY(0f).setDuration(180).start();
    }

    /** 弹层选项行：标题 + 副标题 + 点击打开链接后收起 */
    private View pickRow(String title, String sub, final String url) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        row.setForeground(getResources().getDrawable(tv.resourceId));
        int vpad = dp(11);
        row.setPadding(0, vpad, 0, vpad);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(12.5f);
        t.setTextColor(0xFF23201D);
        row.addView(t);

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextSize(10f);
        s.setTextColor(0xFF6E655E);
        s.setPadding(0, dp(2), 0, 0);
        row.addView(s);

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dismissPicker();
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Throwable e) {
                    Toast.makeText(MainActivity.this, "无可用浏览器", Toast.LENGTH_SHORT).show();
                }
            }
        });
        return row;
    }

    private View divider() {
        View d = new View(this);
        d.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        d.setBackgroundColor(0x0F17181C);
        return d;
    }

    private void dismissPicker() {
        if (linkPicker == null) return;
        final View m = linkPicker;
        linkPicker = null;
        m.animate().alpha(0f).setDuration(140).start();
        // 兜底：Activity onStop 时 Choreographer 帧回调冻结，动画 withEndAction 不执行，
        // 必须用 Handler 定时强移，否则 clickable 的遮罩残留会挡住整个界面
        m.postDelayed(new Runnable() {
            @Override public void run() {
                ViewGroup p = (ViewGroup) m.getParent();
                if (p != null) p.removeView(m);
            }
        }, 160);
    }

    @Override
    public void onBackPressed() {
        if (linkPicker != null) {
            dismissPicker();
            return;
        }
        super.onBackPressed();
    }

    /* ============================ 配置读写 ============================ */

    private JSONObject currentConfig() {
        try {
            SharedPreferences sp = getSharedPreferences("config", Context.MODE_PRIVATE);
            JSONObject o = new JSONObject(sp.getString("config_json", ConfigManager.DEFAULT_JSON));
            // 侦察模式已固化为默认（UI 隐藏）：历史配置里的自定义值一律校正回默认
            o.put("scout", true);
            o.put("scoutPattern", "reward|bonus|coin");
            o.put("maxScoutMethods", 400);
            return o;
        } catch (Throwable t) {
            try {
                return new JSONObject(ConfigManager.DEFAULT_JSON);
            } catch (Throwable ignored) {
                return new JSONObject();
            }
        }
    }

    /**
     * v1.3.2 主题与外观（关于页）：
     *  - 主题模式点击循环：跟随时间 → 浅色 → 深色 → 跟随时间（应用 recreate 即时生效）
     *  - 自定义背景颜色：弹 #RRGGBB 输入框；留空恢复默认光斑
     */
    private void setupThemeUi() {
        if (tvThemeMode == null || tvBgColor == null) return;
        String mode = RhTheme.mode(this);
        tvThemeMode.setText(RhTheme.MODE_AUTO.equals(mode) ? "跟随时间 ▾"
                : RhTheme.MODE_LIGHT.equals(mode) ? "浅色 ▾"
                : RhTheme.MODE_BLACK.equals(mode) ? "纯黑高对比 ▾" : "深色 ▾");
        String bg = RhTheme.bgColor(this);
        tvBgColor.setText(bg == null || bg.isEmpty() ? "默认 ›" : bg + " ›");

        tvThemeMode.setOnClickListener(v -> {
            String cur = RhTheme.mode(this);
            String next = RhTheme.MODE_AUTO.equals(cur) ? RhTheme.MODE_LIGHT
                    : RhTheme.MODE_LIGHT.equals(cur) ? RhTheme.MODE_DARK
                    : RhTheme.MODE_DARK.equals(cur) ? RhTheme.MODE_BLACK : RhTheme.MODE_AUTO;
            RhTheme.setMode(this, next);
            recreate(); // 即时切换（浅↔深需重建视图恢复玻璃面）
        });

        tvBgColor.setOnClickListener(v -> showColorPicker());
    }

    /** v1.3.5 色盘：12 常用色网格点击直选 + 自定义 #RRGGBB 输入 + 恢复默认 */
    private void showColorPicker() {
        final String[] palette = {
                "#1B2A4A", "#2D5A3D", "#4A1B2A", "#4A3B1B", "#1B3A4A", "#3A1B4A",
                "#8B4513", "#FF6B35", "#00CED1", "#FF69B4", "#7B68EE", "#000000"
        };
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(40, 30, 40, 10);
        TextView cur = new TextView(this);
        String bg = RhTheme.bgColor(this);
        cur.setText("当前: " + (bg == null || bg.isEmpty() ? "默认光斑" : bg));
        cur.setTextSize(13);
        cur.setPadding(0, 0, 0, 20);
        box.addView(cur);
        android.widget.GridLayout grid = new android.widget.GridLayout(this);
        grid.setColumnCount(6);
        for (final String hex : palette) {
            TextView sw = new TextView(this);
            android.widget.GridLayout.LayoutParams lp = new android.widget.GridLayout.LayoutParams();
            lp.width = 120;
            lp.height = 120;
            lp.setMargins(10, 10, 10, 10);
            sw.setLayoutParams(lp);
            try {
                sw.setBackgroundColor(android.graphics.Color.parseColor(hex));
            } catch (Throwable ignored) {
            }
            sw.setOnClickListener(v2 -> {
                RhTheme.setBgColor(this, hex);
                RhTheme.invalidate();
                recreate();
            });
            grid.addView(sw);
        }
        box.addView(grid);
        final EditText et = new EditText(this);
        et.setHint("自定义 #RRGGBB（留空=只用色盘）");
        et.setSingleLine(true);
        box.addView(et);
        new android.app.AlertDialog.Builder(this)
                .setTitle("🎨 自定义背景颜色")
                .setView(box)
                .setPositiveButton("应用自定义", (d, w) -> {
                    String s = et.getText() == null ? "" : et.getText().toString().trim();
                    if (s.isEmpty()) return;
                    if (!s.matches("#[0-9A-Fa-f]{6}")) {
                        if (s.matches("[0-9A-Fa-f]{6}")) s = "#" + s;
                        else {
                            Toast.makeText(this, "格式不对", Toast.LENGTH_SHORT).show();
                            return;
                        }
                    }
                    RhTheme.setBgColor(this, s);
                    RhTheme.invalidate();
                    recreate();
                })
                .setNeutralButton("恢复默认", (d, w) -> {
                    RhTheme.setBgColor(this, "");
                    RhTheme.invalidate();
                    recreate();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * v1.3.0：旧版三个折叠面板（常用功能 / 强化功能 / 背包功能）的功能已全部并入
     * 首页 RhUiMatrix 功能矩阵，这里把它们的头+体整体隐藏，避免功能重复出现两套入口。
     * 视图仍保留绑定（drawerHead/drawerContent 等），既有折叠动画代码不变、不会 NPE。
     */
    private void hideLegacyPanels() {
        View[][] pairs = {
                {drawerHead, drawerContent},
                {drawerHead2, drawerContent2},
                {drawerHead3, drawerContent3},
        };
        for (View[] pair : pairs) {
            if (pair[0] != null) pair[0].setVisibility(View.GONE);
            if (pair[1] != null) pair[1].setVisibility(View.GONE);
        }
    }

    /** 抽屉展开/收起动画：高度 0↔满 + alpha 同步（展开 260ms 减速 / 收起 200ms 加速）；busy 为所属抽屉的动画互斥标记 */
    private void animateDrawer(final ViewGroup v, final boolean expand, final java.util.concurrent.atomic.AtomicBoolean busy) {
        drawerBusySet(busy, true);
        if (expand) {
            v.setVisibility(View.VISIBLE);
            v.setAlpha(0f);
            // post 等 layout 完成，拿到真实满高
            v.post(new Runnable() {
                @Override
                public void run() {
                    final int full = v.getHeight();
                    if (full == 0) { // 兜底：量不到直接显示
                        v.setAlpha(1f);
                        drawerBusySet(busy, false);
                        return;
                    }
                    ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
                    va.setDuration(260);
                    va.setInterpolator(new android.view.animation.DecelerateInterpolator(1.4f));
                    va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                        @Override
                        public void onAnimationUpdate(ValueAnimator a) {
                            float t = (Float) a.getAnimatedValue();
                            ViewGroup.LayoutParams lp = v.getLayoutParams();
                            lp.height = (int) (full * t);
                            v.setLayoutParams(lp);
                            v.setAlpha(t);
                        }
                    });
                    va.addListener(new android.animation.AnimatorListenerAdapter() {
                        @Override
                        public void onAnimationEnd(android.animation.Animator a) {
                            ViewGroup.LayoutParams lp = v.getLayoutParams();
                            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT; // 归还自适应高
                            v.setLayoutParams(lp);
                            v.setAlpha(1f);
                            drawerBusySet(busy, false);
                        }
                    });
                    va.start();
                }
            });
        } else {
            final int full = v.getHeight();
            ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
            va.setDuration(200);
            va.setInterpolator(new android.view.animation.AccelerateInterpolator(1.2f));
            va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    float t = (Float) a.getAnimatedValue();
                    ViewGroup.LayoutParams lp = v.getLayoutParams();
                    lp.height = (int) (full * (1 - t));
                    v.setLayoutParams(lp);
                    v.setAlpha(1 - t);
                }
            });
            va.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator a) {
                    v.setVisibility(View.GONE);
                    v.setAlpha(1f);
                    ViewGroup.LayoutParams lp = v.getLayoutParams();
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    v.setLayoutParams(lp);
                    drawerBusySet(busy, false);
                }
            });
            va.start();
        }
    }

    private void drawerBusySet(java.util.concurrent.atomic.AtomicBoolean busy, boolean val) {
        busy.set(val);
    }

    /** 自动间隔填写卡：分钟制 0-1440（默认 240），确定即存（自绘圆角卡，风格对齐主界面） */
    /** 主线程执行 */
    private void runUi(Runnable r) {
        runOnUiThread(r);
    }

    /** 🐟 鱼塘任务报告弹窗（等宽字体滚动查看） */
    private void showPondReport(String rep) {
        try {
            final android.app.Dialog dlg = new android.app.Dialog(this);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(dp(24));
            bg.setColor(0xFFFFFFFF);
            card.setBackground(bg);

            TextView title = new TextView(this);
            title.setText("🐟 鱼塘任务报告");
            title.setTextSize(15);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(0xFF23201D);
            title.setPadding(dp(24), dp(22), dp(24), dp(8));
            card.addView(title);

            TextView close = new TextView(this);
            close.setText("关闭");
            close.setTextSize(14);
            close.setTypeface(Typeface.DEFAULT_BOLD);
            close.setTextColor(0xFF0A7AFF);
            close.setGravity(Gravity.CENTER);
            close.setPadding(0, dp(12), 0, dp(14));
            close.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { dlg.dismiss(); }
            });

            android.widget.ScrollView sv = new android.widget.ScrollView(this);
            TextView body = new TextView(this);
            body.setText(rep == null || rep.length() == 0
                    ? "报告尚未生成（闲鱼进程可能未运行，或引擎仍在执行）\n\n稍后重新点击「鱼塘任务」查看。" : rep);
            body.setTextSize(11);
            body.setTypeface(Typeface.MONOSPACE);
            body.setTextColor(0xFF2A2E35);
            body.setPadding(dp(24), dp(4), dp(24), dp(16));
            sv.addView(body);
            LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(420));
            sv.setLayoutParams(svlp);
            card.addView(sv);
            card.addView(close);

            dlg.setContentView(card);
            android.view.Window w = dlg.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                        android.graphics.Color.TRANSPARENT));
                android.view.WindowManager.LayoutParams lp = w.getAttributes();
                lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88f);
                w.setAttributes(lp);
            }
            dlg.show();
        } catch (Throwable t) {
            Toast.makeText(this, "报告展示失败: " + t, Toast.LENGTH_SHORT).show();
        }
    }

    private void askInterval() {
        try {
            JSONObject cfg = currentConfig();
            int cur = cfg.optInt("autoRunIntervalMin", -1);
            if (cur < 0) cur = cfg.optInt("autoRunIntervalHours", 4) * 60;

            final android.app.Dialog dlg = new android.app.Dialog(this);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(dp(24));
            bg.setColor(0xFFFFFFFF);
            card.setBackground(bg);

            TextView title = new TextView(this);
            title.setText("自动间隔（分钟）");
            title.setTextSize(15);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(0xFF23201D);
            title.setPadding(dp(24), dp(22), dp(24), dp(2));
            card.addView(title);

            TextView sub = new TextView(this);
            sub.setText("0 = 打开闲鱼即跑 · 最大 1440（24 小时）");
            sub.setTextSize(10.5f);
            sub.setTextColor(0xFF57504A);
            sub.setPadding(dp(24), 0, dp(24), dp(10));
            card.addView(sub);

            final EditText et = new EditText(this);
            et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            et.setHint("0 - 1440");
            et.setText(String.valueOf(cur));
            et.setSelection(et.getText().length());
            et.setTextSize(15);
            et.setTextColor(0xFF23201D);
            et.setHintTextColor(0xFFB9BEC7);
            et.setBackground(getDrawable(R.drawable.bg_input));
            et.setPadding(dp(14), dp(11), dp(14), dp(11));
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.setMargins(dp(24), 0, dp(24), dp(6));
            et.setLayoutParams(elp);
            card.addView(et);

            // 按钮行
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(6), 0, 0);
            TextView cancel = new TextView(this);
            cancel.setText("取消");
            cancel.setTextSize(14);
            cancel.setTextColor(0xFF57504A);
            cancel.setGravity(Gravity.CENTER);
            cancel.setPadding(0, dp(14), 0, dp(14));
            cancel.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { dlg.dismiss(); }
            });
            TextView ok = new TextView(this);
            ok.setText("确定");
            ok.setTextSize(14);
            ok.setTypeface(Typeface.DEFAULT_BOLD);
            ok.setTextColor(0xFF0A7AFF);
            ok.setGravity(Gravity.CENTER);
            ok.setPadding(0, dp(14), 0, dp(14));
            ok.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        int v2 = Integer.parseInt(et.getText().toString().trim());
                        v2 = Math.min(1440, Math.max(0, v2));
                        put("autoRunIntervalMin", v2);
                        tvStatusMeta.setText("自动间隔 " + v2 + " 分钟 ▾");
                        Toast.makeText(MainActivity.this, "已保存：自动间隔 " + v2 + " 分钟（重启闲鱼生效）", Toast.LENGTH_SHORT).show();
                        dlg.dismiss();
                    } catch (Throwable t) {
                        Toast.makeText(MainActivity.this, "请输入 0-1440 的数字", Toast.LENGTH_SHORT).show();
                    }
                }
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cancel.setLayoutParams(clp);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            ok.setLayoutParams(olp);
            row.addView(cancel);
            View divider = new View(this);
            divider.setBackgroundColor(0x1417181C);
            row.addView(divider, new LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT));
            row.addView(ok);
            card.addView(row);

            dlg.setContentView(card);
            android.view.Window w = dlg.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
                w.setDimAmount(0.35f);
                android.view.WindowManager.LayoutParams lp = w.getAttributes();
                lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.82);
                lp.gravity = Gravity.CENTER;
                w.setAttributes(lp);
            }
            dlg.setCancelable(true);
            dlg.setCanceledOnTouchOutside(true);
            dlg.show();
        } catch (Throwable ignored) {
        }
    }

    private int dp(float v) {
        return (int) (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()) + 0.5f);
    }

    /* ============================ 🎒 背包自动使用 ============================ */

    /** 背包行绑定：初始态回填、开关切换保存并立即执行一轮、输入框失焦保存 */
    private void installBag(JSONObject cfg, final android.widget.EditText et, final LiquidSwitch sw,
                            final String onKey, final String numKey, final String label) {
        int num = cfg.optInt(numKey, 0);
        et.setText(String.valueOf(num)); // 默认显示 0（0=全部用光；>0=保留该数量）
        sw.setOnSilent(cfg.optBoolean(onKey, false));
        sw.setOnToggleListener(new LiquidSwitch.OnToggleListener() {
            @Override public void onToggle(boolean on) {
                put(onKey, on);
                put(numKey, bagNumOf(et));
                if (on) kickRun(label);
            }
        });
        et.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean hasFocus) {
                if (!hasFocus) {
                    int nv = bagNumOf(et);
                    et.setText(String.valueOf(nv)); // 失焦校正显示（-2→-1、1000→999、空→0）
                    put(numKey, nv);
                }
            }
        });
    }

    /** 背包数量框解析：空=0（全部用光）；合法区间 [-1, 999]，越界自动收敛（-2→-1、1000→999）；非法输入按 0 处理 */
    private static int bagNumOf(android.widget.EditText et) {
        try {
            String s = et.getText().toString().trim();
            if (s.isEmpty()) return 0;
            int v;
            try {
                v = Integer.parseInt(s);
            } catch (Throwable neg) {
                return 0; // 纯"-"或残缺输入
            }
            if (v < -1) v = -1;   // 最小 -1（用到 0）
            if (v > 999) v = 999; // 最大 999
            return v;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 背包开关打开后立即执行一轮（socket RUN；闲鱼未运行则提示，下次打开闲鱼自动执行） */
    private void kickRun(final String label) {
        new Thread(new Runnable() {
            @Override public void run() {
                final String resp = socketCmd("RUN");
                runUi(new Runnable() {
                    @Override public void run() {
                        boolean ok = resp != null && resp.contains("OK");
                        Toast.makeText(MainActivity.this,
                                ok ? "🎒 已开始执行，" + label + " 将自动使用"
                                        : "暂未连通闲鱼（打开闲鱼后将自动执行）",
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }, "rh-bag-kick").start();
    }

    /** v1.3.0 兑换助手相关 UI 已移除（功能并入首页功能矩阵）。保留下方列表/弹窗复用方法。 */

    /** 拉列表 → 弹窗选择 → 回填物品输入框。v1.2.2：socket null 时实探连通性区分「闲鱼没跑」与「引擎列表超时」 */
    private void fetchListDialog(final String listCmd, final EditText et, final String itemKey, final String label) {
        Toast.makeText(this, "正在直调候选接口拉取" + label + "…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                final String r = socketCmdLong(listCmd, 90000);
                runUi(new Runnable() {
                    @Override public void run() {
                        if (r == null) {
                            // 区分真实原因：先 PING 探引擎报告服务是否在听
                            boolean pingable = socketCmd("PING") != null;
                            Toast.makeText(MainActivity.this, pingable
                                    ? "拉取失败：引擎在跑但列表接口无响应——可先在闲鱼打开对应商店页让模块捕获真实参数，再拉一次"
                                    : "拉取失败：闲鱼未运行（引擎报告服务不可达）——请先打开闲鱼",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        showItemListDialog(label, r, et, itemKey);
                    }
                });
            }
        }, "rh-list-ui").start();
    }

    /** 商品列表选择弹窗：每行「名称 — 价格币 · id」，点选回填并保存 */
    private void showItemListDialog(String title, String json, final EditText et, final String itemKey) {
        try {
            JSONObject jo = new JSONObject(json);
            if (jo.has("error")) {
                showTextDialog(title, jo.optString("error"));
                return;
            }
            final JSONArray items = jo.optJSONArray("items");
            if (items == null || items.length() == 0) {
                showTextDialog(title, "列表为空（ret=" + jo.optString("ret") + "）\n先在闲鱼打开对应页面，模块学会后才能拉到");
                return;
            }
            final android.app.Dialog dlg = new android.app.Dialog(this);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(dp(24));
            bg.setColor(0xFFFFFFFF);
            card.setBackground(bg);

            TextView t = new TextView(this);
            t.setText(title + "（" + items.length() + " 项，点选）");
            t.setTextSize(14);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setTextColor(0xFF23201D);
            t.setPadding(dp(24), dp(20), dp(24), dp(6));
            card.addView(t);

            android.widget.ScrollView sv = new android.widget.ScrollView(this);
            LinearLayout list = new LinearLayout(this);
            list.setOrientation(LinearLayout.VERTICAL);
            for (int i = 0; i < items.length(); i++) {
                final JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                TextView row = new TextView(this);
                String price = it.has("price") ? " · " + it.optString("price") + "币" : "";
                String stock = it.has("stock") ? " · 库存" + it.optString("stock") : "";
                row.setText("· " + it.optString("name") + price + stock + "\n   id=" + it.optString("id"));
                row.setTextSize(11.5f);
                row.setTextColor(0xFF23201D);
                row.setPadding(dp(22), dp(9), dp(22), dp(9));
                row.setClickable(true);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        et.setText(it.optString("id"));
                        put(itemKey, it.optString("id"));
                        Toast.makeText(MainActivity.this, "已选择: " + it.optString("name"), Toast.LENGTH_SHORT).show();
                        dlg.dismiss();
                    }
                });
                list.addView(row);
            }
            sv.addView(list);
            LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(420));
            sv.setLayoutParams(svlp);
            card.addView(sv);

            TextView close = new TextView(this);
            close.setText("关闭");
            close.setTextSize(14);
            close.setTypeface(Typeface.DEFAULT_BOLD);
            close.setTextColor(0xFF0A7AFF);
            close.setGravity(Gravity.CENTER);
            close.setPadding(0, dp(10), 0, dp(14));
            close.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { dlg.dismiss(); }
            });
            card.addView(close);

            dlg.setContentView(card);
            android.view.Window w = dlg.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
                android.view.WindowManager.LayoutParams lp = w.getAttributes();
                lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88f);
                w.setAttributes(lp);
            }
            dlg.show();
        } catch (Throwable t) {
            Toast.makeText(this, "列表解析失败: " + t, Toast.LENGTH_SHORT).show();
        }
    }

    /** 纯文本弹窗（已学协议 / 兑换记录） */
    private void showTextDialog(String title, String body) {
        try {
            final android.app.Dialog dlg = new android.app.Dialog(this);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(dp(24));
            bg.setColor(0xFFFFFFFF);
            card.setBackground(bg);

            TextView t = new TextView(this);
            t.setText(title);
            t.setTextSize(14);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setTextColor(0xFF23201D);
            t.setPadding(dp(24), dp(20), dp(24), dp(6));
            card.addView(t);

            android.widget.ScrollView sv = new android.widget.ScrollView(this);
            TextView b = new TextView(this);
            b.setText(body == null || body.length() == 0 ? "（空）" : body);
            b.setTextSize(11);
            b.setTypeface(Typeface.MONOSPACE);
            b.setTextColor(0xFF2A2E35);
            b.setPadding(dp(24), dp(4), dp(24), dp(14));
            sv.addView(b);
            LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(420));
            sv.setLayoutParams(svlp);
            card.addView(sv);

            TextView close = new TextView(this);
            close.setText("关闭");
            close.setTextSize(14);
            close.setTypeface(Typeface.DEFAULT_BOLD);
            close.setTextColor(0xFF0A7AFF);
            close.setGravity(Gravity.CENTER);
            close.setPadding(0, dp(10), 0, dp(14));
            close.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { dlg.dismiss(); }
            });
            card.addView(close);

            dlg.setContentView(card);
            android.view.Window w = dlg.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
                android.view.WindowManager.LayoutParams lp = w.getAttributes();
                lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88f);
                w.setAttributes(lp);
            }
            dlg.show();
        } catch (Throwable ignored) {
        }
    }

    private LinearLayout baseRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(dp(13), dp(9), dp(13), dp(6));
        return row;
    }

    private LinearLayout textBlock(String title, String sub) {
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(12.5f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(0xFF23201D);
        left.addView(t);
        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextSize(9.5f);
        s.setTextColor(0xFF6E655E);
        s.setPadding(0, dp(2), 0, 0);
        left.addView(s);
        return left;
    }

    /** v1.3.0 exchButton 已随兑换助手面板一并移除 */

    /** 长超时 socket 指令（拉列表/兑换等同步重操作）。v1.3.2 提升为包级可见：RhUiMatrix 内联列表同样走此通道 */
    static String socketCmdLong(String cmd, long timeoutMs) {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", RhUser.port()), 3000);
            s.setSoTimeout((int) timeoutMs);
            java.io.OutputStream os = s.getOutputStream();
            os.write((cmd + "\n").getBytes("UTF-8"));
            os.flush();
            return readAll(s.getInputStream());
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (s != null) s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void put(String key, Object val) {
        try {
            JSONObject o = currentConfig();
            o.put(key, val);
            // 关键词/上限输入框内容一并带上（若用户改过未失焦也兜底读一次）
            if (etPattern != null && etMax != null) {
                String pat = etPattern.getText().toString().trim();
                o.put("scoutPattern", pat.isEmpty() ? "reward|bonus|coin" : pat);
                try {
                    o.put("maxScoutMethods", Integer.parseInt(etMax.getText().toString().trim()));
                } catch (Throwable ignored) {
                    o.put("maxScoutMethods", 400);
                }
            }
            persistSilent(o);
        } catch (Throwable ignored) {
        }
    }

    private void persistSilent(JSONObject o) {
        SharedPreferences sp = getSharedPreferences("config", Context.MODE_PRIVATE);
        sp.edit().putString("config_json", o.toString()).apply();
        openPrefsPerm();
        syncSdcardConfig(o); // su 双写 /sdcard/RewardHook/config.json（引擎 sdcard 通道优先读，绕开 LSPosed 快照滞后）
        dirty = true;
    }

    /** 异步 su 双写配置到闲鱼外部私有 files/（目标进程必可读；失败静默，仍走 XSharedPreferences 兜底） */
    private void syncSdcardConfig(final JSONObject o) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                int exit = -1;
                try {
                    java.lang.Process p = Runtime.getRuntime().exec(new String[]{
                            "su", "-c", "mkdir -p " + RhUser.hostDir() + ""
                                    + " && cat > " + ConfigManager.overridePath()});
                    java.io.OutputStream os = p.getOutputStream();
                    os.write(o.toString().getBytes("UTF-8"));
                    os.flush();
                    os.close();
                    exit = p.waitFor();
                    java.io.InputStream es = p.getErrorStream();
                    byte[] err = new byte[es.available()];
                    int n = es.read(err);
                    android.util.Log.i("RhSync", "override config written, exit=" + exit
                            + (n > 0 ? " err=" + new String(err, 0, n) : ""));
                    p.destroy();
                } catch (Throwable t) {
                    android.util.Log.e("RhSync", "su write fail", t);
                }
            }
        }, "rh-cfg-sync").start();
    }

    /** 放开文件权限，让 LSPosed 的 XSharedPreferences 能在目标进程读到 */
    private void openPrefsPerm() {
        try {
            File prefsDir = new File(getApplicationInfo().dataDir, "shared_prefs");
            prefsDir.setExecutable(true, false);
            prefsDir.setReadable(true, false);
            File xml = new File(prefsDir, "config.xml");
            xml.setReadable(true, false);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onPause() {
        stopCoinUiLoop(); // 退后台停轮询，零后台开销
        if (dirty) {
            dirty = false;
            Toast.makeText(this, "配置已保存 · 重启闲鱼生效", Toast.LENGTH_SHORT).show();
        }
        super.onPause();
    }

    /* ============================ 报告四通道读取 ============================ */


    /** LOG_SEVEN_CATS: 七个分类的判定与标题 */
    private static int catIndexOf(String kind) {
        if (kind == null) return 3;
        if (kind.equals("forest")) return 0;
        if (kind.equals("other")) return 1;
        if (kind.equals("debug")) return 2;
        if (kind.equals("record")) return 3;
        if (kind.equals("farm")) return 4;
        if (kind.equals("run")) return 5;
        if (kind.equals("err")) return 6;
        return 3;
    }

    private static String catHead(String kind) {
        String[] names = {"🌲 森林日志", "📎 其他日志", "🛠 调试日志", "📒 记录日志",
                "🏡 庄园日志", "▶ 运行日志", "❌ 错误日志"};
        return names[catIndexOf(kind)];
    }

    /** 该行是否属于当前分类 */
    private static boolean catOf(String line, String kind) {
        if (line == null) return false;
        String l = line.trim();
        if (l.length() == 0) return false;
        int idx = catIndexOf(kind);
        if (idx == 6) {
            return l.contains("FAIL") || l.contains("失败") || l.contains("异常")
                    || l.contains("错误") || l.contains("无响应") || l.contains("✗")
                    || l.contains("未完成") || l.contains("超时") || l.contains("跳过")
                    || l.contains("中止") || l.contains("参数不合法");
        }
        if (idx == 2) {
            return l.contains("[mtop-req]") || l.contains("[pair]") || l.contains("[learn]")
                    || l.contains("[direct") || l.contains("[hijack") || l.contains("[pending")
                    || l.contains("[resp-") || l.contains("[setter-") || l.contains("[token]")
                    || l.contains("[oliver-step]") || l.contains("[shared]")
                    || l.contains("elapsed=") || l.contains("[report-server]");
        }
        if (idx == 0) {
            return l.contains("鱼塘") || l.contains("神奇森林") || l.contains("蚂蚁森林")
                    || l.contains("饲料") || l.contains("收集能量") || l.contains("能量")
                    || l.contains("森林") || l.contains("钓鱼") || l.contains("鱼");
        }
        if (idx == 4) return l.contains("庄园");
        if (idx == 5) {
            return l.contains("引擎") || l.contains("自动跑") || l.contains("调度")
                    || l.contains("启动") || l.contains("耗时") || l.contains("小计")
                    || l.contains("补跑");
        }
        if (idx == 3) {
            return l.contains("领取") || l.contains("签到") || l.contains("擦亮")
                    || l.contains("浏览") || l.contains("上报") || l.contains("任务")
                    || l.contains("记录") || l.contains("奖励") || l.contains("经验")
                    || l.contains("代币") || l.contains("积分") || l.contains("获取");
        }
        // 其他: 不属于上面任何明确类的行
        return !(l.contains("FAIL") || l.contains("失败") || l.contains("异常"))
                && !l.contains("[mtop-req]") && !l.contains("[pair]") && !l.contains("[direct")
                && !l.contains("鱼塘") && !l.contains("能量") && !l.contains("领取")
                && !l.contains("签到") && !l.contains("擦亮") && !l.contains("任务")
                && !l.contains("耗时") && !l.contains("引擎");
    }

    /** v1.3.0 日志分类：fish=钓鱼（闲鱼）/ cainiao=收菜（菜鸟） */
    private String logKind = "record";

    private void refreshLog() {
        // v1.3.4 分类头：钓鱼/收菜/抓包严格分流，日志页顶部明确当前分类
        String head;
        head = catHead(logKind) + "\n━━━━━━━━━━━━━━━━━━\n";
        tvReport.setText(head + "加载中…");
        // v1.3.6 定时刷新：立即读一次, 之后每 20 秒自动重读
        try { tvReport.removeCallbacks(logPoller); } catch (Throwable ignored) { }
        logPoller.run();
    }

    /** v1.3.6 日志定时刷新器：每 20 秒自动重读一次(切换分类立即生效) */
    private final Runnable logPoller = new Runnable() {
        @Override
        public void run() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final ReadResult r = tryReadReport(logKind);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            renderReport(r);
                            tvReport.postDelayed(logPoller, 20_000L);
                        }
                    });
                }
            }, "rh-read-report").start();
        }
    };

    /** 渲染一次日志读取结果 */
    private void renderReport(ReadResult r) {
        if (r == null) return;
        if (r.text != null) {
            // LOG_SEVEN_CATS: 按分类过滤(森林/其他/调试/记录/庄园/运行/错误)
            if (!"debug".equals(logKind)) {
                StringBuilder fb2 = new StringBuilder();
                for (String ln : r.text.split("\n")) {
                    if (catOf(ln, logKind)) fb2.append(ln).append('\n');
                }
                r.text = fb2.toString();
            }
            // v1.3.7 严格分流: 收菜页剔除闲鱼行, 钓鱼页剔除菜鸟行
            if (false) {
                StringBuilder cb = new StringBuilder();
                for (String ln : r.text.split("\n")) {
                    if (ln.contains("闲鱼") || ln.contains("idlefish") || ln.contains("mtop.taobao.idle")
                            || ln.contains("鱼塘") || ln.contains("擦亮")) continue;
                    cb.append(ln).append('\n');
                }
                r.text = cb.toString();
            } else if (!"debug".equals(logKind)) {
                StringBuilder fb = new StringBuilder();
                for (String ln : r.text.split("\n")) {
                    if (ln.contains("菜鸟") || ln.contains("cainiao") || ln.contains("裹酱")
                            || ln.contains("stealgj") || ln.contains("mtop.cainiao")) continue;
                    fb.append(ln).append('\n');
                }
                r.text = fb.toString();
            }
            lastReportCache = r.text;
            lastReportVia = r.via;
            lastReportAt = System.currentTimeMillis();
            if (!"debug".equals(logKind)) cacheReportToPrefs(r.text);
            String head = logHead();
            tvReport.setText(head + "· 读取通道: " + r.via + "\n\n" + r.text);
        } else {
            StringBuilder sb = new StringBuilder(r.diag == null ? "" : r.diag);
            if (lastReportCache == null) lastReportCache = readCachedReport();
            if (lastReportCache != null && lastReportCache.length() > 0) {
                String ago = lastReportAt > 0
                        ? Math.max(1, (System.currentTimeMillis() - lastReportAt) / 60000) + " 分钟前"
                        : "更早时候";
                sb.append("\n\n━━ 以下为缓存报告（").append(ago).append("成功读取）━━\n\n").append(lastReportCache);
            }
            tvReport.setText(sb.append(DIAG_FOOT).toString());
        }
    }

    private String logHead() {
        return catHead(logKind) + "\n━━━━━━━━━━━━━━━━━━\n";
    }

    /** 轮询读报告（socket 秒回；v1.3.1 重试 6→3 + 缓存兜底） */
    private void pollReport(final int attempt) {
        if (attempt >= 3) return;
        tvReport.postDelayed(new Runnable() {
            @Override
            public void run() {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final ReadResult r = tryReadReport(logKind);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (r.text != null) {
                                    // v1.3.5 钓鱼页签严格分流：剔除菜鸟相关行
                                    if (!"debug".equals(logKind)) {
                                        StringBuilder fb = new StringBuilder();
                                        for (String ln : r.text.split("\n")) {
                                            if (ln.contains("菜鸟") || ln.contains("cainiao") || ln.contains("裹酱")
                                                    || ln.contains("stealgj") || ln.contains("mtop.cainiao")) continue;
                                            fb.append(ln).append('\n');
                                        }
                                        r.text = fb.toString();
                                    }
                                    lastReportCache = r.text;
                                    lastReportVia = r.via;
                                    lastReportAt = System.currentTimeMillis();
                                    if (!"debug".equals(logKind)) cacheReportToPrefs(r.text);
                                    String head;
                                    head = catHead(logKind) + "\n━━━━━━━━━━━━━━━━━━\n";

                                    tvReport.setText(head + "· 读取通道: " + r.via + "\n\n" + r.text);
                                } else if (attempt >= 1) {
                                    StringBuilder sb = new StringBuilder(r.diag);
                                    // v1.2.1 缓存兜底：最近一次成功读到的报告直接展示，页面不再空白
                                    // v1.3.7 旧缓存只在"最新文件读不到"时兜底(否则会一直显示昨天日志)
                                    if (lastReportCache == null) lastReportCache = readCachedReport();
                                    if (lastReportCache != null && lastReportCache.length() > 0) {
                                        String ago = lastReportAt > 0
                                                ? Math.max(1, (System.currentTimeMillis() - lastReportAt) / 60000) + " 分钟前"
                                                : "更早时候";
                                        sb.append("\n\n━━ 以下为缓存报告（").append(ago)
                                                .append("成功读取）━━\n\n").append(lastReportCache);
                                    }
                                    tvReport.setText(sb.append(DIAG_FOOT).toString());
                                } else {
                                    pollReport(attempt + 1);
                                }
                            }
                        });
                    }
                }, "rh-read-report").start();
            }
        }, attempt == 0 ? 300 : 800);
    }

    /** v1.2.1 报告缓存：成功读取后写入自身 prefs，跨进程生命周期兜底 */
    private void cacheReportToPrefs(String text) {
        try {
            getSharedPreferences("config", Context.MODE_PRIVATE).edit()
                    .putString("last_report", text)
                    .putLong("last_report_at", System.currentTimeMillis())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private String readCachedReport() {
        try {
            return getSharedPreferences("config", Context.MODE_PRIVATE).getString("last_report", null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static final String DIAG_FOOT =
            "\n\n解决步骤：\n"
                    + "1. root 授权：打开 Magisk / APatch → 超级用户 → 允许「咸鱼小猪手」，回本页点「刷新报告」\n"
                    + "2. MIUI 联网放行：安全中心 → 应用管理 → 咸鱼小猪手 → 联网控制 → 允许 WLAN 与数据\n"
                    + "3. 保持闲鱼在后台运行（报告服务随闲鱼进程启动，端口 27715）\n"
                    + "4. 最近一次钓鱼结果也会推送在通知栏";

    /** 四通道读报告结果：text=报告全文 / via=成功通道 / diag=全失败诊断 */
    private static class ReadResult {
        String text;
        String via;
        String diag;
    }

    /**
     * 通道优先级（v1.3.1 提速）：1) 本机 socket（引擎活着 1s 内回，最快）2) 直读文件 3) su root 读。
     * v1.2.1 旧序（直读→socket→su）在沙盒机型上直读必失败白耗一次 IO 才到 socket，体感"日志加载慢"。
     * 广播回传（ACTION_RESULT）作为独立即时通道由 resultReceiver 承担，不在此列。
     * v1.3.0：logKind = "fish"（钓鱼/闲鱼）或 "cainiao"（收菜/菜鸟）——读不同报告文件。
     */
    /** 当天日期键 yyyyMMdd */
    private static String dayKeyOf() {
        try {
            return new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA)
                    .format(new java.util.Date());
        } catch (Throwable t) {
            return "00000000";
        }
    }

    private static ReadResult tryReadReport(String logKind) {
        // v1.3.4 抓包日志：socket 拉引擎内置抓包缓冲（闲鱼主进程 RhPacketCap）
        if ("debug".equals(logKind)) {
            ReadResult r = new ReadResult();
            StringBuilder diag = new StringBuilder("无法读取抓包日志\n\n逐通道诊断：\n");
            String body = socketCmdLong("CAP_LOG 300", 20000L);
            if (body != null && !body.trim().isEmpty()) {
                r.text = body;
                r.via = "socket (127.0.0.1:27715) CAP_LOG";
                return r;
            }
            diag.append("· socket：服务无响应（闲鱼未运行或引擎未加载）\n");
            r.diag = diag.toString();
            return r;
        }
        boolean cainiao = false;
        // v1.3.6 收菜日志读【菜鱼自身私有目录】(收割器以 root 搬运进去, App 一定有权限;
        //         公共目录 /sdcard/Download 是 660 root 组权限, App 读不到)
        String path = cainiao
                ? "/data/data/caiyu.app/files/rh_cainiao_all.txt"
                : "/storage/emulated/0/Android/data/com.taobao.idlefish/cache/rh_tasks_result.txt";
        String label = cainiao ? "收菜日志" : "钓鱼日志";
        ReadResult r = new ReadResult();
        StringBuilder diag = new StringBuilder("无法读取" + label + "\n\n逐通道诊断：\n");
        // ① socket 优先
        if (cainiao) {
            String body = socketCmd("CAINIAO_REPORT");
            if (body != null && !body.trim().isEmpty()) {
                r.text = body;
                r.via = "socket (127.0.0.1:27715)";
                return r;
            }
            diag.append("· socket：服务返回空（收菜日志尚未生成）\n");
            // v1.3.8 当天全量动作日志(优先): 收割器把菜鸟引擎的 rh_log_<date>.txt 搬到菜鱼私有目录
            String dayName = "rh_log_" + dayKeyOf() + ".txt";
            String[] pdl = readViaSu("/data/data/caiyu.app/files/" + dayName);
            if (pdl[0] != null) { r.text = pdl[0]; r.via = "当天日志 " + dayName; return r; }
            String[] pdl2 = readPlain("/storage/emulated/0/Download/" + dayName);
            if (pdl2[0] != null) { r.text = pdl2[0]; r.via = "当天日志 (Download)"; return r; }
            // ② 公共目录(菜鸟进程写的报告, 菜鱼可读)
            String[] pc = readPlain("/storage/emulated/0/Download/rh_cainiao_task.txt");
            if (pc[0] != null) { r.text = pc[0]; r.via = "公共目录 (Download)"; return r; }
            String[] pcs = readViaSu("/data/data/caiyu.app/files/rh_cainiao_all.txt");
            if (pcs[0] != null) { r.text = pcs[0]; r.via = "su 私有目录"; return r; }
            r.diag = diag.toString();
            return r;
        } else {
            // v1.3.8 当天全量动作日志(优先): 引擎 cache/rh_log_<yyyyMMdd>.txt
            String dayName = "rh_log_" + dayKeyOf() + ".txt";
            String[] d0 = readPlain("/storage/emulated/0/Android/data/com.taobao.idlefish/cache/" + dayName);
            if (d0[0] != null) { r.text = d0[0]; r.via = "当天日志 " + dayName; return r; }
            String[] d1 = readViaSu("/data/data/caiyu.app/files/" + dayName);
            if (d1[0] != null) { r.text = d1[0]; r.via = "当天日志(私有目录)"; return r; }
            String[] p = readViaSocket();
            if (p[0] != null) { r.text = p[0]; r.via = "socket (127.0.0.1:27715)"; return r; }
            diag.append("· socket：").append(p[1]).append('\n');
        }
        // ② 直读文件
        String[] p2 = readPlain(path);
        if (p2[0] != null) { r.text = p2[0]; r.via = "直读文件"; return r; }
        diag.append("· 直读：").append(p2[1]).append('\n');
        // ③ su root
        p2 = readViaSu(path);
        if (p2[0] != null) { r.text = p2[0]; r.via = "su (root)"; return r; }
        diag.append("· su (root)：").append(p2[1]).append('\n');
        r.diag = diag.toString();
        return r;
    }

    /** v1.3.14 分身判定: 连指定端口的引擎(27715+uid)并 PING, 成功说明该用户空间已挂载模块 */
    static boolean socketPing(int port) {
        try {
            String r = socketCmdOn(port, "PING");
            return r != null && r.contains("PONG");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 指定端口的指令通道 */
    static String socketCmdOn(int port, String cmd) {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 1500);
            s.setSoTimeout(4000);
            java.io.OutputStream os = s.getOutputStream();
            os.write((cmd + "\n").getBytes("UTF-8"));
            os.flush();
            return readAll(s.getInputStream());
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (s != null) s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 向报告服务发指令（RUN / REPORT），返回响应全文，失败返回 null。v1.3.1：超时 5000/8000→1500/4000 提速 */
    static String socketCmd(String cmd) {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", RhUser.port()), 1500);
            s.setSoTimeout(4000);
            java.io.OutputStream os = s.getOutputStream();
            os.write((cmd + "\n").getBytes("UTF-8"));
            os.flush();
            return readAll(s.getInputStream());
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (s != null) s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 本机 socket 通道：连闲鱼主进程的报告服务（127.0.0.1:27715，无任何权限依赖）。返回 {内容, 失败原因}。v1.3.1 超时收窄 */
    private static String[] readViaSocket() {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", RhUser.port()), 1500);
            s.setSoTimeout(4000);
            java.io.OutputStream os = s.getOutputStream();
            os.write("REPORT\n".getBytes("UTF-8"));
            os.flush();
            String body = readAll(s.getInputStream());
            return body.length() > 0 ? new String[]{body, null}
                    : new String[]{null, "服务返回空（钓鱼报告尚未生成）"};
        } catch (java.net.SocketTimeoutException e) {
            return new String[]{null, "连接超时（闲鱼进程可能被杀，或 MIUI 联网管控拦截了本机回环）"};
        } catch (java.net.ConnectException e) {
            return new String[]{null, "连接被拒（端口未监听，闲鱼未启动或引擎未加载）"};
        } catch (Throwable t) {
            return new String[]{null, "失败: " + t.getClass().getSimpleName()};
        } finally {
            try {
                if (s != null) s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String[] readPlain(String path) {
        try {
            File f = new File(path);
            if (!f.exists()) return new String[]{null, "文件不存在（先在闲鱼里跑一轮任务）"};
            if (!f.canRead()) return new String[]{null, "无读取权限（Android 11+ 沙盒隔离，正常现象，走后续通道）"};
            String t = readAll(new java.io.FileInputStream(f));
            return t.length() > 0 ? new String[]{t, null} : new String[]{null, "文件为空"};
        } catch (Throwable t) {
            return new String[]{null, "读取异常: " + t.getClass().getSimpleName()};
        }
    }

    /** root 通道：su 读沙盒内报告。授权弹窗首次出现需用户确认，waitFor 放宽到 10s。返回 {内容, 失败原因} */
    private static String[] readViaSu(String path) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "cat " + path});
            boolean done = p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                p.destroy();
                return new String[]{null, "等待授权超时（root 管理器弹窗未确认——打开 Magisk / APatch → 超级用户 → 允许咸鱼小猪手）"};
            }
            String out = readAll(p.getInputStream());
            String err = readAll(p.getErrorStream());
            if (out.length() > 0) return new String[]{out, null};
            int code;
            try {
                code = p.exitValue();
            } catch (Throwable t) {
                code = -1;
            }
            if (code != 0) {
                String e = err == null ? "" : err.trim();
                if (e.contains("No such file")) {
                    return new String[]{null, "命令失败：报告文件不存在（先在闲鱼里跑一轮任务）"};
                }
                if (e.contains("not in sudoers") || e.contains("denied") || e.contains("denied by")) {
                    return new String[]{null, "授权被拒 (exit " + code + "): " + e};
                }
                return new String[]{null, "执行失败 (exit " + code + (e.length() > 0 ? ": " + e : "") + ")"};
            }
            return new String[]{null, err != null && err.length() > 0 ? "失败: " + err.trim() : "无输出（报告文件不存在？）"};
        } catch (java.io.IOException e) {
            return new String[]{null, "su 不存在（设备未 root，或 root 管理器未提供 su）"};
        } catch (Throwable t) {
            try {
                if (p != null) p.destroy();
            } catch (Throwable ignored) {
            }
            return new String[]{null, "失败: " + t.getClass().getSimpleName()};
        }
    }

    /** 流读取公共方法：按行读到 EOF */
    private static String readAll(java.io.InputStream is) throws java.io.IOException {
        java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(is));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line).append('\n');
        br.close();
        return sb.toString();
    }

    /** root 可用性检测：su -c id 输出含 uid=0 即已授权（未授权被拒 / 无 su 二进制 / 超时均判否） */
    private static boolean hasRootAccess() {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id"});
            boolean done = p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                p.destroy();
                return false;
            }
            String out = readAll(p.getInputStream());
            return out.contains("uid=0");
        } catch (Throwable t) {
            try {
                if (p != null) p.destroy();
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(resultReceiver);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /* ==================== v1.3.0 功能矩阵静态对话框 ==================== */

    /** 文本报告对话框（功能矩阵后台任务结果展示；任意线程调用，内部切 UI） */
    static void showTextDialog(final Activity act, final String title, final String text) {
        if (act == null || act.isFinishing()) return;
        act.runOnUiThread(() -> {
            try {
                final android.app.Dialog dlg = new android.app.Dialog(act);
                LinearLayout card = new LinearLayout(act);
                card.setOrientation(LinearLayout.VERTICAL);
                android.graphics.drawable.GradientDrawable bg =
                        new android.graphics.drawable.GradientDrawable();
                bg.setCornerRadius(dp24(act));
                bg.setColor(0xFFFFFFFF);
                card.setBackground(bg);

                TextView tv = new TextView(act);
                tv.setText(title);
                tv.setTextSize(15);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
                tv.setTextColor(0xFF23201D);
                tv.setPadding(dp24(act), dp20(act), dp24(act), dp2(act));
                card.addView(tv);

                android.widget.ScrollView sv = new android.widget.ScrollView(act);
                TextView body = new TextView(act);
                body.setText(text == null || text.trim().isEmpty()
                        ? "无返回（接口未通或任务为空）" : text);
                body.setTextSize(10.5f);
                body.setTypeface(Typeface.MONOSPACE);
                body.setTextColor(0xFF2A2E35);
                body.setPadding(dp24(act), dp4(act), dp24(act), dp16(act));
                sv.addView(body);
                LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp420(act));
                sv.setLayoutParams(svlp);
                card.addView(sv);

                TextView close = new TextView(act);
                close.setText("关闭");
                close.setGravity(Gravity.CENTER);
                close.setTextSize(13);
                close.setTypeface(Typeface.DEFAULT_BOLD);
                close.setTextColor(0xFFB35F00);
                close.setBackground(getRoundRipple(act));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp44(act));
                clp.setMargins(dp24(act), 0, dp24(act), dp16(act));
                close.setLayoutParams(clp);
                close.setOnClickListener(v -> dlg.dismiss());
                card.addView(close);

                dlg.setContentView(card);
                android.view.Window w = dlg.getWindow();
                if (w != null) {
                    w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                            android.graphics.Color.TRANSPARENT));
                    android.view.WindowManager.LayoutParams lp = w.getAttributes();
                    lp.width = (int) (act.getResources().getDisplayMetrics().widthPixels * 0.88f);
                    w.setAttributes(lp);
                }
                dlg.show();
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * 多选抢购对话框（v1.3.0）：
     * listJson = {items:[{id,name,price,stock,openTime,...}]}，checkbox 多选 →
     * 「立即抢购」串行连发 / 「到点抢购」走 RhGrab 多线程（北京时间对齐）。
     */
    static void showGrabDialog(final Activity act, final String label, final String listJson) {
        if (act == null || act.isFinishing()) return;
        act.runOnUiThread(() -> {
            try {
                final List<JSONObject> items = new ArrayList<>();
                String rawBody = listJson == null ? "{}" : listJson;
                try {
                    JSONObject j = new JSONObject(rawBody);
                    JSONArray arr = j.optJSONArray("items");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject it = arr.optJSONObject(i);
                            if (it != null) items.add(it);
                        }
                    }
                } catch (Throwable ignored) {
                }
                // v1.3.1 空列表兜底：解析失败/接口报错也进入可勾选界面（用户要求：没库存也显示列表供勾选）
                final boolean parseFail = items.isEmpty()
                        && !(listJson != null && listJson.trim().startsWith("{")
                             && listJson.contains("\"items\""));
                final android.app.Dialog dlg = new android.app.Dialog(act);
                LinearLayout card = new LinearLayout(act);
                card.setOrientation(LinearLayout.VERTICAL);
                android.graphics.drawable.GradientDrawable bg =
                        new android.graphics.drawable.GradientDrawable();
                bg.setCornerRadius(dp24(act));
                bg.setColor(0xFFFFFFFF);
                card.setBackground(bg);

                TextView tv = new TextView(act);
                tv.setText(label + "（可多选）");
                tv.setTextSize(15);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
                tv.setTextColor(0xFF23201D);
                tv.setPadding(dp24(act), dp20(act), dp24(act), dp2(act));
                card.addView(tv);

                // v1.3.1 实时代数条（勋章/碎片/金豆/裹酱；按 label 路由对应 count 方法）
                if (items.size() > 0 || label != null) {
                    final String cntStr = liveCountOf(label);
                    if (cntStr != null) {
                        TextView cnt = new TextView(act);
                        cnt.setText(cntStr);
                        cnt.setTextSize(11);
                        cnt.setTypeface(Typeface.DEFAULT_BOLD);
                        cnt.setTextColor(0xFF3B7CFF);
                        cnt.setPadding(dp24(act), dp2(act), dp24(act), dp6(act));
                        card.addView(cnt);
                    }
                }

                if (items.isEmpty()) {
                    TextView empty = new TextView(act);
                    empty.setText(parseFail
                            ? "列表暂未获取到（候选接口无响应）\n可在下方输入商品 ID 到点抢购，或稍后点列表重试"
                            : "当前场次暂无在售/有库存商品（开放时段会自动出列表）\n可先输入商品 ID 预约到点抢购");
                    empty.setTextSize(11);
                    empty.setTextColor(0xFF6E655E);
                    empty.setPadding(dp24(act), dp8(act), dp24(act), dp4(act));
                    card.addView(empty);
                }

                // 勾选列表
                android.widget.ScrollView sv = new android.widget.ScrollView(act);
                LinearLayout list = new LinearLayout(act);
                list.setOrientation(LinearLayout.VERTICAL);
                list.setPadding(dp16(act), dp4(act), dp16(act), dp4(act));
                final List<android.widget.CheckBox> boxes = new ArrayList<>();
                for (int i = 0; i < items.size(); i++) {
                    JSONObject it = items.get(i);
                    android.widget.CheckBox cb = new android.widget.CheckBox(act);
                    String nm = it.optString("name", it.optString("id", ""));
                    String pr = it.optString("price", "");
                    String pt = it.optString("priceText", "");
                    String ot = it.optString("openTime", "");
                    StringBuilder sb = new StringBuilder(nm);
                    if (!pr.isEmpty()) sb.append(" · ").append(pr);
                    if (!pt.isEmpty()) sb.append(' ').append(pt);
                    if (!ot.isEmpty()) sb.append(" · ").append(ot);
                    cb.setText(sb.toString());
                    cb.setTextSize(11);
                    cb.setTextColor(0xFF2A2E35);
                    cb.setTag(it.optString("id", ""));
                    list.addView(cb);
                    boxes.add(cb);
                }
                sv.addView(list);
                LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp360(act));
                sv.setLayoutParams(svlp);
                card.addView(sv);

                // v1.3.1 手动商品 ID 输入（上新自动抢购：列表未出时可先预约 ID 到点抢）
                LinearLayout idRow = new LinearLayout(act);
                idRow.setOrientation(LinearLayout.HORIZONTAL);
                idRow.setGravity(Gravity.CENTER_VERTICAL);
                idRow.setPadding(dp16(act), dp4(act), dp16(act), 0);
                final android.widget.EditText etId = new android.widget.EditText(act);
                etId.setHint("或输入商品ID（上新预约）");
                etId.setTextSize(11);
                etId.setSingleLine(true);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                etId.setLayoutParams(ilp);
                idRow.addView(etId);
                card.addView(idRow);

                // 按钮行
                LinearLayout btns = new LinearLayout(act);
                btns.setOrientation(LinearLayout.HORIZONTAL);
                btns.setPadding(dp16(act), dp4(act), dp16(act), dp16(act));

                final TextView btnNow = new TextView(act);
                btnNow.setText("立即抢购");
                btnNow.setGravity(Gravity.CENTER);
                btnNow.setTextSize(13);
                btnNow.setTypeface(Typeface.DEFAULT_BOLD);
                btnNow.setTextColor(0xFF3A2400);
                btnNow.setBackground(act.getDrawable(R.drawable.bg_btn_run));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                        dp44(act), 1f);
                blp.setMarginEnd(dp6(act));
                btnNow.setLayoutParams(blp);
                btnNow.setOnClickListener(v -> {
                    List<String> ids = checkedIds(boxes);
                    if (ids.isEmpty()) {
                        String manual = etId.getText() == null ? "" : etId.getText().toString().trim();
                        if (manual.isEmpty()) {
                            Toast.makeText(act, "先勾选商品或输入商品ID", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        ids.add(manual.replaceAll("[^0-9A-Za-z_-]", ""));
                    }
                    dlg.dismiss();
                    doGrab(act, label, items, ids, true);
                });

                final TextView btnTimed = new TextView(act);
                btnTimed.setText("到点抢购");
                btnTimed.setGravity(Gravity.CENTER);
                btnTimed.setTextSize(13);
                btnTimed.setTypeface(Typeface.DEFAULT_BOLD);
                btnTimed.setTextColor(0xFFB35F00);
                btnTimed.setBackground(getRoundRipple(act));
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                        dp44(act), 1f);
                tlp.setMarginStart(dp6(act));
                btnTimed.setLayoutParams(tlp);
                btnTimed.setOnClickListener(v -> {
                    List<String> ids = checkedIds(boxes);
                    if (ids.isEmpty()) {
                        String manual = etId.getText() == null ? "" : etId.getText().toString().trim();
                        if (manual.isEmpty()) {
                            Toast.makeText(act, "先勾选商品或输入商品ID", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        ids.add(manual.replaceAll("[^0-9A-Za-z_-]", ""));
                    }
                    dlg.dismiss();
                    doGrab(act, label, items, ids, false);
                });

                btns.addView(btnNow);
                btns.addView(btnTimed);
                card.addView(btns);

                dlg.setContentView(card);
                android.view.Window w = dlg.getWindow();
                if (w != null) {
                    w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                            android.graphics.Color.TRANSPARENT));
                    android.view.WindowManager.LayoutParams lp = w.getAttributes();
                    lp.width = (int) (act.getResources().getDisplayMetrics().widthPixels * 0.88f);
                    w.setAttributes(lp);
                }
                dlg.show();
            } catch (Throwable t) {
                Toast.makeText(act, "列表展示失败: " + t, Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** 执行抢购：now=true 立即连发；now=false 到点多线程（RhGrab）。
     *  v1.3.0：按 label 路由到各模块自己的 grab（勋章/包裹/金豆），未匹配的走闲鱼币抢兑通用链 */
    static void doGrab(final Activity act, final String label,
                       final List<JSONObject> items, final List<String> ids, boolean now) {
        doGrab(act, label, items, ids, now, 0L);
    }

    /**
     * v1.3.2 带自定义开抢时刻的抢购入口。
     * @param atMs 自定义北京时间 epoch ms；0=按商品自带 openTime（到点抢）/-1 无效占位
     */
    static void doGrab(final Activity act, final String label,
                       final List<JSONObject> items, final List<String> ids, boolean now, long atMs) {
        new Thread(() -> {
            Context ctx = FishMtopHook.appCtx;
            if (ctx == null) {
                act.runOnUiThread(() -> Toast.makeText(act,
                        "闲鱼未运行，先打开闲鱼", Toast.LENGTH_LONG).show());
                return;
            }
            String result;
            String kind = null;
            if (label.contains("勋章")) kind = "medal";
            else if (label.contains("包裹星球")) kind = "parcel";
            else if (label.contains("金豆")) kind = "redpacket";
            else if (label.contains("夺宝")) kind = "lottery";

            if ("lottery".equals(kind)) {
                // v1.3.1 积分夺宝多选投注（进程内引擎；闲鱼未运行提示先启动）
                if (ctx == null) {
                    showTextDialog(act, label + " 投注结果", "闲鱼未运行，先打开闲鱼");
                    return;
                }
                final boolean nowF = now;
                result = RhCainiao.lotteryGrab(ctx, ids, nowF);
            } else if (kind != null) {
                // 模块自有 grab（内部已含多线程/到点逻辑；传入勾选 id）
                // v1.3.2 atMs>0 时设置一次性开抢时刻覆盖，模块 grab/grabFallback 内 parseOpenTime 全部生效
                if (atMs > 0) RhGrab.setOverrideAt(atMs);
                result = moduleGrab(ctx, kind, label, ids, now);
            } else {
                List<JSONObject> picked = new ArrayList<>();
                for (JSONObject it : items) {
                    if (!ids.contains(it.optString("id", ""))) continue;
                    JSONObject o = new JSONObject();
                    try {
                        o.put("id", it.optString("id", ""));
                        o.put("name", it.optString("name", o.optString("id")));
                        o.put("openTime", it.optString("openTime",
                                it.optString("startTime", it.optString("beginTime", ""))));
                    } catch (Throwable ignored) {
                    }
                    picked.add(o);
                }
                String[] cands = new String[]{
                        "mtop.taobao.idle.point.pointbank.shoppingmall.upload",
                        "mtop.taobao.idle.coin.exchange",
                };
                if (now) {
                    int ok = 0;
                    StringBuilder sb = new StringBuilder();
                    for (JSONObject o : picked) {
                        String r = RhExchange.exchangeNow(RhProtoBook.TAG_COIN_EXCHANGE, cands,
                                o.optString("id"), "抢购");
                        if (r != null && r.contains("SUCCESS")) ok++;
                        sb.append(o.optString("name")).append(" → ").append(r).append('\n');
                    }
                    result = "立即抢购完成：" + ok + "/" + picked.size() + "\n" + sb;
                } else {
                    // v1.3.2 atMs>0 = 用户自定义开抢时刻，覆盖商品自带 openTime
                    RhGrab.GrabResult gr = RhGrab.grabBatchAt(RhProtoBook.TAG_COIN_EXCHANGE, cands,
                            picked, RhGrab.DEFAULT_THREADS, atMs);
                    result = (atMs > 0 ? "自定义定时抢购 " : "到点抢购 ") + gr.summary() + "\n"
                            + String.join("\n", gr.detail);
                }
            }
            showTextDialog(act, label + " 抢购结果", result);
        }, "rh-doGrab").start();
    }

    /** 模块自有抢购（勋章/包裹星球/金豆）——反射调各自 grab 签名，传入勾选 id */
    private static String moduleGrab(Context ctx, String kind, String label, List<String> ids, boolean now) {
        try {
            if ("medal".equals(kind)) {
                Class<?> c = Class.forName("caiyu.RhMedal");
                Object v = c.getMethod("grab", Context.class, List.class)
                        .invoke(null, ctx, ids);
                return v == null ? "无返回" : String.valueOf(v);
            }
            if ("parcel".equals(kind)) {
                Class<?> c = Class.forName("caiyu.RhParcel");
                Object v = c.getMethod("grab", Context.class, String.class, List.class)
                        .invoke(null, ctx, "normal", ids);
                return v == null ? "无返回" : String.valueOf(v);
            }
            if ("redpacket".equals(kind)) {
                Class<?> c = Class.forName("caiyu.RhRedPacket");
                Object v = c.getMethod("grab", Context.class, String.class, List.class)
                        .invoke(null, ctx, "redpacket", ids);
                return v == null ? "无返回" : String.valueOf(v);
            }
        } catch (Throwable t) {
            return "模块抢购调用失败: " + t;
        }
        return "未知模块";
    }

    static List<String> checkedIds(List<android.widget.CheckBox> boxes) {
        List<String> ids = new ArrayList<>();
        for (android.widget.CheckBox cb : boxes) {
            if (cb.isChecked() && cb.getTag() != null) ids.add(String.valueOf(cb.getTag()));
        }
        return ids;
    }

    /** v1.3.1 对话框顶部实时代数（按 label 路由；无对应返回 null 不显示） */
    static String liveCountOf(String label) {
        if (label == null) return null;
        try {
            Context ctx = FishMtopHook.appCtx;
            if (label.contains("勋章")) {
                return ctx == null ? null : "当前勋章：" + callStaticText("RhMedal", "medalCount", ctx);
            }
            if (label.contains("包裹星球")) {
                return ctx == null ? null : "当前碎片：" + callStaticText("RhParcel", "fragmentCount", ctx);
            }
            if (label.contains("金豆")) {
                return ctx == null ? null : "当前金豆：" + callStaticText("RhRedPacket", "beanCount", ctx);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 反射调静态方法(Context)->String；失败返回 "?" */
    private static String callStaticText(String cls, String method, Context ctx) {
        try {
            Class<?> c = Class.forName("caiyu." + cls);
            Object v = c.getMethod(method, Context.class).invoke(null, ctx);
            return v == null ? "?" : String.valueOf(v);
        } catch (Throwable t) {
            return "?";
        }
    }

    private static android.graphics.drawable.Drawable getRoundRipple(Activity act) {
        return act.getDrawable(R.drawable.ripple_round);
    }

    private static int dp24(Context c) { return (int) (24 * c.getResources().getDisplayMetrics().density); }
    private static int dp20(Context c) { return (int) (20 * c.getResources().getDisplayMetrics().density); }
    private static int dp16(Context c) { return (int) (16 * c.getResources().getDisplayMetrics().density); }
    private static int dp6(Context c) { return (int) (6 * c.getResources().getDisplayMetrics().density); }
    private static int dp4(Context c) { return (int) (4 * c.getResources().getDisplayMetrics().density); }
    private static int dp8(Context c) { return (int) (8 * c.getResources().getDisplayMetrics().density); }
    private static int dp2(Context c) { return (int) (2 * c.getResources().getDisplayMetrics().density); }
    private static int dp44(Context c) { return (int) (44 * c.getResources().getDisplayMetrics().density); }
    private static int dp360(Context c) { return (int) (360 * c.getResources().getDisplayMetrics().density); }
    private static int dp420(Context c) { return (int) (420 * c.getResources().getDisplayMetrics().density); }


    // ===== v1.3.7 任务计划/能力表 UI 辅助 =====
    /** 执行一个任务计划(引擎进程内逐步执行, 完成后弹窗) */
    private void runPlan(final String key, final String title) {
        Toast.makeText(this, "已触发" + title + "…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String r = socketCmd("PLAN_RUN " + key);
                runUi(new Runnable() {
                    @Override public void run() {
                        showTextDialog(MainActivity.this, title,
                                r == null || r.length() == 0 ? "执行失败（引擎进程未运行？）" : r);
                    }
                });
            }
        }, "rh-plan-ui-" + key).start();
    }





    /** 标记当前菜单项(其它项复位) */
    private void markNeuTab(int tabId, int lampId) {
        try {
            int[][] all = {{R.id.tvTabHome, R.id.lampTabHome},
                    {R.id.tvTabLog, R.id.lampTabLog},
                    {R.id.tvTabAbout, R.id.lampTabAbout}};
            for (int[] p : all) {
                View t = findViewById(p[0]);
                View l = findViewById(p[1]);
                boolean cur = (p[0] == tabId);
                if (t != null) {
                    t.setSelected(cur);
                    t.setBackgroundResource(cur ? R.drawable.bg_neu_inset : R.drawable.bg_neu_tab);
                }
                if (l != null) {
                    l.setSelected(cur);
                    l.setAlpha(cur ? 1f : 0.3f);
                }
            }
        } catch (Throwable ignored) {
        }
    }


}
