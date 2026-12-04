# 适配规则与热替换

一份 UTF-8 JSON 包对应一个来源，最多 24 KiB。内置包位于 [recognition](../android/app/src/main/assets/recognition)。每个包声明 `schemaVersion`、`source`、单调递增的 `version` 和 `layouts`。

| 字段 | 含义 |
| --- | --- |
| `id`、`scenario`、`channels` | 样式编号、付款/退款等已实现语义、允许使用的入口 |
| `titles`、`success`、`statusLabels` | 整行标题门控、已完成状态和状态字段 |
| `amountLabels`、`directionLabels`、`timeLabels` | 交易金额、方向、时间的字段名 |
| `requiresTime` | 可选。为 `true` 时，缺少可校验的交易时间便不生成草稿。0.1.1 起支持，旧规则可省略。 |
| `referenceLabels`、`merchantLabels` | 可选的可靠交易编号与商户字段 |
| `banks` | 短信规则的银行名称与发送方文字提示。分享的短信没有系统验证的发送方身份 |

解析器只接受单行精确匹配和明确标注的同一行或相邻字段。金额需要明确的人民币标记，使用整数分。付款页有退款或相反方向证据时停止生成该样式的草稿。金额或时间有一项能验证但其他字段缺失时，草稿要求人工补齐。来源由用户分享的文字标题或允许列表内的 Android 包名确定。规则数据不能授予新权限、加入新 App、执行脚本或发网络请求。

## 在同一 APK 验证

1. 用 README 的模拟文字得到微信 v1 草稿。记录结果后丢弃草稿。
2. 另存 [微信内置包](../android/app/src/main/assets/recognition/wechat.json)。将 `version` 改为 2，并把第一项 `payment` 的 `titles` 改为仅含 `"模拟新版付款凭证"`。
3. 在「设置 → 规则管理」导入这份 JSON。将模拟文字的独立标题行改为「模拟新版付款凭证」，保留状态行，并换一个虚构交易单号。识别后应显示 v2。
4. 将该规则包的 `schemaVersion` 改为 2 再导入，应用应提示不兼容且继续使用 v2。
5. 选择微信的「切回 v1」。新版标题失去匹配，原始标题换一个新的虚构单号后可重新匹配。

导入时先校验完整包和版本，再将当前/上一有效版本作为一个值持久化，保存成功后原子切换识别配置。不同来源独立切换。纯规则变化无需重装。新增解析能力、系统入口或规则格式需要 APK 更新。远端 HTTPS 签名分发还没有接入。
