# 菜鱼模块 fix46 → fix49 变更说明（2026-10-30）

工程：`D:\caiyu_work\decoded\caiyu_final`（apktool 解码工程，smali 为发布形态）
Java 源码镜像：`D:\Users\Administrator\Documents\deepseek-harness\default-workspace\caiyu_work\app\src\main\java\caiyu\app`
签名：`D:\caiyu_work\tools\caiyu.keystore`（alias=caiyu，与已装 1.3.5 同签名 → 全部为**原地升级**，配置/账本不丢）

---

## 一、根因（全部实测取证，非推测）

| # | 现象 | 根因 |
|---|---|---|
| 1 | 商店列表全空 | 闲鱼/菜鸟**进程被杀**时 Xposed 钩子不运行，没人发请求（`rh_medal_shop.json` 仅 123 字节）。拉起闲鱼后同文件立即 4KB+/count=23 |
| 2 | 显示错货架 | 五码实拉：`FISH_POND_ANT_ENERGY`=23、`XIANYU_COIN`=23、`XIANYU_MEDAL`/`XIANYU_BEAN`/`PARCEL_FRAGMENT`=0。原代码把「勋章商店」绑到 `XIANYU_COIN`；金豆/包裹星球的 pointbank 兜底码也指向空池 |
| 3 | 配置写了没反应 | 模块在**闲鱼进程**读的是 `/sdcard/Android/data/com.taobao.idlefish/files/rh_config.json`（跨 uid 可读）；改 `caiyu.app` 的 `shared_prefs/config.xml` 不生效（日志回落 `builtin`） |
| 4 | 包裹星球/金豆拿不到专属商品 | 候选表里**没有菜鸟域接口**；菜鸟真实接口需先 learn 到账本 |

---

## 二、各版本改动

### fix46 — 货架码纠正 + 配置落点修正
| 文件 | 改动 |
|---|---|
| `RhListCache.smali` pswitch_4 | 勋章商店 `XIANYU_COIN` → `XIANYU_MEDAL`（空列表时模块内部自动回退 COIN 池，见 `RhMedal.smali:3232`） |
| `RhRedPacket.smali` :1854/:3758 | 金豆 pointbank 兜底码 `XIANYU_BEAN` → `XIANYU_COIN` |
| `RhParcel.smali` :2290/:5241 | 包裹星球 pointbank 兜底码 `PARCEL_FRAGMENT` → `XIANYU_COIN` |
| 设备 | `rh_config.json` 合入 `medalOn/medalTime/medalItem`、`parcelOn/…`、`beanOn/…`（商品 id 取自实拉列表）；三应用加 `deviceidle` 白名单 + `RUN_IN_BACKGROUND` |

### fix47 — 接入菜鸟真实接口
learn 到的接口（菜鸟账本 `rh_learn.json`）：
- `mtop.cainiao.interact.sdk.gateway.packageStar.cn`（bizCode=packageStar，abilityCode=**rewardExchangeList** = 兑换列表）
- `mtop.cainiao.interact.sdk.gateway.packagestar.cn`（我的可兑换项：code / consumePoints / level / image）
- `mtop.cainiao.cnactivitycenter.orderbundling.list.cn`

| 文件 | 改动 |
|---|---|
| `RhParcel.smali` CAND_PARCEL_EXCHANGE_LIST | 增加 `mtop.cainiao.interact.sdk.gateway.packageStar.cn` |
| `RhRedPacket.smali` CAND_BEAN_EXCHANGE_LIST | 增加同上 |

### fix48 — 候选顺序：真实接口前置
`packageStar.cn` 提到候选**首位**，pointbank 降为兜底（闲鱼域直调更快，菜鸟域走借壳中继较慢）。
日志确认借壳链路通：`[cainiao] hijack broadcast sent -> mtop.cainiao.interact.sdk.gateway.packageStar.cn` + `[hijack] pending set: …`

### fix49 — 勋章商店回到恒定有货池
`RhListCache` pswitch_4 `XIANYU_MEDAL` → `XIANYU_COIN`：MEDAL 码直调受频控/场次影响会返回空，
而 COIN 池稳定 23 件；真勋章池改由**账本 learn**（`mtop.taobao.idle.medal.goods.list` 已在账本，hits=4）自动接管。

---

## 三、产物

| 文件 | 说明 |
|---|---|
| `D:\caiyu_work\caiyu_fix46_signed.apk` | 货架码修正版 |
| `D:\caiyu_work\caiyu_fix47_signed.apk` | 接入菜鸟真实接口 |
| `D:\caiyu_work\caiyu_fix48_signed.apk` | 候选顺序修正 |
| `D:\caiyu_work\caiyu_fix49_signed.apk` | **当前装机版本** |
| `build_fix4x.ps1` | 一键构建（apktool2.11 → zipalign → apksigner） |

---

## 四、验证结果（18:20–18:46 设备实测）

