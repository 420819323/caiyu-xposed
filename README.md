![菜鱼](assets/social-preview.png)

<div align="center">

<img src="assets/logo.png" width="120" alt="菜鱼 logo">

# 菜鱼 · caiyu

**闲鱼抢兑 · 菜鸟任务自动化 Xposed 模块**

</div>

---

## 简介

菜鱼 是一款 LSPosed / Xposed 模块，用于自动化 **闲鱼** 与 **菜鸟** 的日常任务，包括：

- 闲鱼抢兑 / 一分兑 / 夺宝 / 商城 / 秒杀 等待活动
- 菜鸟 任务 / 抽奖 / 商城 / 秒杀
- 勋章 · 碎片 · 金豆 · 裹酱 实时计数
- 后台保活运行，不弹前台

## 环境

- 需 Root + LSPosed（或兼容 Xposed 框架）
- 支持 Android 8.0+（minSdk 26 / target 34）
- 宿主应用：`com.taobao.idlefish`、`com.alibaba.android.cainiao`（菜鸟裹裹）

## 安装

1. 从 [Releases](https://github.com/420819323/caiyu-xposed/releases) 下载最新 `菜鱼-*.apk`
2. 在 LSPosed 中启用模块，勾选 **闲鱼** 与 **菜鸟** 作用域
3. 重启宿主应用即可

## 说明

- APK 使用作者私钥（`huafan`）签名，签名变更后覆盖安装需先卸载旧版。
- 本仓库源码仅供学习交流。

---

<div align="center"><sub>菜鱼 · caiyu-xposed</sub></div>
