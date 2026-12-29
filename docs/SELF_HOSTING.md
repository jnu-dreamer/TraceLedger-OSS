# 自托管

首次运行建议先用本机控制台和空数据库。测试服务与正式账本使用不同目录。本文中的域名是示例，不提供公共注册服务。

## 本机体验

在仓库根目录运行 [README](../README.md) 中的 Bash 命令，或在 Windows PowerShell 中运行以下命令。

```powershell
Set-Location web
npm.cmd ci
npm.cmd run build
Set-Location ../backend
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
$env:TL_DB = Join-Path $PWD 'local.db'
.\.venv\Scripts\python.exe -m uvicorn ledger:create_app --factory --host 127.0.0.1 --port 18660 --no-access-log
```

另开终端，进入同一个 `backend` 目录。再次设置相同的数据库文件。若运行用户或路径不同，登录票不能通用。

```bash
. .venv/bin/activate
export TL_DB="$PWD/local.db"
python manage.py ticket
```

```powershell
$env:TL_DB = Join-Path $PWD 'local.db'
.\.venv\Scripts\python.exe manage.py ticket
```

浏览器打开 [管理入口](http://127.0.0.1:18660/?admin)，粘贴刚生成的本地一次性票。票据在 120 秒内有效。保持地址为 `127.0.0.1:18660`，本地入口会检查 Host。个人账号使用单独的邀请注册流程。管理员可在控制台签发邀请，也可在上述环境内执行 `python manage.py invite --days 1`。不要把命令输出放在工单、截图或终端日志中。

## 让手机接入

1. 在自有域名部署网页与 API，配置有效的 HTTPS 证书。服务器示例见 [systemd](../backend/deploy/traceledger.service) 与 [Nginx](../backend/deploy/zz-traceledger.conf)。按实际环境核对服务用户、目录、数据库、证书路径、端口与限速。应用进程只监听回环地址。
2. 服务环境中设置 `TL_WEB_HOST` 为对外主机名，不带协议、路径和端口。反向代理需要传递期望的 Host 并覆盖协议头。公网管理员使用 `python manage.py web-ticket`，本机登录票与公网票分开。CLI 必须与服务指向同一 `TL_DB`。
3. 在手机创建或接收一个 UTF-8 JSON 文件，内容仅包含 `{"host":"你的实际域名"}`，请把示意文字替换为实际 ASCII 主机名。打开 **我的 → 同步与备份 → 其他服务器 → 导入连接文件**。核对站点后注册或登录，选择同步账本。在个人网页解锁同一份数据，试改一条演示记录，再回手机核对。
4. 要将站点设为构建时默认站点，在 [CloudAuth.kt](../app/src/main/java/com/traceledger/app/data/remote/CloudAuth.kt) 的 `DEFAULT_CLOUD_HOST` 和 [access.ts](../web/src/access.ts) 的 `androidJoin` 允许来源中配对填写主机名与 HTTPS 来源，再重建两个客户端并更新对应来源测试。不要移除域名、来源和证书校验。示例域名受保护。日度汇率使用编译时默认站点，仅导入另一份账号连接文件不会改变汇率服务地址。

## 数据维护

- `TL_DB` 存放账号、会话、密文与元数据。限制数据库及备份的文件权限，将运行数据放在源码树之外。首次升级先做 SQLite 一致性备份，再用测试账本验证升级与恢复。
- 一次性邀请只用于开户，恢复码只用于重置登录凭据。手动备份保留当时的副本，自动同步会传播修改和删除。请另存可恢复的备份并保管好口令。
- 分类和消费分组使用本地算法。可选模型通道默认关闭。启用外部接口前，先检查处理范围与服务端配置。参考汇率按日获取，数据源见 [rates.py](../backend/rates.py)，记账优先采用已知的实际人民币扣款。
- 设备连接、环境变量、证书、密钥、账号和真实流水均留在个人环境。示例部署文件需经本地审查后使用。
