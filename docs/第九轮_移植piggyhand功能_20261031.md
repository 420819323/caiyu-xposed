# 第九轮 · 自 piggyhand-fish v1.1.10 功能移植（2026-11-02 21:05）

> 严格区分「已验证事实」与「待复验」。

## 一、源码获取
- 仓库 `Lotuszn/piggyhand-fish`，tag `v1.1.10` → commit `618fdec174`
- 环境无 `git`，改用 GitHub API 拉取 → **60 个源码文件**已落到 `ph_src/`（源文件为 **GBK** 编码，移植时统一转 UTF-8）
- 该仓库即本模块前身，比对结果：**我的模块已有 51 个类，对方独有 5 个**

## 二、逐项对照你列的功能

| 你要的功能 | 对方实现 | 我的模块状态 | 本轮动作 |
|---|---|---|---|
| **功能自动钓鱼** | `FishTaskAuto` + `RhFishFloat`（悬浮工具钮） | ✅ 已有（且更强：多分组/定时/兑换） | 保留 |
| **mtop 直调** | `ApiDirect` | ✅ 已有（更大：协议栈名/账本模板/参数学习） | 保留并增强 |
| **响应进化** | `RhFeedCols`（feed 列/响应改写） | ❌ 缺 | ✅ **已移植**（开关 `portFeedCols`） |
| **每日擦亮** | `FishTaskAuto` 内 `item.polish` | ✅ 已有（实测 `擦亮 -> SUCCESS`） | 保留 |
| **TOAST 提示** | `FishTaskAuto`/`MainActivity` | ✅ 已有 | 保留 |
| **鱼塘任务** | `RhPondTask` | ✅ 已有 | 保留 |
| **会员任务** | `FishTaskAuto` 内 `membersign.in` | ✅ 已有（当前该接口仍超时，需手动点一次让参数学习器采到） | 保留 |
| **去除开屏广告** | `RhSplashAd`（拦 `SplashAdController.requestAndShow` / `SplashAdShower.show*`，并补调 `runActionsAfterSplashAd`） | ❌ 缺 | ✅ **已移植**（开关 `portSplashAd`） |
| **无水印下载** | `RhMediaDownloader` + `RhFishMedia` | ✅ 已有 | 保留 |
| — | `RhUiScale`（按屏幕压缩显示密度，显示更多商品） | ❌ 缺 | ✅ **已移植**（开关 `portUiScale`） |
| — | `RhOlivertask`（橄榄任务体系） | ❌ 缺 | ✅ 已移植源码，**默认不启用**（对方 v1.1.10 同样未调用它，避免与 `FishTaskAuto` 重复领奖） |
| — | `RhReport`（带时间戳报告拼接器） | ✅ 等价实现（`RhFileLog.stampLines`） | 已移植备用 |

## 三、移植做法与安全阀
1. 复制源文件 → 改包名 `com.piggyhand.fish` → `caiyu.app` → 转 UTF-8
2. 依赖检查：4 个类**零缺失依赖**；`RhOlivertask` 缺 `RhReport` → 一并移植
3. `ConfigManager` 补齐对方字段：`feedColsOn` / `feedCols` / `oliverTask` / `noSplashAd` / `uiScaleOn` / `uiScalePercent`
4. **`MainHook` 注册改为开关控制、默认关闭**（`portSplashAd` / `portUiScale` / `portFeedCols`）
   - 原因：移植后一次真机验证时**闲鱼进程起不来**，而当时**设备同时掉线**（`device not found`），无法断定是移植导致 —— 因此先用开关兜住，**保证现有稳定链路零影响**，等设备恢复后再逐个打开定位。

## 四、本轮新增/改动清单
| 文件 | 说明 |
|---|---|
| `RhSplashAd.java`（新，5.5KB） | 去开屏广告：拦 5 个 Controller 入口 + 5 个 Shower 展示方法 + `runActionsAfterSplashAd` 补偿调用；含 60s 热生效刷新逻辑 |
| `RhUiScale.java`（新，5.2KB） | 压缩闲鱼 `Resources` 显示密度（40~100%），原生 View 与 Flutter 引擎同时生效 |
| `RhFeedCols.java`（新，21.8KB） | feed 列数改写 / 响应进化 |
| `RhOlivertask.java`（新，24.3KB） | 橄榄任务体系（默认不启用） |
| `RhReport.java`（新，1.6KB） | 带时间戳报告拼接器 |
| `ConfigManager.java` | 补 9 个字段（6 个对方字段 + 3 个移植开关） |
| `MainHook.java` | 注册 3 个移植 hook（开关控制，默认关） |
| `fetch_piggyhand.py` / `port_piggyhand.py` / `port_register.py` | 拉取/移植/注册脚本（可复现） |

## 五、当前状态（事实）
- 编译：**class 317 / APK 1.39MB**；GitHub 已发版（提交 `dc6425d45a6a`，108 blob，0 失败）
- 交付包内含**对方 v1.1.10 完整源码副本**（`05_参考源码_piggyhand-fish_v1.1.10`）备查
- **真机 b9468f27 再次掉线** → 移植类的实机效果**尚未验证**

## 六、下一步（按优先级）
1. 设备恢复 → 先确认闲鱼能正常启动（证明移植默认关不影响）→ 再依次开 `portSplashAd` / `portUiScale` / `portFeedCols`，**一次开一个**，验证后再开下一个
2. `portSplashAd` 开启后要验证：开屏广告消失 **且** 分享链接等动作仍能正常唤起（对方实现里特意做了 `runActionsAfterSplashAd` 补偿）
3. `portUiScale` 开启后验证：闲鱼首页/商品列表能显示更多条目且**不崩 Flutter 容器**
4. 会员签到的 `membersign.in` 仍超时 → 需在闲鱼里手动点一次"会员签到"，让参数学习器采到真实请求参数
