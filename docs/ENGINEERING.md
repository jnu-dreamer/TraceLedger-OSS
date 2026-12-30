# 工程导览

## 一笔交易如何入账

```mermaid
flowchart LR
  N[通知 · 短信 · OCR] --> P[解析交易字段]
  F[CSV · XLSX] --> I[预览与候选]
  P --> C[核对来源与重复项]
  I --> C
  C --> R[(Android Room)]
  H[手工录入] --> R
  R --> A[消费分析]
  R <-->|客户端加解密| S[(自托管同步服务)]
  S <-->|浏览器加解密| W[个人网页]
  M[管理控制台] -->|账号与运行指标| S
```

**从来源开始。** 手机端先从消息中区分真实收支与促销金额，再找时间、方向、订单号和账户等能互相印证的字段。相近时间里两笔金额相同的支付，仍可能是两笔独立交易。来源关联与余额变更要分别核对。

**从分析回到账单。** 一维 K-medians 只对满足条件的正支出分档。至少 9 笔且有两种金额时才尝试分组。中位数回答每次大约花多少，金额占比回答总支出集中在哪里。单笔偏高只提醒使用者复核。

**两端都能改账。** 先比对共同版本、手机和远端的差异。重点测试独立新增、同一条记录的竞争修改、服务端已接收但客户端没收到回执等情况。历史备份与当前同步账本分开维护。

| 目录 | 建议阅读顺序 |
| --- | --- |
| [Android 业务逻辑](../app/src/main/java/com/traceledger/app/domain) | parser、dedup、importer、usecase |
| [Android 数据层](../app/src/main/java/com/traceledger/app/data) | repository、local、remote |
| [Web](../web/src) | App.vue、个人账本、分析计算、控制台 |
| [API](../backend) | ledger.py、panel.py、manage.py、rates.py |
| [测试](../web/tests) | 计算用例、浏览器交互与布局、同步和冲突 |

## 本地回归

在仓库根目录运行。Python 需先在虚拟环境中安装 `backend/requirements.txt`，前端在 `web` 中运行一次 `npm ci`。

```bash
./gradlew testDebugUnitTest assembleDebug
(cd web && npm test && npm run build)
(cd backend && .venv/bin/python -m unittest discover -s tests)
```

Windows 将 Gradle 入口换成 `gradlew.bat`，虚拟环境解释器换成 `.venv\Scripts\python.exe`。浏览器联调用 `CHROME_PATH` 和 `TEST_PYTHON` 指向自己的 Chrome 与安装服务依赖的 Python。只使用隔离数据库和演示账号。

| 样本 | 应该观察到的行为 |
| --- | --- |
| 一条通知里同时出现一笔支出和一项领券提示 | 只记真实扣款，重复投递不会再扣一次 |
| 把同一账单文件连续导入两次 | 第二次无新增交易，已有来源和余额一致 |
| 手机和网页同时修改同一笔的金额 | 提示核对，不直接覆盖其中一个版本 |
| 从消费分组进入交易，再改变商户筛选 | 列表缩小，整月的分组基准不变 |

## 退款原单如何选择

假设同一账户先后在面包店和文具店各付 29.40 元，面包店随后退款。先去掉“退款-”或“退回-”一类前缀，再识别商户和分店后缀。若先按连字符裁去后缀，商户名本身就可能丢失。

自动抵扣仅检查本账户近 30 天已确认并影响余额的支出。商户一致才比较金额。优先选择唯一同额原单，若没有同额原单，再检查能否唯一确定一笔部分退款。商户不明、分店明确不同或有多个同等候选时，保留独立退款。此规则不重算历史账本。

可运行 `./gradlew testDebugUnitTest --tests "*RefundOffsetEngineTest"` 复查。覆盖两笔同额交易顺序互换、不同门店、标签缺失、未确认记录和全额与部分退款等情形。

## 版本范围

公开历史从 v1.4.0 开始。日常记账、资产管理、账单导入、本地分析、自托管服务、个人网页和管理控制台均有源码。与自用部署相关的主机名换成示例值，独立生成测试样本。对照算法只保留旧版消费分组计算函数，测试不依赖私有仓库的 Git 对象。
