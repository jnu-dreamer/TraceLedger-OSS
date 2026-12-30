<p align="center">
  <img src="docs/media/traceledger.svg" width="100%" alt="智溯记账 TraceLedger，支付通知、银行短信和账单文件对应同一笔消费">
</p>

<p align="center">
  <strong><a href="https://github.com/jnu-dreamer/TraceLedger-OSS/releases/download/v1.4.2/TraceLedger-OSS-v1.4.2.apk">下载 Android 版 v1.4.2</a></strong>　 · 　<a href="https://github.com/jnu-dreamer/TraceLedger-OSS/releases">版本发布</a>　 · 　<a href="docs/SELF_HOSTING.md">自己搭建服务</a>　 · 　<a href="docs/HISTORY.md">开发历程</a>　 · 　<a href="LICENSE">MIT</a>
</p>

**智溯记账（TraceLedger）是一款开源的 Android 自动记账应用。** 它从微信、支付宝的支付通知和银行短信中提取收支，支持截图识别，也能一次导入整月账单。账本保存在手机里，离线就能记账、查账和看统计。搭好自己的同步服务后，还能在电脑上编辑同一本账。

<p align="center">
  <picture>
    <source media="(max-width: 620px)" srcset="docs/media/android-tour-mobile.png">
    <img width="100%" src="docs/media/android-tour.png" alt="从手机录入 18.50 元饮品，到月度收支、按金额分组和单笔来源核对">
  </picture>
</p>

## 一笔消费，三条记录

中午在食堂刷了 16 元，微信发来付款通知，银行又发来扣款短信。月底导出微信账单，这笔钱还会出现一次。

智溯记账会核对金额、时间、商户和订单号。匹配到同一笔交易时，通知里的商户、短信里的付款账户和文件里的订单号可以补到一起。**账本只扣一次钱，点开详情仍能查到每条来源。** 两次付款恰好同额时，可以在导入预览里分别保留。

- **自动识别**　「支出 72 元，领 2 元红包」只记 72 元。
- **截图核对**　从相册选图，或把支付截图分享给智溯记账。对照原图改正店名、选择账户，确认后再入账。
- **批量导入**　支持微信 XLSX / CSV、支付宝 CSV。先预览重复项，再决定跳过、补全信息或新增。
- **退款抵扣**　80 元的订单退了 59.90 元，匹配到原单后净支出剩 20.10 元。遇到多笔同额候选，退款单独保留。
- **分类纠错**　改一笔账，也可以顺手记住这家店的分类。下次在同一家店消费，沿用你的选择。

## 消费分析

上图的 13 笔账单里有 1 笔收入、12 笔支出。支出合计 **331.50 元**。按类别看，学习占 65.3%。按单笔金额分组，最贵的一档只有一本 189 元的教材，却占了整月支出的 57%。

金额分组用一维 K-medians 在手机或浏览器中计算。点开某一档就能逐笔查看。想知道哪几天花得多、常去哪家店，还可以从消费日历、商户排行和分类图回到账单。

> **试用演示账本**　安装后打开「我的 → 本地数据 → 演示数据 → 添加演示账单」，再记一笔 18.50 元的饮品，就能复现上图。演示样本可单独移除。

## 跨端同步

在手机上随手记下「饮品 18.50 元」，晚上可以在网页里补上店名和备注。加密保存后，手机会更新原来的记录。两端离线改了同一笔时，可以核对差异再决定保留哪个版本。

![个人网页中的收支趋势、分类占比、预算和消费日历](docs/media/analysis.png)

当前账本支持增量同步。手动备份则保留保存当时的内容，方便找回修改前的数据。手机和浏览器负责加解密，服务器保存账本密文和版本信息。

<details>
<summary><strong>管理控制台</strong>　查看服务状态、邀请、设备和备份用量</summary>

管理端与个人账本分开登录。管理员可以签发邀请、撤销设备、管理账号和查看运行指标。下图使用模拟流量和演示账号。

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/media/console-dark.png">
  <img alt="管理控制台的资源圆环、请求趋势与操作日志" src="docs/media/console-light.png">
</picture>

</details>

## 从源码运行

### Android

最低支持 Android 10。使用 JDK 17 和 Android SDK 35，在 Android Studio 中打开仓库根目录，或执行以下命令。

```bash
git clone https://github.com/jnu-dreamer/TraceLedger-OSS.git
cd TraceLedger-OSS
./gradlew :app:assembleDebug
```

Windows PowerShell 使用 `.\gradlew.bat :app:assembleDebug`。调试包生成在 `app/build/outputs/apk/debug/app-debug.apk`。

### 网页与服务端

Android 使用 Kotlin、Jetpack Compose 和 Room。网页基于 Vue 3、TypeScript 和 ECharts，后端使用 FastAPI 和 SQLite。

只想看看控制台，可以在 `web` 目录运行 `npm ci` 和 `npm run demo`，然后打开 `backend/build/qa/console-lab.html`。要连接自己的手机，请看 [自托管指南](docs/SELF_HOSTING.md)。

<details>
<summary>在本机运行完整网页和 API</summary>

准备 Node.js 24 或 25、Python 3.11+。在仓库根目录用 Bash 执行以下命令。

```bash
(cd web && npm ci && npm run build)
cd backend
python -m venv .venv
. .venv/bin/activate
python -m pip install -r requirements.txt
export TL_DB="$PWD/local.db"
python -m uvicorn ledger:create_app --factory --host 127.0.0.1 --port 18660 --no-access-log
```

打开 [本地控制台](http://127.0.0.1:18660/)。[自托管指南](docs/SELF_HOSTING.md) 中有 Windows 命令、首次登录和手机接入步骤。

</details>

## 开发与贡献

[提交记录](https://github.com/jnu-dreamer/TraceLedger-OSS/commits/main/)　·　[工程设计与测试](docs/ENGINEERING.md)　·　[贡献指南](CONTRIBUTING.md)　·　[安全反馈](SECURITY.md)　·　[第三方声明](THIRD_PARTY_NOTICES.md)

智溯记账采用 [MIT 许可](LICENSE)。最初的课程项目从离线账本发展到跨端同步，早期的设计取舍和历次改动整理在[开发历程](docs/HISTORY.md)里。公开仓库从 v1.4.0-oss.1 开始记录提交。