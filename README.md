<p align="center">
  <img src="docs/media/traceledger.svg" width="100%" alt="TraceLedger 智溯记账，支付通知、银行短信与账单文件共同核对一笔消费">
</p>

<p align="center">
  <strong>Android 10+</strong>　·　Kotlin / Compose　·　Vue 3　·　FastAPI　·　<a href="LICENSE">MIT</a>
</p>
<p align="center">
  <a href="#先试一笔">上手</a>　 · 　<a href="#账本预览">界面</a>　 · 　<a href="#从源码运行">构建</a>　 · 　<a href="docs/SELF_HOSTING.md">自托管</a>　 · 　<a href="docs/ENGINEERING.md">设计与测试</a>
</p>

<p align="center">
  <strong><a href="https://github.com/jnu-dreamer/TraceLedger-OSS/releases/download/v1.4.1/TraceLedger-OSS-v1.4.1.apk">下载 Android 版 v1.4.1</a></strong>　 · 　<a href="https://github.com/jnu-dreamer/TraceLedger-OSS/releases">Release 与校验值</a>　 · 　<a href="https://github.com/jnu-dreamer/TraceLedger-OSS/commits/main/">提交记录</a>　 · 　<a href="docs/HISTORY.md">开发历程</a>
</p>

## 先试一笔

在食堂刷了 16 元，手机先收到支付通知，银行又发来扣款短信，月底导出的账单里还有一次。**TraceLedger** 让你把这几条记录对应到同一笔消费。点进账单，可以查到金额、分类和每条来源。遇到同额、同一时间发生的两次真实付款，还可以分别保留。

手机可以离线使用。需要在电脑上核对账单时，再接入自己管理的服务器。

**第一次安装**　下载 Release 中的 `TraceLedger-OSS-v1.4.1.apk`，桌面会显示「智溯记账 OSS」。可与原版并存，两个应用的数据相互独立。若此前安装的是自己编译的版本，请保留原应用和加密备份，先核对签名与数据。

**本版改动**　处理“退款-某某店”时先保留商户身份。自动抵扣仅用于能确定的原单，其他情况单独记录退款，便于核对。手机端已更新，Web 及 API 继续使用 v1.4.0。

## 账本预览

<p align="center">
  <img src="docs/media/entry.png" width="23%" alt="从微信零钱记录一笔饮品">
  <img src="docs/media/ledger.png" width="23%" alt="查看本月流水与净支出">
  <img src="docs/media/groups.png" width="23%" alt="按消费金额分组，区分次数和金额占比">
  <img src="docs/media/detail.png" width="23%" alt="从大额消费提示回查教材账单">
</p>

**一笔饮品，两个视角。** 用演示数据新增 18.50 元饮品，月支出从 313 元变为 331.50 元。按类别看，学习占 65.3%。按单笔金额看，189 元教材只出现一次，却占了总支出的 57%。点开分组就能核对这笔钱的去向。

| 想做的事 | 可以从这里开始 |
| --- | --- |
| 收到通知时少填几项 | 支付通知、银行短信、指定支付页面和本地截图识别。按需授权，核对后入账 |
| 月底一次补齐账单 | 导入微信 XLSX / CSV 或支付宝 CSV，预览重复候选，选跳过、补全或新增 |
| 查明账户差额 | 查看来源、转账、关联退款和撤销，按时间、金额或商户定位交易 |
| 看清支出变化 | 周月年趋势、消费日历、分类占比、商户排行、预算与本地金额分组 |
| 在另一台设备上修改 | 浏览器本地解密、编辑草稿、确认后加密保存，两端修改冲突时由用户选择 |

### 个人网页

切换月份、查看明细或给账单补上商户和备注。当前同步账本可编辑，历史备份只读。下图采用另一组网页演示数据。

![个人网页，收支趋势、类别占比与消费日历](docs/media/analysis.png)

<details>
<summary><strong>查看管理控制台</strong>　·　服务指标、设备会话与备份用量</summary>

管理员维护账号、邀请和设备，检查服务响应和备份占用。个人账本的解密和编辑留在用户端。下图中的账号与流量均为模拟数据。

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/media/console-dark.png">
  <img alt="管理控制台，资源圆环、接口趋势与操作日志" src="docs/media/console-light.png">
</picture>

</details>

## 从源码运行

### Android

准备 JDK 17 和 Android SDK 35，配置 `ANDROID_HOME`，或在 Android Studio 中打开仓库根目录。

```bash
git clone https://github.com/jnu-dreamer/TraceLedger-OSS.git
cd TraceLedger-OSS
./gradlew :app:assembleDebug
```

Windows PowerShell 使用 `.\gradlew.bat :app:assembleDebug`。安装包在 `app/build/outputs/apk/debug/app-debug.apk`。首次体验可以跳过账号和自动采集，打开 **我的 → 本地数据 → 演示数据 → 添加演示账单**。12 笔样本参与统计，演示结束后可单独移除。

### 网页与服务端

准备 Node.js 24 或 25 和 Python 3.11+。下面的命令在仓库根目录执行，使用 Bash，服务只监听本机。

```bash
(cd web && npm ci && npm run build)
cd backend
python -m venv .venv
. .venv/bin/activate
python -m pip install -r requirements.txt
export TL_DB="$PWD/local.db"
python -m uvicorn ledger:create_app --factory --host 127.0.0.1 --port 18660 --no-access-log
```

打开 [本地控制台](http://127.0.0.1:18660/)。首次管理员登录票、邀请注册、PowerShell 命令和手机接入见 [自托管说明](docs/SELF_HOSTING.md)。想先试试管理界面，可以在 `web` 目录运行 `npm run demo` 并打开生成的 `backend/build/qa/console-lab.html`。

## 数据与权限

- **本地优先。** Android 用 Room 保存账本，金额按整数分处理。只有选择相应功能时才需要通知、短信、图片或辅助服务等权限。
- **自选同步。** 开源构建使用保留域名，未配置前不会请求示例站点。同步口令和登录密码有不同用途。重置登录密码不能恢复遗失的解密口令。
- **本地分析。** 分类、分组、预算估算均可在本地完成。外部模型默认关闭，日度汇率通过自托管服务按需更新。
- **备份先行。** 在导入大量历史数据、恢复或切换签名之前，另存一份加密备份并验证能打开。源码构建使用自己的签名。

## 参与开发

[代码地图与回归用例](docs/ENGINEERING.md)　·　[提交改动](CONTRIBUTING.md)　·　[隐私与安全反馈](SECURITY.md)　·　[第三方声明](THIRD_PARTY_NOTICES.md)

本仓库从 **v1.4.0-oss.1** 的独立开源快照开始维护。测试使用构造数据，未附带生产站点、用户账本或签名材料。项目代码以 [MIT](LICENSE) 发布，字体、构建工具和第三方依赖遵循各自许可。
