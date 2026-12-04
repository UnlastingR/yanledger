# 适配规则与热替换

一份 UTF-8 JSON 包对应一个来源，最多 24 KiB。内置包位于 [recognition](../android/app/src/main/assets/recognition)。每个包声明 `schemaVersion`、`source`、单调递增的 `version` 和 `layouts`。

| 字段 | 含义 |
| --- | --- |
| `id`、`scenario`、`channels` | 样式编号、付款/退款等已实现语义、允许使用的入口 |
| `titles`、`success`、`statusLabels` | 整行标题门控、已完成状态和状态字段 |
| `amountLabels`、`directionLabels`、`timeLabels` | 交易金额、方向、时间的字段名 |
| `requiresTime` | 可选。为 `true` 时，缺少可校验的交易时间便不生成草稿。0.1.1 起支持，旧规则可省略。 |
| `referenceLabels`、`merchantLabels` | 可选的可靠交易编号与商户字段 |
| `banks` | 短信规则的银行名称与发送方文字提示。主动分享只检验正文；自动版另经用户确认的系统发送号码和内置银行提示过滤。 |

解析器只接受单行精确匹配和明确标注的同一行或相邻字段。金额需要明确的人民币标记，使用整数分。付款页有退款或相反方向证据时停止生成该样式的草稿。金额或时间有一项能验证但其他字段缺失时，草稿要求人工补齐。来源由用户分享的文字标题或允许列表内的 Android 包名确定。规则数据不能授予新权限、加入新 App、执行脚本或发网络请求。

## 在同一 APK 验证

1. 用 README 的模拟文字得到微信 v1 草稿。记录结果后丢弃草稿。
2. 另存 [微信内置包](../android/app/src/main/assets/recognition/wechat.json)。将 `version` 改为 2，并把第一项 `payment` 的 `titles` 改为仅含 `"模拟新版付款凭证"`。
3. 在「设置 → 规则管理」导入这份 JSON。将模拟文字的独立标题行改为「模拟新版付款凭证」，保留状态行，并换一个虚构交易单号。识别后应显示 v2。
4. 将该规则包的 `schemaVersion` 改为 2 再导入，应用应提示不兼容且继续使用 v2。
5. 选择微信的「切回 v1」。新版标题失去匹配，原始标题换一个新的虚构单号后可重新匹配。

导入时先校验完整包和版本，再将当前版、上一有效版和已接受的最高版本一起持久化，保存成功后原子切换。纯规则变化无需重装。新增解析能力、系统入口或规则格式需要 APK 更新。

## 自托管 HTTPS 规则源

在所选来源的「配置 HTTPS 源」填写静态 JSON 文件地址，并粘贴通过独立渠道取得的 RSA 公钥。公钥接受 SubjectPublicKeyInfo PEM（`BEGIN PUBLIC KEY`）或对应的 DER Base64，要求 2048 至 4096 位并使用指数 65537。保存前对照页面显示的 SHA-256 指纹。规则签名密钥可独立于 APK 签名密钥维护。

每次点击「检查更新」使用 HTTPS GET，按 Android 的信任和域名校验连接。地址不含账号、查询参数或片段。服务返回 HTTP 200 和未压缩的 UTF-8 JSON。下载上限 36 KiB，总时限 12 秒，禁止跳转。请求没有账单内容。应用验证包签名、来源、规则格式和版本后一次性替换。已接受的最高版本按来源保留，回退、移除规则源和换公钥均不会降低它。手动切回只影响当前启用的规则；恢复规则分发时，用更高的版本号发布。无效签名、版本冲突、下载错误或网络不可达时继续使用现有规则。

签名 JSON 外层形如 `{"envelopeVersion":1,"rules":"<Base64>","signature":"<Base64>"}`。签名使用 RSA PKCS#1 v1.5 / SHA-256，签名消息由 UTF-8 的 `YanLedger rules v1`、一个 LF 和解码后的原始规则文件字节依次组成。版本和来源字段都在签名内容内。使用独立保存的规则私钥在本机发布，例如：

```sh
openssl pkey -in /path/to/rules-private.pem -pubout -out rules-public.pem
{ printf 'YanLedger rules v1\n'; cat wechat.json; } |
  openssl dgst -sha256 -sign /path/to/rules-private.pem -out wechat.sig
python3 - <<'PY'
import base64
import json
from pathlib import Path

package = {
    "envelopeVersion": 1,
    "rules": base64.b64encode(Path("wechat.json").read_bytes()).decode(),
    "signature": base64.b64encode(Path("wechat.sig").read_bytes()).decode(),
}
Path("wechat-signed.json").write_text(json.dumps(package), encoding="utf-8")
PY
```

只向 HTTPS 文件服务器放置签名 JSON，通过独立渠道提供公钥。新增服务器分发可用内置微信规则的 v2 演练。来回切换时每次使用更高发布号。连接暂时不可达时，可以使用文件导入或启用已保存版本。