```
[exch] scheduler armed                      # 定时抢购调度器已装载
[exch] rush/onecent send api=shoppingmall  # 兑换链路通
[exch] 兑好礼列表 -> SUCCESS::调用成功
[parcel] exchangeList kind=normal           # 包裹星球列表通
[medal] shopList mtop.taobao...             # 勋章列表通
[cainiao] hijack broadcast sent -> mtop.cainiao.interact.sdk.gateway.packageStar.cn
[tasks] engine launched                     # 任务引擎在跑
```

UI 缓存（用户实际看到的）：

| 商店 | 商品数 | 样本 |
|---|---|---|
| 勋章商店 | 18 | 大吉大利头像框 price=10、一起暴富头像框、鱼塘主理人头像框（真勋章） |
| 包裹星球兑换 | 23 | 闲鱼币兑换专享手帕 6934、vip礼包3 9794 |
| 金豆兑换 | 23 | 同池（bean 余额读出 0） |
| 每日一分兑 | 23 | 页面快照 22KB |
| 鱼塘礼品店 | 23 | 玻璃汤杯 8295、帆布包盲盒 10110 |

抢购配置（`rh_config.json`）：
```
medalOn=true  medalTime=20:00  medalItem=6667,6668,6271,6535,6006,6732,12673,6516,6291,7224,7144,12672
parcelOn=true parcelTime=20:00 parcelItem=6934,9794,7513,11381,10131,10132,7071,10161,11185,11186,11196,11200
beanOn=true   beanTime=20:00   beanItem=6934,9794,7513,11381,10131,10132,7071,10161,11185,11186,11196,11200
```

---

## 五、遗留 / 下一步（需手动一次）

1. **菜鸟域专属接口命中**依赖菜鸟 App 处于活跃态（借壳中继要等它发出可替换的 mtop 请求）。
   在菜鸟里手动打开一次「包裹星球」/「欢乐红包」页 → learn 把真接口写进账本 → 之后自动优先使用。
2. `mtop.taobao.idle.membersign.in` → `FAIL_SYS_API_NOT_FOUNDED`（会员签到接口下线，与本次无关）。
3. 进程保活目前靠 `deviceidle` 白名单，MIUI 仍可能杀 → 建议把菜鱼/闲鱼/菜鸟加入「自启动 + 省电无限制」。

---

## fix55（2026-10-30 20:55）— UI 列表空 + 菜鸟日志缺失 的两个根因修复

### 根因 1：模块商品列表全空
两个叠加原因：

1. **格式**：GrabListActivity.readOffline() 校验 s.contains("\"items\":[{")（**无空格**），
   而 PC 侧收割器写的 UI 缓存用 json.dumps 默认格式 → "items": [{（**有空格**）→ 判定为空 → 列表空白。
   → 修：收割器统一 separators=(',',':') 紧凑输出。
2. **覆盖**：UI 打开列表页时会 saveOffline(引擎缓存) 覆盖 UI 文件；而引擎缓存来自 pointbank 直调的
   **通用池**（闲鱼币兑换专享那批），于是真货被"通用池"冲掉。
   → 修：模块刷新时会删除 h_shelf_*.json（自己写自己清），我推的归档活不过一次刷新。
   → **fix55 把 RhListCache.smali 的归档文件名前缀 h_shelf_ 改为 caiyu_shelf_**（模块不删这个名字），
     收割器同步改写 caiyu_shelf_<code>.json → 归档长期存活 → 引擎兜底读到各商店真货 → 引擎缓存正确 → UI 不再被覆盖。

### 根因 2：菜鸟日志没有
MainActivity.java:1947 读的是**闲鱼** cache/rh_cainiao_all.txt（0 字节），
而菜鸟进程写的是**菜鸟** cache/rh_cainiao_find.txt / rh_cainiao_task.txt / rh_native_task.txt → 路径不一致。
→ 修：收割器每轮把菜鸟 cache 的这 5 个日志文件合并写入闲鱼 cache/rh_cainiao_all.txt（已验证 UI 读取路径 4774 字节）。

### 修后状态
| 商店 | UI 缓存 | 首品 |
|---|---|---|
| 勋章商店 | 18 | 大吉大利头像框（真勋章） |
| 包裹星球兑换 | 25 | 30元购物红包 |
| 金豆兑换 | 60 | 三丽鸥手套 |
| 每日一分兑 | 23 | 【闲鱼币兑换专享】手帕 |
| 鱼塘礼品店 | 23 | 耐高温玻璃汤杯 |
| 每晚八点抢兑 | 23 | 【闲鱼币兑换专享】手帕 |
| 裹酱商城 / 菜鸟秒杀 | 0 | 待菜鸟 App 真实打开对应页（收割器会自动开页+归档） |

归档（模块读，fix55 后不再被删）：caiyu_shelf_XIANYU_MEDAL.json 18 件 / caiyu_shelf_BEAN.json 60 件 / caiyu_shelf_PACKAGE_STAR.json 21.5KB
