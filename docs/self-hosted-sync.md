# 自托管账本同步

砚账默认离线。在「设置 → 同步」自行配置服务根地址和账本令牌，每次点「立即同步」才连接。账户、已确认账单和备注会写到自己的服务。页面、通知、短信、截图原文、识别草稿和去重资料均留在本机。令牌用 Android Keystore 保护，修改或清除配置均不清除本机账本。当前每个 Android 安装绑定一份服务端账本。要使用独立账号，可用另一设备或独立安装。

## 启动

需要 Docker Compose、手机能访问的 HTTPS 域名，以及与该域名匹配且受 Android 信任的 TLS 证书。在自己的服务器上，把证书链和对应私钥放在 `secrets/tls-fullchain.pem` 和 `secrets/tls-key.pem`。用同一拥有者或授权读取的 UID 运行应用容器。

下面的命令在运行者自己的服务器上生成一份账本令牌和数据库口令。若已配置，先保留现有文件。

```sh
umask 077
mkdir -p secrets
python3 - <<'PY'
import json, secrets
from pathlib import Path

directory = Path("secrets")
password = directory / "db-password"
ledgers = directory / "ledgers.json"
if password.exists() or ledgers.exists():
    raise SystemExit("请保留已有凭据文件")
with password.open("x") as out:
    out.write(secrets.token_hex(32) + "\n")
with ledgers.open("x") as out:
    json.dump([{"name": "home", "token": secrets.token_hex(32)}], out)
PY
export YANLEDGER_UID="$(id -u)" YANLEDGER_GID="$(id -g)"
docker compose up -d --build
```

- Compose 将 HTTPS 端口默认绑定到宿主机的 `127.0.0.1:8787`，PostgreSQL 仅接入私有 Docker 网络。服务端必须读取 TLS 证书和凭据文件才会启动。Compose 内部数据库连接使用隔离网络，独立二进制连接外部 PostgreSQL 默认要求 `verify-full`。
- 手机若需访问，用自己管理的私网或反向代理接到这个 HTTPS 入口。也可显式改为受防火墙约束的内网地址绑定。手机填写能访问且与证书一致的服务根地址，例如 `https://ledger.example.invalid`。地址使用根路径，端口可自定。
- 在每台设备填入同一账本对应的令牌。首次同步会发送本机已有的已确认账目。令牌拥有该账本全部读写权限，应私下保管。多个账本可在 `ledgers.json` 数组添加不同 `name` 和不同令牌，由服务端按令牌隔离。轮换时保留 `name`，在自己的服务器更新令牌并重启应用服务，再更新手机上的令牌。认证会核对已绑定的账本身份。
- 数据库数据保存在 Compose 的 `ledger_db` 卷。定期分别保存数据库和配置的私有备份。应用内 JSON 文件可转移已确认账目，服务器备份还包含同步历史、删除标记和账本身份。使用 `docker compose down` 可停止服务并保留数据卷。

## 同步和冲突

已确认的写入和待发送操作在同一个本机事务中保存。客户端发送带稳定操作 ID 的小批次，服务端在同一 PostgreSQL 事务中写入记录版本和操作结果。回复丢失时重发原操作只返回原结果。客户端按连续游标回拉，按稳定记录 ID 应用变更。删除以最小标记传播，本机未确认改动遇到服务端更新或删除时会要求核对。

在「同步」打开冲突，核对本机和服务端的金额、账户、日期及备注。选择「保留本机」后点击同步提交，或选「采用服务端」。若远端已删，后者会在本机应用该删除。自建账户目前只支持新增。发生同 ID 账户冲突且币种不同，须先处理关联的本机账单。网络中断、凭据错误、服务端游标落后或身份不一致时，本机账目保留。少量批次上限使一次点击有界，较大账本可多次同步。

GitHub Actions 用独立的临时 Compose、模拟凭据和测试证书运行 Go 并发与隔离测试，通过 Android Emulator 验证两份真实 Room 账本的断线、提交后丢失回复、重复拉取、双向冲突、删除和跨令牌隔离。操作系统和托管 runner 的测试证书只用于测试。账本同步之外的九个来源真机范围见 [覆盖矩阵](coverage.md)。

[Docker Compose secrets](https://docs.docker.com/compose/how-tos/use-secrets/)
